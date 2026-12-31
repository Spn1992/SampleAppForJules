package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookSharedDuplicateFilteringTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Test
    fun sharedHelper_excludesDroppedDuplicateIdsAndPreservesKeptOrderAndRawLinks() {
        val baseTime = epochMillis(2025, 11, 15, hour = 10)
        val kept = sampleTxn(id = "txn_kept", merchant = "Swiggy", amountPaise = 45_000L, occurredAt = baseTime)
        val dropped = sampleTxn(id = "txn_dropped", merchant = "Swiggy", amountPaise = 45_000L, occurredAt = baseTime + 1_000L)
        val unrelated = sampleTxn(id = "txn_other", merchant = "Uber", amountPaise = 22_000L, occurredAt = baseTime + 2_000L)
        val links = listOf(PassbookDuplicateMergeLink("txn_kept", "txn_dropped", baseTime + 5_000L))

        assertEquals(emptySet<String>(), PassbookDuplicateMatcher.droppedTransactionIds(emptyList()))
        assertEquals(setOf("txn_dropped"), PassbookDuplicateMatcher.droppedTransactionIds(links))

        val filtered = PassbookDuplicateMatcher.excludeMergedDuplicates(listOf(kept, dropped, unrelated), links)
        assertEquals(listOf("txn_kept", "txn_other"), filtered.map { it.id })
        assertEquals(1, links.size)
        assertEquals("txn_dropped", links.single().droppedTransactionId)
    }

    @Test
    fun fullSettledExportAndCache_excludeMergedDuplicatesAndInvalidateOnMergeAndUndo() {
        val fx = createFixture()
        try {
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(3, fx.vm.uiState.value.fullSettledExportCount)
            assertEquals(1, fx.dao.snapshotCalls.get())

            assertTrue(fx.vm.mergeDuplicateTransactions("txn_dup_kept", "txn_dup_drop").isSuccess)
            ShadowLooper.idleMainLooper()
            val mergeUndo =
                fx.vm.uiState.value.pendingBulkActionFeedback
                    ?.undoAction
            assertNotNull(mergeUndo)

            // Cache must invalidate after merge without waiting for TTL expiry.
            val csvAfterMerge = exportFullSettledCsv(fx.vm)
            assertEquals(2, fx.dao.snapshotCalls.get())
            assertEquals(3, csvAfterMerge.trim().lines().size)
            assertFalse(csvAfterMerge.contains("DroppedDupMarker"))
            assertTrue(csvAfterMerge.contains("KeptDupMarker"))

            val pdfAfterMerge = exportFullSettledPdf(fx.vm)
            assertTrue(pdfAfterMerge.startsWith("%PDF-"))
            assertEquals(
                PassbookCsvExportFeedback.Success(2, PassbookCsvExportScope.FULL_SETTLED, PassbookExportFormat.PDF),
                fx.vm.uiState.value.csvExportFeedback,
            )

            // Warm cache again, then undo merge -> cache invalidates and dropped row is restored.
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(2, fx.vm.uiState.value.fullSettledExportCount)
            val snapshotsBeforeUndo = fx.dao.snapshotCalls.get()

            fx.vm.undoBulkAction(requireNotNull(mergeUndo))
            ShadowLooper.idleMainLooper()

            val csvAfterUndo = exportFullSettledCsv(fx.vm)
            assertEquals(snapshotsBeforeUndo + 1, fx.dao.snapshotCalls.get())
            assertEquals(4, csvAfterUndo.trim().lines().size)
            assertTrue(csvAfterUndo.contains("DroppedDupMarker"))
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            fx.db.close()
        }
    }

    @Test
    fun loadAccountBalanceHistoryTransactions_excludesMergedDuplicatesAndRestoresAfterUndo() {
        val fx = createFixture()
        try {
            val initial = runBlocking { fx.vm.loadAccountBalanceHistoryTransactions("bank_hdfc_1234") }
            assertEquals(listOf("txn_other", "txn_dup_kept", "txn_dup_drop"), initial.map { it.id })

            assertTrue(fx.vm.mergeDuplicateTransactions("txn_dup_kept", "txn_dup_drop").isSuccess)
            ShadowLooper.idleMainLooper()
            val mergeUndo =
                requireNotNull(
                    fx.vm.uiState.value.pendingBulkActionFeedback
                        ?.undoAction,
                )

            val afterMerge = runBlocking { fx.vm.loadAccountBalanceHistoryTransactions("bank_hdfc_1234") }
            assertEquals(listOf("txn_other", "txn_dup_kept"), afterMerge.map { it.id })
            // Raw persisted rows remain intact in SQLite.
            val persisted = runBlocking { fx.db.passbookDao().getTransactionsSnapshot() }
            assertEquals(3, persisted.size)

            fx.vm.undoBulkAction(mergeUndo)
            ShadowLooper.idleMainLooper()

            val afterUndo = runBlocking { fx.vm.loadAccountBalanceHistoryTransactions("bank_hdfc_1234") }
            assertEquals(listOf("txn_other", "txn_dup_kept", "txn_dup_drop"), afterUndo.map { it.id })
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            fx.db.close()
        }
    }

    @Test
    fun budgetAlertEvaluationSupport_excludesMergedDuplicatesFromCurrentAndRolloverHistory() =
        runBlocking {
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val activeYm = YearMonth.of(2026, 12)
                val priorYm = YearMonth.of(2026, 11)
                val decBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(activeYm, istZone)
                val novBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(priorYm, istZone)
                val novMs = novBounds.first + 3_600_000L
                val decMs = decBounds.first + 3_600_000L

                db.passbookMonthlyBudgetDao().upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                        updatedAtEpochMillis = decMs,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY,
                        rolloverStartYearMonth = priorYm.toString(),
                    ),
                )
                val localStore =
                    RoomPassbookLocalMetadataStore(
                        context = context,
                        appMetadataDao = db.appMetadataDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                localStore.recordMergedDuplicateLink("nov_kept", "nov_drop")
                localStore.recordMergedDuplicateLink("dec_kept", "dec_drop")

                val novTxns =
                    listOf(
                        sampleTxn("nov_kept", "Swiggy", 40_000L, novMs),
                        sampleTxn("nov_drop", "Swiggy", 40_000L, novMs + 1_000L),
                    )
                val decTxns =
                    listOf(
                        sampleTxn("dec_kept", "Swiggy", 90_000L, decMs),
                        sampleTxn("dec_drop", "Swiggy", 90_000L, decMs + 1_000L),
                    )

                val summary =
                    PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                        yearMonth = activeYm,
                        monthTransactions = decTxns,
                        daos =
                            PassbookBudgetEvaluationDaos(
                                budgetDao = db.passbookMonthlyBudgetDao(),
                                categoryOverrideDao = db.passbookCategoryOverrideDao(),
                                appMetadataDao = db.appMetadataDao(),
                            ),
                        monthBounds = decBounds,
                        zoneId = istZone,
                        loadHistoricalTransactions = { _, _ -> novTxns },
                    )

                // Nov spend = 40_000 (excluding nov_drop) -> rollover surplus = 60_000 -> Dec effective limit = 160_000.
                // Dec spend = 90_000 (excluding dec_drop) -> 56% of 160_000 -> no alert.
                assertEquals(90_000L, summary.overallProgress?.spentPaise)
                assertEquals(160_000L, summary.overallProgress?.effectiveLimitPaise)
                assertTrue(summary.activeAlerts.isEmpty())
            } finally {
                db.close()
            }
        }

    private fun createFixture(): Fixture {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val countingDao = SnapshotCountingPassbookDao(db.passbookDao())
        val repo = OfflinePassbookRepository(countingDao)
        val metadataStore = InMemoryPassbookLocalMetadataStore()
        seedDuplicateTransactions(repo)
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = epochMillis(2025, 11, 20),
                engine = PassbookLedgerEngine(),
                repository = repo,
                financeAuthSessionManager = FinanceAuthSessionManager(),
                localMetadataStore = metadataStore,
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            ).also(viewModelTeardown::track)
        ShadowLooper.idleMainLooper()
        return Fixture(db, countingDao, vm)
    }

    private fun seedDuplicateTransactions(repo: OfflinePassbookRepository) =
        runBlocking {
            val t1 = epochMillis(2025, 11, 10, hour = 10)
            val t2 = epochMillis(2025, 11, 10, hour = 11)
            val t3 = epochMillis(2025, 11, 12, hour = 10)
            repo.upsertSmsMessages(
                listOf(
                    PassbookSmsRecord("sms_drop", "HDFCBK", "Rs.450.00 debited Swiggy", t1),
                    PassbookSmsRecord("sms_kept", "HDFCBK", "Rs.450.00 debited Swiggy", t2),
                    PassbookSmsRecord("sms_other", "HDFCBK", "Rs.220.00 debited Uber", t3),
                ),
            )
            repo.persistDerivedLedgerDelta(
                accounts =
                    listOf(
                        FinancialAccountRef(
                            accountId = "bank_hdfc_1234",
                            institution = "HDFC Bank",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "1234",
                            displayName = "HDFC Bank ••1234",
                            reportedBalancePaise = 4_500_000L,
                            availableCreditLimitPaise = null,
                            lastSmsTimestampMillis = t3,
                            lastSmsId = "sms_other",
                        ),
                    ),
                transactions =
                    listOf(
                        sampleTxn("txn_dup_drop", "DroppedDupMarker", 45_000L, t1, normalized = "swiggy")
                            .copy(sourceSmsId = "sms_drop", reportedBalanceAfterPaise = 5_000_000L),
                        sampleTxn("txn_dup_kept", "KeptDupMarker", 45_000L, t2, normalized = "swiggy")
                            .copy(sourceSmsId = "sms_kept", reportedBalanceAfterPaise = 4_955_000L),
                        sampleTxn("txn_other", "Uber", 22_000L, t3, normalized = "uber")
                            .copy(sourceSmsId = "sms_other", reportedBalanceAfterPaise = 4_933_000L),
                    ),
                nowMillis = t3,
                pruneHiddenSuppressed = false,
            )
        }

    private fun exportFullSettledCsv(vm: PassbookViewModel): String {
        val out = ByteArrayOutputStream()
        vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { out }
        ShadowLooper.idleMainLooper()
        return out.toString(Charsets.UTF_8)
    }

    private fun exportFullSettledPdf(vm: PassbookViewModel): String {
        val out = ByteArrayOutputStream()
        vm.exportPdfToStream(PassbookCsvExportScope.FULL_SETTLED) { out }
        ShadowLooper.idleMainLooper()
        return out.toByteArray().decodeToString()
    }

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(hour, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private class Fixture(
        val db: PrivateSmsDatabase,
        val dao: SnapshotCountingPassbookDao,
        val vm: PassbookViewModel,
    )

    private class SnapshotCountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val snapshotCalls = AtomicInteger(0)

        override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
            snapshotCalls.incrementAndGet()
            return delegate.getTransactionsSnapshot()
        }
    }
}

private fun sampleTxn(
    id: String,
    merchant: String,
    amountPaise: Long,
    occurredAt: Long,
    normalized: String = merchant.lowercase(),
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "sms_$id",
        accountId = "bank_hdfc_1234",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = merchant,
        merchantNormalized = normalized,
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
    )
