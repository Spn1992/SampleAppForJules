package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadows.ShadowLooper
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookDuplicateMergeUnitTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    @Suppress("LongMethod")
    @Test
    fun fuzzyMatcher_matchesRrnAndFuzzyAcrossSourcesAndRejectsIncompatibleRows() {
        val baseTime = 1_795_000_000_000L
        val smsSwiggy =
            sampleTxn(
                id = "sms_1",
                sourceSmsId = "1001",
                merchant = "Swiggy India Pvt Ltd",
                amountPaise = 45_000L,
                occurredAt = baseTime,
                last4 = "4321",
                rrn = "431234567890",
            )
        val manualSwiggy =
            sampleTxn(
                id = "${MANUAL_CASH_ID_PREFIX}m1",
                sourceSmsId = "manual_${MANUAL_CASH_ID_PREFIX}m1",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                occurredAt = baseTime + 2 * 60 * 60 * 1000L,
                last4 = "0000",
            )
        val importedByRrn =
            sampleTxn(
                id = "csv_import_1",
                sourceSmsId = "csv_import_1",
                merchant = "ONLINE FOOD ORDER",
                amountPaise = 45_000L,
                occurredAt = baseTime + 48 * 60 * 60 * 1000L,
                last4 = "4321",
                rrn = "431234567890",
            )
        val tooOld =
            sampleTxn(
                id = "sms_old",
                sourceSmsId = "1002",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                occurredAt = baseTime + 36 * 60 * 60 * 1000L,
                last4 = "4321",
            )
        val wrongLast4 =
            sampleTxn(
                id = "sms_other_card",
                sourceSmsId = "1003",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                occurredAt = baseTime + 1_000L,
                last4 = "9999",
            )
        val wrongCurrency =
            sampleTxn(
                id = "sms_usd",
                sourceSmsId = "1004",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                occurredAt = baseTime + 1_000L,
                last4 = "4321",
                currencyCode = "USD",
            )

        val pairs =
            PassbookDuplicateMatcher.findLiveDuplicatePairs(
                transactions = listOf(smsSwiggy, manualSwiggy, importedByRrn, tooOld, wrongLast4, wrongCurrency),
            )

        val pairKeys = pairs.map { it.pairKey }.toSet()
        assertTrue(PassbookDuplicateMatcher.canonicalDuplicatePairKey(smsSwiggy.id, manualSwiggy.id) in pairKeys)
        assertTrue(PassbookDuplicateMatcher.canonicalDuplicatePairKey(smsSwiggy.id, importedByRrn.id) in pairKeys)
        assertFalse(PassbookDuplicateMatcher.canonicalDuplicatePairKey(smsSwiggy.id, tooOld.id) in pairKeys)
        assertFalse(PassbookDuplicateMatcher.canonicalDuplicatePairKey(smsSwiggy.id, wrongLast4.id) in pairKeys)
        assertFalse(PassbookDuplicateMatcher.canonicalDuplicatePairKey(smsSwiggy.id, wrongCurrency.id) in pairKeys)

        val rrnPair =
            pairs.first {
                it.pairKey == PassbookDuplicateMatcher.canonicalDuplicatePairKey(smsSwiggy.id, importedByRrn.id)
            }
        assertEquals(PassbookDuplicateMatchReason.RRN_MATCH, rrnPair.reason)

        val fuzzyPair =
            pairs.first {
                it.pairKey == PassbookDuplicateMatcher.canonicalDuplicatePairKey(smsSwiggy.id, manualSwiggy.id)
            }
        assertEquals(PassbookDuplicateMatchReason.FUZZY_MATCH, fuzzyPair.reason)
        assertEquals(smsSwiggy.id, fuzzyPair.keptTransaction.id)
        assertEquals(manualSwiggy.id, fuzzyPair.droppedTransaction.id)
    }

    @Test
    fun fuzzyMatcher_respectsMaxFuzzyScanPerBucketBound() {
        val baseTime = 1_795_000_000_000L
        val index = PassbookDuplicateMatcher.DuplicateLookupIndex()
        for (i in 0 until PassbookDuplicateMatcher.MAX_FUZZY_SCAN_PER_BUCKET + 10) {
            val txn =
                sampleTxn(
                    id = "txn_$i",
                    sourceSmsId = "sms_$i",
                    merchant = "Merchant Alpha %03d".format(i),
                    amountPaise = 20_000L,
                    occurredAt = baseTime + i * 1_000L,
                    last4 = "1111",
                )
            index.add(PassbookDuplicateMatcher.DuplicateFingerprint.fromTransaction(txn, ZoneId.systemDefault()))
        }
        val probe =
            sampleTxn(
                id = "probe_late",
                sourceSmsId = "sms_probe",
                merchant = "Merchant Alpha %03d".format(PassbookDuplicateMatcher.MAX_FUZZY_SCAN_PER_BUCKET + 5),
                amountPaise = 20_000L,
                occurredAt = baseTime + 100_000L,
                last4 = "1111",
            )
        // Entry at index 69 is past the 64-entry scan bound on the same day bucket.
        assertTrue(
            index
                .findLiveMatches(
                    PassbookDuplicateMatcher.DuplicateFingerprint.fromTransaction(probe, ZoneId.systemDefault()),
                ).isEmpty(),
        )
    }

    @Test
    fun resolveKeptAndDropped_prefersSmsOverManualThenBalanceThenNewerTimestamp() {
        val baseTime = 1_795_000_000_000L
        val manual =
            sampleTxn(
                id = "${MANUAL_CASH_ID_PREFIX}1",
                sourceSmsId = "manual_${MANUAL_CASH_ID_PREFIX}1",
                merchant = "Uber",
                amountPaise = 30_000L,
                occurredAt = baseTime + 60_000L,
            )
        val smsNoBalance =
            sampleTxn(
                id = "sms_no_bal",
                sourceSmsId = "2001",
                merchant = "Uber",
                amountPaise = 30_000L,
                occurredAt = baseTime,
                reportedBalanceAfterPaise = null,
            )
        val smsWithBalance =
            sampleTxn(
                id = "sms_with_bal",
                sourceSmsId = "2002",
                merchant = "Uber",
                amountPaise = 30_000L,
                occurredAt = baseTime - 30_000L,
                reportedBalanceAfterPaise = 500_000L,
            )
        val smsNewerWithBalance =
            sampleTxn(
                id = "sms_newer_bal",
                sourceSmsId = "2003",
                merchant = "Uber",
                amountPaise = 30_000L,
                occurredAt = baseTime + 120_000L,
                reportedBalanceAfterPaise = 470_000L,
            )

        assertEquals(smsNoBalance.id, PassbookDuplicateMatcher.resolveKeptAndDropped(manual, smsNoBalance).first.id)
        assertEquals(
            smsWithBalance.id,
            PassbookDuplicateMatcher.resolveKeptAndDropped(smsNoBalance, smsWithBalance).first.id,
        )
        assertEquals(
            smsNewerWithBalance.id,
            PassbookDuplicateMatcher.resolveKeptAndDropped(smsWithBalance, smsNewerWithBalance).first.id,
        )
    }

    @Test
    fun mergeTransactionAnnotations_combinesNotesTagsAndCopiesMissingSplitsAndPersonalShare() {
        val kept =
            TransactionAnnotation(
                transactionId = "sms_1",
                note = "Team lunch",
                tags = listOf("work"),
                updatedAtEpochMillis = 100L,
            )
        val dropped =
            TransactionAnnotation(
                transactionId = "manual_1",
                note = "Split with Priya",
                tags = listOf("Work", "reimburse"),
                updatedAtEpochMillis = 200L,
                personalSharePaise = 22_500L,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(
                            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                            amountPaise = 45_000L,
                        ),
                    ),
            )

        val merged =
            PassbookDuplicateMatcher.mergeTransactionAnnotations(
                keptTransactionId = "sms_1",
                keptAnnotation = kept,
                droppedAnnotation = dropped,
                droppedManualExpense = null,
                nowMillis = 300L,
            )

        assertNotNull(merged)
        assertEquals("Team lunch\nSplit with Priya", merged?.note)
        assertEquals(listOf("work", "reimburse"), merged?.tags)
        assertEquals(22_500L, merged?.personalSharePaise)
        assertEquals(1, merged?.categorySplits?.size)
    }

    @Test
    fun roomLocalMetadataStore_roundTripsMergedLinksAndDismissedPairsAcrossReload() =
        runBlocking {
            val dao = database.appMetadataDao()
            val store =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            store.awaitPendingWrites()

            store.recordMergedDuplicateLink(keptTransactionId = "sms_1", droppedTransactionId = "sms_2")
            val pairKey = PassbookDuplicateMatcher.canonicalDuplicatePairKey("sms_3", "sms_4")
            store.dismissDuplicatePair(pairKey)
            store.awaitPendingWrites()

            val reloaded =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            reloaded.awaitPendingWrites()

            assertEquals(1, reloaded.mergedDuplicateLinks.value.size)
            assertEquals(
                "sms_1",
                reloaded.mergedDuplicateLinks.value
                    .first()
                    .keptTransactionId,
            )
            assertEquals(
                "sms_2",
                reloaded.mergedDuplicateLinks.value
                    .first()
                    .droppedTransactionId,
            )
            assertTrue(pairKey in reloaded.dismissedDuplicatePairKeys.value)

            reloaded.removeMergedDuplicateLink("sms_2")
            reloaded.restoreDismissedDuplicatePair(pairKey)
            reloaded.awaitPendingWrites()

            assertTrue(reloaded.mergedDuplicateLinks.value.isEmpty())
            assertFalse(pairKey in reloaded.dismissedDuplicatePairKeys.value)
        }

    @Suppress("LongMethod")
    @Test
    fun viewModel_manualAndSmsMerge_updatesTotalsPreservesMetadataAndUndoRestoresExactState() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            val overrideStore = InMemoryPassbookCategoryOverrideStore()
            val viewModel =
                viewModelTeardown.track(
                    PassbookViewModel(
                        financeAuthSessionManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) },
                        localMetadataStore = metadataStore,
                        categoryOverrideStore = overrideStore,
                        defaultDispatcher = Dispatchers.Main.immediate,
                        ioDispatcher = Dispatchers.Main.immediate,
                    ),
                )
            val smsTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 2 * 24 * 60 * 60 * 1000L
            val smsRecord =
                PassbookSmsRecord(
                    smsId = "sms_swiggy_1",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.450.00 on HDFC Bank Card XX4321 at Swiggy on 28-Nov-26. Avl bal Rs.12,000.00.",
                    timestampEpochMillis = smsTime,
                )
            viewModel.ingestMessages(
                messages = listOf(smsRecord),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
            ShadowLooper.idleMainLooper()
            val smsTxn =
                viewModel.uiState.value.summary.settledActivity
                    .single()
            val spendBeforeManual = viewModel.uiState.value.summary.netSpendPaise

            val manualExpense =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}swiggy_dup",
                    merchantName = "Swiggy",
                    amountPaise = smsTxn.amountPaise,
                    category = PassbookExpenseCategory.TRAVEL,
                    occurredAtEpochMillis = smsTime + 30 * 60 * 1000L,
                    note = "Friday dinner",
                    tags = listOf("dinner", "weekend"),
                )
            viewModel.upsertManualCashExpense(manualExpense)
            ShadowLooper.idleMainLooper()

            val stateWithDuplicate = viewModel.uiState.value
            assertEquals(spendBeforeManual + manualExpense.amountPaise, stateWithDuplicate.summary.netSpendPaise)
            assertEquals(1, stateWithDuplicate.duplicateCandidatePairs.size)
            val pair = stateWithDuplicate.duplicateCandidatePairs.single()
            assertEquals(smsTxn.id, pair.keptTransaction.id)
            assertEquals(manualExpense.id, pair.droppedTransaction.id)

            // Merge the manual entry into the SMS transaction
            viewModel.mergeDuplicateTransactions(pair.keptTransaction.id, pair.droppedTransaction.id)
            ShadowLooper.idleMainLooper()

            val mergedState = viewModel.uiState.value
            assertEquals(spendBeforeManual, mergedState.summary.netSpendPaise)
            assertTrue(mergedState.duplicateCandidatePairs.isEmpty())
            assertTrue(mergedState.manualCashExpenses.none { it.id == manualExpense.id })
            assertEquals("Friday dinner", mergedState.transactionAnnotations[smsTxn.id]?.note)
            assertEquals(listOf("dinner", "weekend"), mergedState.transactionAnnotations[smsTxn.id]?.tags)
            assertEquals(
                PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
                mergedState.categoryKeyOverrides[smsTxn.id],
            )
            val feedback = mergedState.pendingBulkActionFeedback
            assertNotNull(feedback)
            assertTrue(feedback?.kind is PassbookBulkActionKind.Merged)

            // Undo restores exact pre-merge state
            viewModel.undoBulkAction(feedback!!.undoAction)
            ShadowLooper.idleMainLooper()

            val undoneState = viewModel.uiState.value
            assertEquals(spendBeforeManual + manualExpense.amountPaise, undoneState.summary.netSpendPaise)
            assertTrue(undoneState.manualCashExpenses.any { it.id == manualExpense.id })
            assertNull(undoneState.transactionAnnotations[smsTxn.id])
            assertNull(undoneState.categoryKeyOverrides[smsTxn.id])
            assertEquals(1, undoneState.duplicateCandidatePairs.size)
        }

    @Suppress("LongMethod")
    @Test
    fun viewModel_smsAndSmsMerge_hidesSecondaryPreservingGoldenMessageSafetyAndDismissPersists() =
        runBlocking {
            val dao = database.appMetadataDao()
            val metadataStore =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = dao,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            metadataStore.awaitPendingWrites()
            val viewModel =
                viewModelTeardown.track(
                    PassbookViewModel(
                        financeAuthSessionManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) },
                        localMetadataStore = metadataStore,
                        defaultDispatcher = Dispatchers.Main.immediate,
                        ioDispatcher = Dispatchers.Main.immediate,
                    ),
                )
            val baseTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 3 * 24 * 60 * 60 * 1000L
            val smsA =
                PassbookSmsRecord(
                    smsId = "sms_dup_a",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.800.00 on HDFC Bank Card XX1234 at Zomato on 27-Nov-26.",
                    timestampEpochMillis = baseTime,
                )
            val smsB =
                PassbookSmsRecord(
                    smsId = "sms_dup_b",
                    senderAddress = "HDFCBK",
                    body = "Rs.800.00 debited from HDFC Card XX1234 at Zomato India on 27-Nov-26. Avl bal Rs.9,200.00.",
                    timestampEpochMillis = baseTime + 5 * 60 * 1000L,
                )
            viewModel.ingestMessages(
                messages = listOf(smsA, smsB),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
            ShadowLooper.idleMainLooper()

            assertEquals(2, viewModel.uiState.value.summary.settledActivity.size)
            assertEquals(1, viewModel.uiState.value.duplicateCandidatePairs.size)
            val pair =
                viewModel.uiState.value.duplicateCandidatePairs
                    .single()

            viewModel.mergeDuplicateTransactions(pair.keptTransaction.id, pair.droppedTransaction.id)
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()

            val mergedState = viewModel.uiState.value
            assertEquals(1, mergedState.summary.settledActivity.size)
            assertEquals(80_000L, mergedState.summary.netSpendPaise)
            assertEquals(1, mergedState.mergedDuplicateLinks.size)

            // Undo and then dismiss as "Not a duplicate"
            viewModel.undoBulkAction(mergedState.pendingBulkActionFeedback!!.undoAction)
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()
            assertEquals(2, viewModel.uiState.value.summary.settledActivity.size)
            assertEquals(1, viewModel.uiState.value.duplicateCandidatePairs.size)

            viewModel.dismissDuplicatePair(pair.keptTransaction.id, pair.droppedTransaction.id)
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()
            assertTrue(
                viewModel.uiState.value.duplicateCandidatePairs
                    .isEmpty(),
            )
            assertTrue(pair.pairKey in viewModel.uiState.value.dismissedDuplicatePairKeys)
        }

    @Test
    fun viewModel_whenFinanceLocked_blocksMergeDismissAndUndo() =
        runBlocking {
            val authManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) }
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            val viewModel =
                viewModelTeardown.track(
                    PassbookViewModel(
                        financeAuthSessionManager = authManager,
                        localMetadataStore = metadataStore,
                        defaultDispatcher = Dispatchers.Main.immediate,
                        ioDispatcher = Dispatchers.Main.immediate,
                    ),
                )
            val baseTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 2 * 24 * 60 * 60 * 1000L
            val smsRecord =
                PassbookSmsRecord(
                    smsId = "sms_lock_1",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.300.00 on HDFC Bank Card XX4321 at Uber on 28-Nov-26.",
                    timestampEpochMillis = baseTime,
                )
            viewModel.ingestMessages(
                messages = listOf(smsRecord),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
            ShadowLooper.idleMainLooper()
            val smsTxn =
                viewModel.uiState.value.summary.settledActivity
                    .single()
            val manual =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}uber_lock",
                    merchantName = "Uber",
                    amountPaise = smsTxn.amountPaise,
                    occurredAtEpochMillis = baseTime + 10 * 60 * 1000L,
                )
            viewModel.upsertManualCashExpense(manual)
            ShadowLooper.idleMainLooper()
            assertEquals(1, viewModel.uiState.value.duplicateCandidatePairs.size)

            // Lock finance session
            authManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            authManager.lockSession()
            ShadowLooper.idleMainLooper()
            assertTrue(viewModel.uiState.value.isFinanceLocked)
            assertTrue(
                viewModel.uiState.value.duplicateCandidatePairs
                    .isEmpty(),
            )

            // Mutations while locked must be rejected
            viewModel.mergeDuplicateTransactions(smsTxn.id, manual.id)
            viewModel.dismissDuplicatePair(smsTxn.id, manual.id)
            assertTrue(metadataStore.mergedDuplicateLinks.value.isEmpty())
            assertTrue(metadataStore.dismissedDuplicatePairKeys.value.isEmpty())
            assertTrue(metadataStore.manualCashExpenses.value.any { it.id == manual.id })
        }

    @Suppress("LongParameterList")
    private fun sampleTxn(
        id: String,
        sourceSmsId: String,
        merchant: String,
        amountPaise: Long,
        occurredAt: Long,
        last4: String = "0000",
        rrn: String? = null,
        currencyCode: String = "INR",
        direction: TransactionDirection = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise: Long? = null,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = sourceSmsId,
            accountId = "acct_$last4",
            institution = if (last4 == "0000") "Cash" else "HDFC",
            accountKind = if (last4 == "0000") AccountKind.WALLET else AccountKind.CREDIT_CARD,
            last4 = last4,
            state = FinancialTransactionState.POSTED_EXPENSE,
            rrn = rrn,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAt,
            paymentRail = if (last4 == "0000") PaymentRail.WALLET else PaymentRail.CARD,
            direction = direction,
            reportedBalanceAfterPaise = reportedBalanceAfterPaise,
            currencyCode = currencyCode,
        )
}
