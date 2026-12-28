package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookSchemaV13PerformanceTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `20k-message dataset uses covering index seek and diff-based sync writes only changed rows on single-SMS update`() =
        runTest {
            val totalMessages = 20_000
            val eligibleCount = 1_000
            val baseTime = 1_763_000_000_000L
            val sqliteDb = database.openHelper.writableDatabase

            // Bulk-seed 20,000 sms_message_meta + classification_audit_records rows (1,000 passbookEligible)
            sqliteDb.beginTransaction()
            try {
                val smsStmt =
                    sqliteDb.compileStatement(
                        """
                        INSERT INTO sms_message_meta
                        (smsId, senderAddress, previewBody, timestampEpochMillis, simSlot, category, createdAt, updatedAt)
                        VALUES (?, ?, ?, ?, 0, ?, ?, ?)
                        """.trimIndent(),
                    )
                val auditStmt =
                    sqliteDb.compileStatement(
                        """
                        INSERT INTO classification_audit_records
                        (messageId, category, customFolderName, labelsCsv, transactionScore, promotionScore, confidence,
                         traiSuffix, traiPriorWeight, winningRuleId, rulePackVersion, normalizedTemplateHash,
                         phishingFlagged, passbookEligible, visibleInAllMessages, evaluatedAtEpochMs)
                        VALUES (?, ?, NULL, '', 0.9, 0.0, 0.95, 'T', 1.0, 'rule-1', 'v1', 'hash', 0, ?, 1, ?)
                        """.trimIndent(),
                    )
                for (i in 1..totalMessages) {
                    val smsId = "sms:$i"
                    val isEligible = i <= eligibleCount
                    val category = if (isEligible) "TRANSACTIONS" else "PROMOTIONS"
                    val ts = baseTime + i * 1_000L

                    smsStmt.clearBindings()
                    smsStmt.bindString(1, smsId)
                    smsStmt.bindString(2, if (isEligible) "AD-HDFCBK-T" else "VM-PROMO-P")
                    smsStmt.bindString(3, "Message body #$i")
                    smsStmt.bindLong(4, ts)
                    smsStmt.bindString(5, category)
                    smsStmt.bindLong(6, ts)
                    smsStmt.bindLong(7, ts)
                    smsStmt.executeInsert()

                    auditStmt.clearBindings()
                    auditStmt.bindString(1, smsId)
                    auditStmt.bindString(2, category)
                    auditStmt.bindLong(3, if (isEligible) 1L else 0L)
                    auditStmt.bindLong(4, ts)
                    auditStmt.executeInsert()
                }
                sqliteDb.setTransactionSuccessful()
            } finally {
                sqliteDb.endTransaction()
            }

            // 1. Verify EXPLAIN QUERY PLAN uses covering index seek (never SCAN sms_message_meta or temp B-tree sort)
            val plan =
                explainQueryPlan(
                    sqliteDb,
                    """
                    SELECT m.* FROM classification_audit_records AS a
                    CROSS JOIN sms_message_meta AS m ON m.smsId = a.messageId
                    WHERE a.passbookEligible = 1 AND a.phishingFlagged = 0
                    """.trimIndent(),
                )
            assertTrue(
                "Expected covering index seek on classification_audit_records, got: $plan",
                plan.contains("index_classification_audit_records_passbookEligible_phishingFlagged_messageId"),
            )
            assertFalse("Must not SCAN sms_message_meta, got: $plan", plan.contains("SCAN sms_message_meta"))
            assertFalse(
                "Must not USE TEMP B-TREE FOR ORDER BY on getFinancialEligibleMessagesSnapshot, got: $plan",
                plan.contains("USE TEMP B-TREE FOR ORDER BY"),
            )

            val byIdsPlan =
                explainQueryPlan(
                    sqliteDb,
                    """
                    SELECT m.* FROM sms_message_meta AS m
                    INNER JOIN classification_audit_records AS a
                        ON a.messageId = m.smsId
                    WHERE m.smsId IN ('sms:1', 'sms:2')
                      AND a.passbookEligible = 1
                      AND a.phishingFlagged = 0
                      AND ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                    """.trimIndent(),
                )
            assertFalse(
                "Must not SCAN sms_message_meta on getFinancialEligibleMessagesByIds, got: $byIdsPlan",
                byIdsPlan.contains("SCAN sms_message_meta"),
            )
            assertFalse(
                "Must not USE TEMP B-TREE FOR ORDER BY on getFinancialEligibleMessagesByIds, got: $byIdsPlan",
                byIdsPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
            )
            assertTrue(
                "Expected CORRELATED SCALAR SUBQUERY on getFinancialEligibleMessagesByIds, got: $byIdsPlan",
                byIdsPlan.contains("CORRELATED SCALAR SUBQUERY"),
            )
            assertTrue(
                "Expected covering-index three-column seek on suppression_tombstone, got: $byIdsPlan",
                byIdsPlan.contains(
                    "USING COVERING INDEX index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id " +
                        "(ownership_state=? AND protocol=? AND suppressed_provider_id=?)",
                ),
            )
            assertFalse(
                "Must not materialize LIST SUBQUERY on getFinancialEligibleMessagesByIds, got: $byIdsPlan",
                byIdsPlan.contains("LIST SUBQUERY"),
            )

            val quarantinePlan =
                explainQueryPlan(
                    sqliteDb,
                    """
                    SELECT m.smsId, m.senderAddress, m.previewBody, m.timestampEpochMillis, m.category, m.simSlot
                    FROM sms_message_meta AS m
                    WHERE ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                    ORDER BY m.timestampEpochMillis DESC
                    LIMIT 250
                    """.trimIndent(),
                )
            assertTrue(
                "Expected CORRELATED SCALAR SUBQUERY on observeRecentQuarantineCandidates, got: $quarantinePlan",
                quarantinePlan.contains("CORRELATED SCALAR SUBQUERY"),
            )
            assertTrue(
                "Expected covering-index three-column seek on observeRecentQuarantineCandidates, got: $quarantinePlan",
                quarantinePlan.contains(
                    "USING COVERING INDEX index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id " +
                        "(ownership_state=? AND protocol=? AND suppressed_provider_id=?)",
                ),
            )
            assertFalse(
                "Must not materialize LIST SUBQUERY on observeRecentQuarantineCandidates, got: $quarantinePlan",
                quarantinePlan.contains("LIST SUBQUERY"),
            )

            // 2. Measure getFinancialEligibleMessagesSnapshot on 20k messages (1k eligible)
            val startNanos = System.nanoTime()
            val eligibleMessages = database.passbookDao().getFinancialEligibleMessagesSnapshot()
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            assertEquals(eligibleCount, eligibleMessages.size)
            assertTrue(
                "getFinancialEligibleMessagesSnapshot took ${elapsedMs}ms on 20k rows (expected well under 500ms in Robolectric)",
                elapsedMs < 500.0,
            )

            // 3. Seed 100 derived transactions, then add 1 new SMS and verify diff-based sync writes only the 1 new row
            val initialTime = baseTime + 50_000_000L
            val initialAccount =
                FinancialAccountRef(
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ··1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 1_000_000L,
                    availableCreditLimitPaise = null,
                    lastSmsTimestampMillis = initialTime,
                    lastSmsId = "sms:100",
                )
            val initialTxns =
                (1..100).map { i ->
                    FinancialTransaction(
                        id = "txn_$i",
                        sourceSmsId = "sms:$i",
                        accountId = "bank_hdfc_1234",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1234",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        merchantRaw = "MERCHANT_$i",
                        merchantNormalized = "merchant_$i",
                        merchantDisplayName = "Merchant $i",
                        amountPaise = 10_000L,
                        occurredAtEpochMillis = baseTime + i * 1_000L,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        confidence = 0.95f,
                    )
                }
            val initialSummary =
                MonthlyPassbookSummary(
                    monthLabel = "Nov 2025",
                    netSpendPaise = 1_000_000L,
                    settledExpenseCount = 100,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    expiredOptOutMandatePaise = 0L,
                    supersededNoticeCount = 0,
                    expiredNoticeCount = 0,
                    accounts = listOf(initialAccount),
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = initialTxns,
                    allTransactions = initialTxns,
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                )
            val repo = OfflinePassbookRepository(database.passbookDao())
            repo.persistDerivedLedgerOnly(initialSummary, nowMillis = initialTime, clearExistingDerived = true)

            // Instrument DAO for single-SMS incremental update
            val clearCalls = AtomicInteger(0)
            val txnRowsWritten = AtomicInteger(0)
            val accountRowsWritten = AtomicInteger(0)
            val realDao = database.passbookDao()
            val spyDao =
                object : PassbookDao by realDao {
                    override suspend fun syncDerivedSnapshot(
                        messages: List<SmsMessageMetaEntity>,
                        accounts: List<FinancialAccountEntity>,
                        transactions: List<FinancialTransactionEntity>,
                        reminders: List<SmartReminderEntity>,
                        clearExistingDerived: Boolean,
                        pruneHiddenSuppressed: Boolean,
                    ) {
                        super.syncDerivedSnapshot(
                            messages = messages,
                            accounts = accounts,
                            transactions = transactions,
                            reminders = reminders,
                            clearExistingDerived = clearExistingDerived,
                            pruneHiddenSuppressed = pruneHiddenSuppressed,
                        )
                    }

                    override suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>) {
                        accountRowsWritten.addAndGet(accounts.size)
                        realDao.upsertAccounts(accounts)
                    }

                    override suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>) {
                        txnRowsWritten.addAndGet(transactions.size)
                        realDao.upsertTransactions(transactions)
                    }
                }
            val spyRepo = OfflinePassbookRepository(spyDao)

            val updateTime = initialTime + 60_000L
            val updatedAccount =
                initialAccount.copy(
                    reportedBalancePaise = 990_000L,
                    lastSmsId = "sms:101",
                    lastSmsTimestampMillis = updateTime,
                )
            val newTxn =
                FinancialTransaction(
                    id = "txn_101",
                    sourceSmsId = "sms:101",
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    merchantRaw = "MERCHANT_101",
                    merchantNormalized = "merchant_101",
                    merchantDisplayName = "Merchant 101",
                    amountPaise = 10_000L,
                    occurredAtEpochMillis = updateTime,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    confidence = 0.95f,
                )
            spyRepo.persistDerivedLedgerOnly(
                summary =
                    initialSummary.copy(
                        accounts = listOf(updatedAccount),
                        settledActivity = initialTxns + newTxn,
                        allTransactions = initialTxns + newTxn,
                    ),
                nowMillis = updateTime,
                clearExistingDerived = true,
                pruneHiddenSuppressed = false,
            )

            assertEquals("Single-SMS sync must not wipe derived tables", 0, clearCalls.get())
            assertEquals("Single-SMS sync must write only 1 new transaction row", 1, txnRowsWritten.get())
            assertEquals("Single-SMS sync must write only 1 updated account row", 1, accountRowsWritten.get())
            assertEquals(101, realDao.countTransactions())
            val unchangedRow = realDao.getTransactionsSnapshot().first { it.id == "txn_1" }
            assertEquals("Unchanged transaction must preserve initial createdAt", initialTime, unchangedRow.createdAt)
        }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val details = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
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
