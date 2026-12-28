package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ChunkScopedRestoreDaoLookupTest {
    private lateinit var db: PrivateSmsDatabase
    private val nowMillis = 1_765_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `all chunk-scoped restore lookup queries use indexed SEARCH with no SCAN or TEMP B-TREE`() {
        val sqliteDb = db.openHelper.writableDatabase
        val queries =
            listOf(
                "SELECT * FROM user_transaction_overrides WHERE transactionId IN ('tx-1', 'tx-2')",
                "SELECT * FROM smart_reminders WHERE reminderId IN ('rem-1', 'rem-2')",
                "SELECT * FROM smart_reminders WHERE linkedTransactionId IN ('tx-1', 'tx-2')",
                "SELECT * FROM trusted_senders WHERE normalized_address IN ('+919800000001', '+919800000002')",
                "SELECT * FROM trai_1909_reports WHERE report_id IN ('rep-1', 'rep-2')",
                "SELECT * FROM passbook_monthly_budgets WHERE scope_key IN ('OVERALL', 'CATEGORY:FOOD') AND year_month IN ('2026-01', '2026-02')",
                "SELECT * FROM passbook_recurring_commitments WHERE merchant_key IN ('netflix', 'spotify')",
                "SELECT * FROM passbook_savings_goals WHERE goal_id IN ('g-1', 'g-2')",
                "SELECT goal_id FROM passbook_savings_goals WHERE goal_id IN ('g-1', 'g-2')",
                "SELECT * FROM passbook_savings_goal_contributions WHERE contribution_id IN ('c-1', 'c-2')",
                "SELECT * FROM passbook_iou_entries WHERE iou_id IN ('iou-1', 'iou-2')",
                "SELECT iou_id FROM passbook_iou_entries WHERE iou_id IN ('iou-1', 'iou-2')",
                "SELECT * FROM passbook_iou_settlement_links WHERE settlement_id IN ('s-1', 's-2')",
                "SELECT * FROM passbook_manual_accounts WHERE account_id IN ('acct-1', 'acct-2')",
                "SELECT * FROM passbook_net_worth_snapshots WHERE snapshot_id IN ('snap-1', 'snap-2')",
                "SELECT * FROM passbook_net_worth_snapshots WHERE month_key IN ('2026-01', '2026-02')",
                "SELECT * FROM imported_statement_batches WHERE batch_id IN ('batch-1', 'batch-2')",
                "SELECT batch_id FROM imported_statement_batches WHERE batch_id IN ('batch-1', 'batch-2')",
                "SELECT * FROM imported_financial_transactions WHERE id IN ('csv_import:b1:1', 'csv_import:b1:2')",
            )
        for (sql in queries) {
            val plan = explainQueryPlan(sqliteDb, sql)
            assertTrue("Expected SEARCH in query plan for [$sql], got:\n$plan", plan.contains("SEARCH "))
            assertFalse("Unexpected SCAN in query plan for [$sql], got:\n$plan", plan.contains("SCAN "))
            assertFalse("Unexpected TEMP B-TREE in query plan for [$sql], got:\n$plan", plan.contains("TEMP B-TREE"))
        }
    }

    @Test
    fun `passbook override and smart reminder lookups chunk past 200 keys and deduplicate dual-key matches`() =
        runTest {
            val total = 650
            val dao = db.passbookDao()
            dao.upsertUserOverrides(
                (1..total).map { idx ->
                    UserTransactionOverrideEntity(
                        transactionId = "tx-$idx",
                        overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                        overriddenMerchantName = "Merchant-$idx",
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            val allTxIds = (1..total).map { "tx-$it" } + "tx-missing"
            assertEquals(total, dao.getOverridesByTransactionIds(allTxIds).size)
            assertTrue(dao.getOverridesByTransactionIds(emptyList()).isEmpty())

            dao.upsertSmsMessages(
                (1..total).map { idx ->
                    SmsMessageMetaEntity(
                        smsId = "sms:$idx",
                        senderAddress = "VM-BANK",
                        previewBody = "Debit $idx",
                        timestampEpochMillis = nowMillis + idx,
                        simSlot = 0,
                        category = "Finance",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    )
                },
            )
            dao.upsertReminders(
                (1..total).map { idx ->
                    SmartReminderEntity(
                        reminderId = "rem-$idx",
                        sourceSmsId = "sms:$idx",
                        linkedTransactionId = "linked-tx-$idx",
                        title = "Bill $idx",
                        provider = "Provider",
                        amountPaise = 10_000L,
                        dueAtEpochMillis = nowMillis + 86_400_000L,
                        umnOrMandateRef = null,
                        accountLast4 = "1234",
                        state = ReminderLifecycleState.ACTIVE,
                        createdAt = nowMillis,
                        updatedAt = nowMillis + idx,
                    )
                },
            )
            val fetched =
                dao.getRemindersByIdsOrLinkedTransactionIds(
                    reminderIds = (1..300).map { "rem-$it" },
                    linkedTransactionIds = (200..total).map { "linked-tx-$it" },
                )
            assertEquals(total, fetched.size)
            assertTrue(dao.getRemindersByIdsOrLinkedTransactionIds(emptyList(), emptyList()).isEmpty())
        }

    @Test
    fun `trusted sender trai report and recurring commitment lookups chunk safely past 600 keys`() =
        runTest {
            val total = 640
            val trustedDao = db.trustedSenderDao()
            trustedDao.upsertAll(
                (1..total).map { idx ->
                    TrustedSenderEntity(
                        trustedId = "ts-$idx",
                        displayAddress = "+9198000${idx.toString().padStart(5, '0')}",
                        normalizedAddress = "+9198000${idx.toString().padStart(5, '0')}",
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            assertEquals(
                total,
                trustedDao.getByNormalizedAddresses((1..total).map { "+9198000${it.toString().padStart(5, '0')}" }).size,
            )
            assertTrue(trustedDao.getByNormalizedAddresses(emptyList()).isEmpty())

            val traiDao = db.trai1909ReportDao()
            traiDao.upsertAll(
                (1..total).map { idx ->
                    Trai1909ReportEntity(
                        reportId = "rep-$idx",
                        senderAddress = "AD-SPAM$idx",
                        normalizedSender = "ad-spam$idx",
                        complaintExcerpt = "Spam $idx",
                        dispatchedPayload = "Payload $idx",
                        status = Trai1909ReportStatus.QUEUED.name,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            assertEquals(total, traiDao.getByIds((1..total).map { "rep-$it" }).size)
            assertTrue(traiDao.getByIds(emptyList()).isEmpty())

            val recurringDao = db.passbookRecurringCommitmentDao()
            recurringDao.upsertAll(
                (1..total).map { idx ->
                    PassbookRecurringCommitmentEntity(
                        merchantKey = "merchant-$idx",
                        lifecycleState = "ACTIVE",
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            assertEquals(total, recurringDao.getByMerchantKeys((1..total).map { "merchant-$it" }).size)
            assertTrue(recurringDao.getByMerchantKeys(emptyList()).isEmpty())
        }

    @Test
    fun `monthly budget composite key lookup stays below SQLite bind limit with over 200 scopes and months`() =
        runTest {
            val total = 260
            val dao = db.passbookMonthlyBudgetDao()
            val scopes = (1..total).map { "MERCHANT:shop-$it" }
            val months = (1..total).map { "2026-${it.toString().padStart(3, '0')}" }
            dao.upsertAll(
                (0 until total).map { idx ->
                    PassbookMonthlyBudgetEntity(
                        scopeKey = scopes[idx],
                        yearMonth = months[idx],
                        limitPaise = 500_000L + idx,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            val fetched = dao.getByScopeKeysAndYearMonths(scopes, months)
            assertEquals(total, fetched.size)
            assertTrue(dao.getByScopeKeysAndYearMonths(emptyList(), months).isEmpty())
            assertTrue(dao.getByScopeKeysAndYearMonths(scopes, emptyList()).isEmpty())
        }

    @Test
    fun `savings goals and IOU parent and child lookups chunk safely past 600 keys`() =
        runTest {
            val total = 620
            val goalDao = db.passbookSavingsGoalDao()
            goalDao.upsertGoals(
                (1..total).map { idx ->
                    PassbookSavingsGoalEntity(
                        goalId = "goal-$idx",
                        name = "Goal $idx",
                        targetAmountPaise = 100_000L,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            goalDao.upsertContributions(
                (1..total).map { idx ->
                    PassbookSavingsGoalContributionEntity(
                        contributionId = "contrib-$idx",
                        goalId = "goal-$idx",
                        amountPaise = 5_000L,
                        occurredAtEpochMillis = nowMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            assertEquals(total, goalDao.getGoalsByIds((1..total).map { "goal-$it" }).size)
            assertEquals(total, goalDao.getExistingGoalIds((1..total).map { "goal-$it" } + "goal-missing").size)
            assertEquals(total, goalDao.getContributionsByIds((1..total).map { "contrib-$it" }).size)

            val iouDao = db.passbookIouDao()
            iouDao.upsertEntries(
                (1..total).map { idx ->
                    PassbookIouEntryEntity(
                        iouId = "iou-$idx",
                        counterpartyName = "Friend $idx",
                        normalizedCounterpartyKey = "friend $idx",
                        direction = "LENT",
                        principalAmountPaise = 50_000L,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            iouDao.upsertSettlementLinks(
                (1..total).map { idx ->
                    PassbookIouSettlementLinkEntity(
                        settlementId = "settle-$idx",
                        iouId = "iou-$idx",
                        amountPaise = 10_000L,
                        settledAtEpochMillis = nowMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            assertEquals(total, iouDao.getEntriesByIds((1..total).map { "iou-$it" }).size)
            assertEquals(total, iouDao.getExistingEntryIds((1..total).map { "iou-$it" } + "iou-missing").size)
            assertEquals(total, iouDao.getSettlementLinksByIds((1..total).map { "settle-$it" }).size)
        }

    @Test
    fun `net worth lookups chunk safely past 600 keys and deduplicate dual-key snapshot matches`() =
        runTest {
            val total = 620
            val netWorthDao = db.passbookNetWorthDao()
            netWorthDao.upsertManualAccounts(
                (1..total).map { idx ->
                    PassbookManualAccountEntity(
                        accountId = "acct-$idx",
                        name = "Account $idx",
                        side = "ASSET",
                        category = "FIXED_DEPOSIT",
                        currentBalancePaise = 100_000L + idx,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            assertEquals(total, netWorthDao.getManualAccountsByIds((1..total).map { "acct-$it" } + "acct-missing").size)
            assertTrue(netWorthDao.getManualAccountsByIds(emptyList()).isEmpty())

            netWorthDao.upsertSnapshots(
                (1..total).map { idx ->
                    val year = 1970 + ((idx - 1) / 12)
                    val month = ((idx - 1) % 12) + 1
                    PassbookNetWorthSnapshotEntity(
                        snapshotId = "snap-$idx",
                        monthKey = "%04d-%02d".format(year, month),
                        liquidAssetsPaise = 50_000L,
                        manualAssetsPaise = 100_000L,
                        cardDuesPaise = 10_000L,
                        manualLiabilitiesPaise = 20_000L,
                        netWorthPaise = 120_000L + idx,
                        capturedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            val overlappingSnapshots =
                netWorthDao.getSnapshotsByIdsOrMonthKeys(
                    snapshotIds = (1..300).map { "snap-$it" } + "snap-missing",
                    monthKeys =
                        (200..total).map { idx ->
                            val year = 1970 + ((idx - 1) / 12)
                            val month = ((idx - 1) % 12) + 1
                            "%04d-%02d".format(year, month)
                        } + "1969-12",
                )
            assertEquals(total, overlappingSnapshots.size)
            assertTrue(netWorthDao.getSnapshotsByIdsOrMonthKeys(emptyList(), emptyList()).isEmpty())
        }

    @Test
    fun `csv import batch and transaction lookups chunk safely past 600 keys`() =
        runTest {
            val total = 620
            val csvDao = db.passbookCsvImportDao()
            csvDao.upsertBatches(
                (1..total).map { idx ->
                    ImportedStatementBatchEntity(
                        batchId = "batch-$idx",
                        fileName = "statement_$idx.csv",
                        sourcePreset = "HDFC_BANK",
                        totalRows = 1,
                        importedCount = 1,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            csvDao.upsertTransactions(
                (1..total).map { idx ->
                    ImportedFinancialTransactionEntity(
                        id = "csv_import:batch-$idx:1",
                        batchId = "batch-$idx",
                        rowNumber = 1,
                        accountId = "csv_hdfc_1234",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1234",
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        merchantRaw = "SWIGGY $idx",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        amountPaise = 50_000L + idx,
                        occurredAtEpochMillis = nowMillis + idx,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                },
            )
            assertEquals(total, csvDao.getBatchesByIds((1..total).map { "batch-$it" } + "batch-missing").size)
            assertTrue(csvDao.getBatchesByIds(emptyList()).isEmpty())
            assertEquals(total, csvDao.getExistingBatchIds((1..total).map { "batch-$it" } + "batch-missing").size)
            assertTrue(csvDao.getExistingBatchIds(emptyList()).isEmpty())
            assertEquals(
                total,
                csvDao.getTransactionsByIds((1..total).map { "csv_import:batch-$it:1" } + "csv_import:missing:1").size,
            )
            assertTrue(csvDao.getTransactionsByIds(emptyList()).isEmpty())
        }

    private fun explainQueryPlan(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val lines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            while (cursor.moveToNext()) {
                val detailIdx = cursor.getColumnIndex("detail")
                lines += if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1)
            }
        }
        return lines.joinToString("\n")
    }
}
