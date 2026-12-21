package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN53PassbookWindowedQueryPlanTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `EXPLAIN QUERY PLAN verifies sort indexes and windowed range scans without temp B-tree sorts`() =
        runTest {
            seedSampleLedgerData()
            val sqliteDb = db.openHelper.writableDatabase

            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = "SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC",
                expectedIndex = "index_financial_accounts_accountKind_displayName",
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = "SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC",
                expectedIndex = "index_smart_reminders_dueAtEpochMillis",
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT * FROM financial_transactions " +
                        "WHERE occurredAtEpochMillis >= 1700000000000 AND occurredAtEpochMillis < 1760000000000 " +
                        "ORDER BY occurredAtEpochMillis DESC",
                expectedIndex = "index_financial_transactions_occurredAtEpochMillis",
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT * FROM financial_transactions " +
                        "WHERE state = 'UPCOMING_MANDATE' AND mandateStatus IN ('OPEN', 'EXPIRED')",
                expectedIndex = "index_financial_transactions_state_mandateStatus",
                forbidTempBTree = false,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT DISTINCT strftime('%Y-%m', (occurredAtEpochMillis + 19800000) / 1000, 'unixepoch') AS ym " +
                        "FROM financial_transactions ORDER BY ym ASC",
                expectedIndex = "index_financial_transactions_occurredAtEpochMillis",
                forbidTempBTree = false,
            )
        }

    private fun assertQueryPlanUsesIndex(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
        expectedIndex: String,
        forbidTempBTree: Boolean,
    ) {
        val plan = explainQueryPlan(sqliteDb, sql)
        assertTrue("Expected $expectedIndex in: $plan", plan.contains(expectedIndex))
        if (forbidTempBTree) {
            assertFalse("Must have zero USE TEMP B-TREE FOR ORDER BY: $plan", plan.contains("USE TEMP B-TREE FOR ORDER BY"))
        }
    }

    @Test
    fun `windowed queries, active mandates, bounds, distinct IST months, and by-ID lookup return exact results`() =
        runTest {
            assertEquals(null to null, repository.observeTransactionTimeBounds().first())
            assertTrue(repository.observeDistinctTransactionYearMonths().first().isEmpty())
            assertNull(repository.getTransactionById("missing_txn"))

            seedSampleLedgerData()

            // IST midnight boundary check:
            // 2025-10-31T18:29:59Z -> 2025-10-31 23:59:59 IST -> 2025-10
            // 2025-10-31T18:30:00Z -> 2025-11-01 00:00:00 IST -> 2025-11
            val octEndIst = Instant.parse("2025-10-31T18:29:59Z").toEpochMilli()
            val novStartIst = Instant.parse("2025-10-31T18:30:00Z").toEpochMilli()

            val windowOct =
                repository
                    .observeTransactionsInWindow(
                        startInclusiveMillis = Instant.parse("2025-09-30T18:30:00Z").toEpochMilli(),
                        endExclusiveMillis = novStartIst,
                    ).first()
            assertEquals(listOf("txn_oct_boundary"), windowOct.map { it.id })

            val windowNov =
                repository
                    .observeTransactionsInWindow(
                        startInclusiveMillis = novStartIst,
                        endExclusiveMillis = Instant.parse("2025-11-30T18:30:00Z").toEpochMilli(),
                    ).first()
            assertEquals(listOf("txn_nov_boundary"), windowNov.map { it.id })

            // Active mandates include OPEN and EXPIRED UPCOMING_MANDATE rows (excluding SUPERSEDED and POSTED_EXPENSE)
            val activeMandates =
                repository
                    .observeActiveMandates()
                    .first()
                    .map { it.id }
                    .toSet()
            assertEquals(
                setOf("txn_mandate_open", "txn_mandate_expired"),
                activeMandates,
            )

            // Time bounds match exact min & max across all rows
            val (minTs, maxTs) = repository.observeTransactionTimeBounds().first()
            assertEquals(Instant.parse("2024-01-15T10:00:00Z").toEpochMilli(), minTs)
            assertEquals(novStartIst, maxTs)

            // Distinct IST year-months are sorted ascending and match Asia/Kolkata
            val distinctMonths = repository.observeDistinctTransactionYearMonths().first()
            assertEquals(
                listOf(
                    YearMonth.of(2024, 1),
                    YearMonth.of(2024, 2),
                    YearMonth.of(2024, 3),
                    YearMonth.of(2025, 10),
                    YearMonth.of(2025, 11),
                ),
                distinctMonths,
            )
            val istZone = ZoneId.of("Asia/Kolkata")
            assertEquals(YearMonth.of(2025, 10), YearMonth.from(Instant.ofEpochMilli(octEndIst).atZone(istZone)))
            assertEquals(YearMonth.of(2025, 11), YearMonth.from(Instant.ofEpochMilli(novStartIst).atZone(istZone)))

            // By-ID lookup resolves out-of-window historical transaction
            val historical = repository.getTransactionById("txn_mandate_open")
            assertNotNull(historical)
            assertEquals("Netflix", historical!!.merchantDisplayName)
        }

    private suspend fun seedSampleLedgerData() {
        val dao = db.passbookDao()
        val now = Instant.parse("2025-11-01T10:00:00Z").toEpochMilli()
        val octEndIst = Instant.parse("2025-10-31T18:29:59Z").toEpochMilli()
        val novStartIst = Instant.parse("2025-10-31T18:30:00Z").toEpochMilli()

        val txns =
            listOf(
                makeTxn(
                    id = "txn_mandate_open",
                    merchant = "Netflix",
                    occurredAt = Instant.parse("2024-01-15T10:00:00Z").toEpochMilli(),
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.OPEN,
                ),
                makeTxn(
                    id = "txn_mandate_expired",
                    merchant = "Spotify",
                    occurredAt = Instant.parse("2024-02-15T10:00:00Z").toEpochMilli(),
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.EXPIRED,
                ),
                makeTxn(
                    id = "txn_mandate_superseded",
                    merchant = "Hotstar",
                    occurredAt = Instant.parse("2024-03-15T10:00:00Z").toEpochMilli(),
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                ),
                makeTxn(
                    id = "txn_oct_boundary",
                    merchant = "Swiggy",
                    occurredAt = octEndIst,
                ),
                makeTxn(
                    id = "txn_nov_boundary",
                    merchant = "Zomato",
                    occurredAt = novStartIst,
                ),
            )
        dao.upsertSmsMessages(
            txns.map { txn ->
                SmsMessageMetaEntity(
                    smsId = txn.sourceSmsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "INR 499 debited at ${txn.merchantDisplayName}",
                    timestampEpochMillis = txn.occurredAtEpochMillis,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = txn.occurredAtEpochMillis,
                    updatedAt = txn.occurredAtEpochMillis,
                )
            },
        )
        seedSampleAccountsAndReminders(dao, now)
        dao.upsertTransactions(txns)
    }

    private suspend fun seedSampleAccountsAndReminders(
        dao: PassbookDao,
        now: Long,
    ) {
        dao.upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Savings",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 2500000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = now,
                    lastSmsId = "sms_txn_nov_boundary",
                    createdAt = now,
                    updatedAt = now,
                ),
                FinancialAccountEntity(
                    accountId = "card_icici_5678",
                    institution = "ICICI Bank",
                    displayName = "ICICI RuPay",
                    accountKind = AccountKind.RUPAY_CREDIT_CARD,
                    last4 = "5678",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = 12000000L,
                    cycleUpiSpendPaise = 45000L,
                    lastSmsTimestampMillis = now,
                    lastSmsId = "sms_txn_nov_boundary",
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
        dao.upsertReminders(
            listOf(
                SmartReminderEntity(
                    reminderId = "rem_1",
                    sourceSmsId = "sms_txn_mandate_open",
                    linkedTransactionId = "txn_mandate_open",
                    title = "Netflix AutoPay",
                    provider = "Netflix",
                    amountPaise = 64900L,
                    dueAtEpochMillis = now + 86_400_000L,
                    umnOrMandateRef = "umn_txn_mandate_open",
                    accountLast4 = "1234",
                    state = ReminderLifecycleState.ACTIVE,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
    }

    private fun makeTxn(
        id: String,
        merchant: String,
        occurredAt: Long,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        mandateStatus: MandateLifecycleStatus = MandateLifecycleStatus.NONE,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = "sms_$id",
            pairedSourceSmsId = null,
            accountId = "bank_hdfc_1234",
            counterpartyAccountId = null,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = state,
            mandateStatus = mandateStatus,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = if (state == FinancialTransactionState.UPCOMING_MANDATE) "umn_$id" else null,
            rrn = "rrn_$id",
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = 49900L,
            currencyCode = "INR",
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = if (state == FinancialTransactionState.UPCOMING_MANDATE) occurredAt + 86_400_000L else null,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = occurredAt,
            updatedAt = occurredAt,
        )

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val details = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailCol = cursor.getColumnIndex("detail")
            val index = if (detailCol >= 0) detailCol else cursor.columnCount - 1
            while (cursor.moveToNext()) {
                details +=
                    cursor
                        .getString(index)
                        .replace("SEARCH TABLE ", "SEARCH ")
                        .replace("SCAN TABLE ", "SCAN ")
            }
        }
        return details.joinToString(separator = " | ")
    }
}
