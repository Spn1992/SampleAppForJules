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
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = INTERNAL_TRANSFER_IN_WINDOW_SQL,
                expectedIndex = STATE_ACCOUNT_KIND_OCCURRED_INDEX,
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = BANK_SELF_TRANSFER_CANDIDATES_IN_WINDOW_SQL,
                expectedIndex = STATE_ACCOUNT_KIND_OCCURRED_INDEX,
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = INTERNAL_TRANSFER_BY_COUNTERPARTY_SQL,
                expectedIndex = STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX,
                forbidTempBTree = true,
            )
        }

    @Test
    fun `transfer queries return expected rows and repository preserves ascending timestamp order`() =
        runTest {
            val baseTime = Instant.parse("2025-11-01T10:00:00Z").toEpochMilli()
            val txns =
                listOf(
                    makeTxn(
                        id = "transfer_later",
                        merchant = "Self Transfer Late",
                        occurredAt = baseTime + 20_000L,
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                    ).copy(counterpartyLast4 = "4321"),
                    makeTxn(
                        id = "transfer_earlier",
                        merchant = "Self Transfer Early",
                        occurredAt = baseTime + 10_000L,
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                    ).copy(counterpartyLast4 = "4321"),
                    makeTxn(
                        id = "expense_candidate",
                        merchant = "Bank Debit",
                        occurredAt = baseTime + 15_000L,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                    ),
                )
            val dao = db.passbookDao()
            dao.upsertSmsMessages(
                txns.map { txn ->
                    SmsMessageMetaEntity(
                        smsId = txn.sourceSmsId,
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "Alert ${txn.id}",
                        timestampEpochMillis = txn.occurredAtEpochMillis,
                        simSlot = 0,
                        category = "Transactions",
                        createdAt = txn.occurredAtEpochMillis,
                        updatedAt = txn.occurredAtEpochMillis,
                    )
                },
            )
            dao.upsertTransactions(txns)

            val inWindow =
                dao.getInternalTransferBankTransactionsInWindow(
                    minTimestampMillis = baseTime,
                    maxTimestampMillis = baseTime + 30_000L,
                )
            assertEquals(listOf("transfer_earlier", "transfer_later"), inWindow.map { it.id })

            val selfTransferCandidates =
                dao.getBankSelfTransferCandidatesInWindow(
                    minTimestampMillis = baseTime,
                    maxTimestampMillis = baseTime + 30_000L,
                )
            assertEquals(listOf("expense_candidate"), selfTransferCandidates.map { it.id })

            val byCounterparty = repository.getInternalTransferBankTransactionsByCounterpartyLast4(listOf("4321"))
            assertEquals(listOf("transfer_earlier", "transfer_later"), byCounterparty.map { it.id })
        }

    @Test
    fun `composite transfer indexes eliminate temp B-tree sorts and bound latency on 20000 rows`() =
        runTest {
            val sqliteDb = db.openHelper.writableDatabase
            val baseTime = 1_760_000_000_000L
            seedLargeTransferDataset(sqliteDb, rowCount = 20_000, baseTime = baseTime)

            val windowMin = baseTime + 19_900L * 1_000L
            val windowMax = baseTime + 20_000L * 1_000L
            val transferWindowSql = buildTransferWindowSql(windowMin, windowMax)
            val selfTransferSql = buildSelfTransferWindowSql(windowMin, windowMax)
            val counterpartySql = BENCH_COUNTERPARTY_SQL
            val v38CounterpartySql = "$counterpartySql ORDER BY occurredAtEpochMillis ASC"

            assertQueryPlanUsesIndex(sqliteDb, transferWindowSql, STATE_ACCOUNT_KIND_OCCURRED_INDEX, forbidTempBTree = true)
            assertQueryPlanUsesIndex(sqliteDb, selfTransferSql, STATE_ACCOUNT_KIND_OCCURRED_INDEX, forbidTempBTree = true)
            assertQueryPlanUsesIndex(sqliteDb, counterpartySql, STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX, forbidTempBTree = true)

            val iterations = 15
            val v39TransferWindowMs = measureMedianMillis(sqliteDb, iterations, transferWindowSql)
            val v39SelfTransferMs = measureMedianMillis(sqliteDb, iterations, selfTransferSql)
            val v39CounterpartyMs = measureMedianMillis(sqliteDb, iterations, counterpartySql)

            sqliteDb.execSQL("DROP INDEX IF EXISTS `$STATE_ACCOUNT_KIND_OCCURRED_INDEX`")
            sqliteDb.execSQL("DROP INDEX IF EXISTS `$STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX`")

            val v38TransferWindowMs = measureMedianMillis(sqliteDb, iterations, transferWindowSql)
            val v38SelfTransferMs = measureMedianMillis(sqliteDb, iterations, selfTransferSql)
            val v38CounterpartyMs = measureMedianMillis(sqliteDb, iterations, v38CounterpartySql)

            DatabaseMigrations.MIGRATION_38_39.migrate(sqliteDb)

            println(
                "Transfer index 20k-row benchmark (median ms over $iterations runs): " +
                    "inWindow v38=${"%.3f".format(v38TransferWindowMs)}ms -> v39=${"%.3f".format(v39TransferWindowMs)}ms | " +
                    "selfTransfer v38=${"%.3f".format(v38SelfTransferMs)}ms -> v39=${"%.3f".format(v39SelfTransferMs)}ms | " +
                    "counterpartyLast4 v38=${"%.3f".format(v38CounterpartyMs)}ms -> v39=${"%.3f".format(v39CounterpartyMs)}ms",
            )
            assertTrue(
                "Expected v39 self-transfer window latency (${v39SelfTransferMs}ms) to be faster than v38 (${v38SelfTransferMs}ms)",
                v39SelfTransferMs < v38SelfTransferMs,
            )
            assertTrue(
                "Expected v39 counterparty lookup latency (${v39CounterpartyMs}ms) to be faster than v38 (${v38CounterpartyMs}ms)",
                v39CounterpartyMs < v38CounterpartyMs,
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

    private fun seedLargeTransferDataset(
        sqliteDb: SupportSQLiteDatabase,
        rowCount: Int,
        baseTime: Long,
    ) {
        sqliteDb.beginTransaction()
        try {
            val smsStmt = sqliteDb.compileStatement(INSERT_BENCH_SMS_SQL)
            val txnStmt = sqliteDb.compileStatement(INSERT_BENCH_TXN_SQL)
            for (i in 1..rowCount) {
                val ts = baseTime + i * 1_000L
                val smsId = "sms_bench_$i"
                val isTransfer = i % 5 == 0
                val counterparty =
                    when {
                        !isTransfer -> null
                        i % 2_000 == 0 -> "9999"
                        else -> (1_000 + (i % 500)).toString()
                    }
                smsStmt.clearBindings()
                smsStmt.bindString(1, smsId)
                smsStmt.bindLong(2, ts)
                smsStmt.bindLong(3, ts)
                smsStmt.bindLong(4, ts)
                smsStmt.executeInsert()

                txnStmt.clearBindings()
                txnStmt.bindString(1, "txn_bench_$i")
                txnStmt.bindString(2, smsId)
                if (counterparty != null) txnStmt.bindString(3, counterparty) else txnStmt.bindNull(3)
                txnStmt.bindString(4, if (isTransfer) "INTERNAL_TRANSFER" else "POSTED_EXPENSE")
                txnStmt.bindString(5, "rrn_bench_$i")
                txnStmt.bindLong(6, ts)
                txnStmt.bindLong(7, ts)
                txnStmt.bindLong(8, ts)
                txnStmt.executeInsert()
            }
            sqliteDb.setTransactionSuccessful()
        } finally {
            sqliteDb.endTransaction()
        }
    }

    private fun measureMedianMillis(
        sqliteDb: SupportSQLiteDatabase,
        iterations: Int,
        sql: String,
    ): Double {
        // Warm up once before timing.
        sqliteDb.query(sql).use { it.count }
        val samplesNanos = LongArray(iterations)
        for (i in 0 until iterations) {
            val start = System.nanoTime()
            sqliteDb.query(sql).use { it.count }
            samplesNanos[i] = System.nanoTime() - start
        }
        samplesNanos.sort()
        return samplesNanos[iterations / 2] / 1_000_000.0
    }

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

    private companion object {
        const val STATE_ACCOUNT_KIND_OCCURRED_INDEX =
            "index_financial_transactions_state_accountKind_occurredAtEpochMillis"
        const val STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX =
            "index_financial_transactions_state_accountKind_counterpartyLast4"
        const val INTERNAL_TRANSFER_IN_WINDOW_SQL =
            "SELECT * FROM financial_transactions " +
                "WHERE state = 'INTERNAL_TRANSFER' " +
                "AND accountKind = 'BANK_ACCOUNT' " +
                "AND occurredAtEpochMillis BETWEEN 1700000000000 AND 1760000000000 " +
                "ORDER BY occurredAtEpochMillis ASC"
        const val BANK_SELF_TRANSFER_CANDIDATES_IN_WINDOW_SQL =
            "SELECT * FROM financial_transactions " +
                "WHERE state = 'POSTED_EXPENSE' " +
                "AND accountKind = 'BANK_ACCOUNT' " +
                "AND direction IN ('DEBIT', 'CREDIT') " +
                "AND pairedSourceSmsId IS NULL " +
                "AND occurredAtEpochMillis BETWEEN 1700000000000 AND 1760000000000 " +
                "ORDER BY occurredAtEpochMillis ASC"
        const val INTERNAL_TRANSFER_BY_COUNTERPARTY_SQL =
            "SELECT * FROM financial_transactions " +
                "WHERE state = 'INTERNAL_TRANSFER' " +
                "AND accountKind = 'BANK_ACCOUNT' " +
                "AND counterpartyLast4 IN ('4321', '5678')"
        const val BENCH_COUNTERPARTY_SQL =
            "SELECT * FROM financial_transactions " +
                "WHERE state = 'INTERNAL_TRANSFER' " +
                "AND accountKind = 'BANK_ACCOUNT' " +
                "AND counterpartyLast4 IN ('9999')"
        const val INSERT_BENCH_SMS_SQL =
            "INSERT INTO sms_message_meta (" +
                "smsId, senderAddress, previewBody, timestampEpochMillis, " +
                "simSlot, category, createdAt, updatedAt" +
                ") VALUES (?, 'AD-HDFCBK', 'Bank alert', ?, 0, 'Transactions', ?, ?)"
        const val INSERT_BENCH_TXN_SQL =
            "INSERT INTO financial_transactions (" +
                "id, sourceSmsId, pairedSourceSmsId, accountId, counterpartyAccountId, " +
                "institution, accountKind, last4, counterpartyLast4, state, mandateStatus, " +
                "supersededByTransactionId, matchedMandateId, umnOrMandateRef, rrn, " +
                "merchantRaw, merchantNormalized, merchantDisplayName, amountPaise, " +
                "maxMandateCapPaise, scheduledDebitEpochMillis, occurredAtEpochMillis, " +
                "paymentRail, direction, reportedBalanceAfterPaise, availableLimitAfterPaise, " +
                "confidence, userOverridden, createdAt, updatedAt, currencyCode" +
                ") VALUES (" +
                "?, ?, NULL, 'bank_hdfc_1234', NULL, 'HDFC Bank', 'BANK_ACCOUNT', '1234', ?, ?, 'NONE', " +
                "NULL, NULL, NULL, ?, 'MERCHANT', 'merchant', 'Merchant', 49900, NULL, NULL, ?, " +
                "'UPI', 'DEBIT', NULL, NULL, 0.95, 0, ?, ?, 'INR')"

        fun buildTransferWindowSql(
            minTs: Long,
            maxTs: Long,
        ): String =
            "SELECT * FROM financial_transactions " +
                "WHERE state = 'INTERNAL_TRANSFER' AND accountKind = 'BANK_ACCOUNT' " +
                "AND occurredAtEpochMillis BETWEEN $minTs AND $maxTs ORDER BY occurredAtEpochMillis ASC"

        fun buildSelfTransferWindowSql(
            minTs: Long,
            maxTs: Long,
        ): String =
            "SELECT * FROM financial_transactions " +
                "WHERE state = 'POSTED_EXPENSE' AND accountKind = 'BANK_ACCOUNT' " +
                "AND direction IN ('DEBIT', 'CREDIT') AND pairedSourceSmsId IS NULL " +
                "AND occurredAtEpochMillis BETWEEN $minTs AND $maxTs ORDER BY occurredAtEpochMillis ASC"
    }
}
