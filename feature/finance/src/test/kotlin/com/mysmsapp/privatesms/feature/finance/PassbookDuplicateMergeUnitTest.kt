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
import kotlinx.coroutines.flow.first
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
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.system.measureTimeMillis

@Suppress("LargeClass")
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

    @Test
    fun findMergeCandidates_matchesExactRrnBeyondSevenDaysAndNormalizesCurrency() {
        val zone = ZoneOffset.UTC
        val baseTime = LocalDateTime.of(2026, 11, 20, 12, 0).toInstant(zone).toEpochMilli()
        val dayMs = 24L * 60L * 60L * 1000L
        val target =
            sampleTxn(
                id = "${MANUAL_CASH_ID_PREFIX}rrn_target",
                sourceSmsId = "manual_rrn_target",
                merchant = "Swiggy",
                amountPaise = 50_000L,
                occurredAt = baseTime,
                rrn = " 431234567890 ",
            )
        val rrnBeyond7Days =
            sampleTxn("sms_rrn_old", "sms_3001", "Unrelated Merchant", 50_000L, baseTime - 14L * dayMs, "4321", "431234567890", " inr ")
        val rrnWrongCurrency =
            sampleTxn("sms_rrn_usd", "sms_3002", "Swiggy", 50_000L, baseTime - 10L * dayMs, "4321", "431234567890", "USD")
        val rrnWrongAmount =
            sampleTxn("sms_rrn_wrong_amt", "sms_3003", "Swiggy", 50_001L, baseTime - 10L * dayMs, "4321", "431234567890")
        val beyond7DaysNoRrn =
            sampleTxn("sms_too_old", "sms_3004", "Swiggy", 50_000L, baseTime - 8L * dayMs, "4321")

        val candidates =
            PassbookDuplicateMatcher.findMergeCandidatesForTransaction(
                target = target,
                allTransactions = listOf(target, rrnBeyond7Days, rrnWrongCurrency, rrnWrongAmount, beyond7DaysNoRrn),
                zoneId = zone,
            )

        assertEquals(1, candidates.size)
        assertEquals(rrnBeyond7Days.id, candidates.single().transaction.id)
        assertTrue(candidates.single().isFuzzyMatch)
        assertEquals(PassbookDuplicateMatchReason.RRN_MATCH, candidates.single().matchReason)
    }

    @Test
    fun findMergeCandidates_matchesFuzzyAcrossMidnightAndSevenDaySameAmountAndExcludesMergedLinks() {
        val zone = ZoneOffset.UTC
        val targetTime = LocalDateTime.of(2026, 11, 20, 23, 30).toInstant(zone).toEpochMilli()
        val afterMidnight = LocalDateTime.of(2026, 11, 21, 0, 30).toInstant(zone).toEpochMilli()
        val fiveDaysEarlier = targetTime - 5L * 24L * 60L * 60L * 1000L

        val target =
            sampleTxn("${MANUAL_CASH_ID_PREFIX}midnight_target", "manual_midnight", "Zomato", 75_000L, targetTime, currencyCode = " inr ")
        val fuzzyAcrossMidnight = sampleTxn("sms_midnight_fuzzy", "sms_4001", "Zomato India Pvt Ltd", 75_000L, afterMidnight, "9876")
        val sameAmountWithin7Days =
            sampleTxn("sms_5d_same_amt", "sms_4002", "Different Store", 75_000L, fiveDaysEarlier, "9876", currencyCode = "inr")
        val alreadyDropped = sampleTxn("sms_already_merged", "sms_4003", "Zomato", 75_000L, afterMidnight + 60_000L, "9876")
        val wrongDirection =
            sampleTxn("sms_credit_same_amt", "sms_4004", "Zomato", 75_000L, afterMidnight, "9876", direction = TransactionDirection.CREDIT)

        val candidates =
            PassbookDuplicateMatcher.findMergeCandidatesForTransaction(
                target = target,
                allTransactions = listOf(target, sameAmountWithin7Days, fuzzyAcrossMidnight, alreadyDropped, wrongDirection),
                mergedLinks = listOf(PassbookDuplicateMergeLink("sms_other", alreadyDropped.id, targetTime)),
                zoneId = zone,
            )

        assertEquals(listOf(fuzzyAcrossMidnight.id, sameAmountWithin7Days.id), candidates.map { it.transaction.id })
        assertTrue(candidates[0].isFuzzyMatch)
        assertEquals(PassbookDuplicateMatchReason.FUZZY_MATCH, candidates[0].matchReason)
        assertFalse(candidates[1].isFuzzyMatch)
        assertNull(candidates[1].matchReason)
    }

    @Test
    fun findMergeCandidates_enforcesTwentyCandidateLimitAndDeterministicSortOrder() {
        val zone = ZoneOffset.UTC
        val baseTime = LocalDateTime.of(2026, 11, 20, 12, 0).toInstant(zone).toEpochMilli()
        val target =
            sampleTxn("${MANUAL_CASH_ID_PREFIX}sort_target", "manual_sort", "Uber", 25_000L, baseTime, rrn = "999888777666")

        val allTxns = mutableListOf(target)
        for (i in 1..25) {
            allTxns.add(sampleTxn("sms_window_%02d".format(i), "sms_w_$i", "Other Merchant $i", 25_000L, baseTime + i * 60_000L, "1234"))
        }
        val manualFuzzy = sampleTxn("${MANUAL_CASH_ID_PREFIX}fuzzy_manual", "manual_fuzzy", "Uber Trip", 25_000L, baseTime + 5_000L)
        val smsRrn =
            sampleTxn(
                id = "sms_rrn_first",
                sourceSmsId = "sms_rrn_1",
                merchant = "Card Settlement",
                amountPaise = 25_000L,
                occurredAt = baseTime - 30L * 24L * 60L * 60L * 1000L,
                last4 = "1234",
                rrn = "999888777666",
            )
        allTxns.add(manualFuzzy)
        allTxns.add(smsRrn)

        val candidates = PassbookDuplicateMatcher.findMergeCandidatesForTransaction(target, allTxns, zoneId = zone)

        assertEquals(20, candidates.size)
        assertEquals(smsRrn.id, candidates[0].transaction.id)
        assertEquals(PassbookDuplicateMatchReason.RRN_MATCH, candidates[0].matchReason)
        assertEquals(manualFuzzy.id, candidates[1].transaction.id)
        assertEquals(PassbookDuplicateMatchReason.FUZZY_MATCH, candidates[1].matchReason)
        for (idx in 2 until 20) {
            assertEquals("sms_window_%02d".format(idx - 1), candidates[idx].transaction.id)
            assertFalse(candidates[idx].isFuzzyMatch)
        }
    }

    @Test
    fun findMergeCandidates_tenThousandTransactionScan_isAccurateAndFast() {
        val zone = ZoneOffset.UTC
        val baseTime = LocalDateTime.of(2026, 11, 20, 12, 0).toInstant(zone).toEpochMilli()
        val dayMs = 24L * 60L * 60L * 1000L
        val target =
            sampleTxn("${MANUAL_CASH_ID_PREFIX}perf_target", "manual_perf", "BigBasket", 123_456L, baseTime, rrn = "777666555444")

        val history = ArrayList<FinancialTransaction>(10_004)
        history.add(target)
        for (i in 0 until 10_000) {
            val amount = if (i % 50 == 0) 123_456L else 10_000L + i * 17L
            val direction = if (i % 7 == 0) TransactionDirection.CREDIT else TransactionDirection.DEBIT
            val occurredAt = baseTime - (10L + (i % 365)) * dayMs
            history.add(sampleTxn("hist_$i", "sms_hist_$i", "Historical Merchant $i", amount, occurredAt, "4321", direction = direction))
        }
        val expectedRrn =
            sampleTxn("sms_perf_rrn", "sms_perf_1", "Online Groceries", 123_456L, baseTime - 20L * dayMs, "4321", "777666555444")
        val expectedFuzzy = sampleTxn("sms_perf_fuzzy", "sms_perf_2", "BigBasket Instant", 123_456L, baseTime + 30 * 60 * 1000L, "4321")
        val expectedWindow = sampleTxn("sms_perf_window", "sms_perf_3", "Unrelated Shop", 123_456L, baseTime - 3L * dayMs, "4321")
        history.addAll(listOf(expectedWindow, expectedRrn, expectedFuzzy))

        PassbookDuplicateMatcher.findMergeCandidatesForTransaction(target, history, zoneId = zone)
        var result: List<PassbookDetailMergeCandidate> = emptyList()
        val elapsedMillis =
            measureTimeMillis {
                result = PassbookDuplicateMatcher.findMergeCandidatesForTransaction(target, history, zoneId = zone)
            }

        assertEquals(listOf(expectedFuzzy.id, expectedRrn.id, expectedWindow.id), result.map { it.transaction.id })
        assertEquals(PassbookDuplicateMatchReason.FUZZY_MATCH, result[0].matchReason)
        assertEquals(PassbookDuplicateMatchReason.RRN_MATCH, result[1].matchReason)
        assertNull(result[2].matchReason)
        assertTrue("Expected 10k scan under 2000ms, took ${elapsedMillis}ms", elapsedMillis < 2_000L)
    }

    @Suppress("LongMethod")
    @Test
    fun viewModel_consecutiveDuplicateMerges_maintainLifoUndoStackAndRestoreInReverseOrder() =
        runBlocking {
            val metadataStore = InMemoryPassbookLocalMetadataStore()
            val viewModel =
                viewModelTeardown.track(
                    PassbookViewModel(
                        financeAuthSessionManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) },
                        localMetadataStore = metadataStore,
                        defaultDispatcher = Dispatchers.Main.immediate,
                        ioDispatcher = Dispatchers.Main.immediate,
                    ),
                )
            val baseTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 2 * 24 * 60 * 60 * 1000L
            val smsSwiggy =
                PassbookSmsRecord(
                    smsId = "sms_lifo_swiggy",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.450.00 on HDFC Bank Card XX4321 at Swiggy on 28-Nov-26. Avl bal Rs.12,000.00.",
                    timestampEpochMillis = baseTime,
                )
            val smsZomatoA =
                PassbookSmsRecord(
                    smsId = "sms_lifo_zomato_a",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.800.00 on HDFC Bank Card XX1234 at Zomato on 27-Nov-26.",
                    timestampEpochMillis = baseTime - 24 * 60 * 60 * 1000L,
                )
            val smsZomatoB =
                PassbookSmsRecord(
                    smsId = "sms_lifo_zomato_b",
                    senderAddress = "HDFCBK",
                    body = "Rs.800.00 debited from HDFC Card XX1234 at Zomato India on 27-Nov-26. Avl bal Rs.9,200.00.",
                    timestampEpochMillis = baseTime - 24 * 60 * 60 * 1000L + 5 * 60 * 1000L,
                )
            viewModel.ingestMessages(
                messages = listOf(smsSwiggy, smsZomatoA, smsZomatoB),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
            ShadowLooper.idleMainLooper()

            val manualSwiggy =
                ManualCashExpense(
                    id = "${MANUAL_CASH_ID_PREFIX}lifo_swiggy",
                    merchantName = "Swiggy",
                    amountPaise = 45_000L,
                    occurredAtEpochMillis = baseTime + 15 * 60 * 1000L,
                    note = "Swiggy manual note",
                )
            viewModel.upsertManualCashExpense(manualSwiggy)
            ShadowLooper.idleMainLooper()

            val initialSpend = viewModel.uiState.value.summary.netSpendPaise
            val pairs = viewModel.uiState.value.duplicateCandidatePairs
            assertEquals(2, pairs.size)
            val pair1 = pairs[0]
            val pair2 = pairs[1]

            // Merge pair 1
            val result1 = viewModel.mergeDuplicateTransactions(pair1.keptTransaction.id, pair1.droppedTransaction.id)
            ShadowLooper.idleMainLooper()
            assertTrue(result1.isSuccess)
            val feedback1 = viewModel.uiState.value.pendingBulkActionFeedback
            assertNotNull(feedback1)
            assertEquals(1, viewModel.uiState.value.pendingMergeUndoStack.size)

            // Merge pair 2 -> pushes onto LIFO stack instead of overwriting pair 1's undo snapshot
            val result2 = viewModel.mergeDuplicateTransactions(pair2.keptTransaction.id, pair2.droppedTransaction.id)
            ShadowLooper.idleMainLooper()
            assertTrue(result2.isSuccess)
            val feedback2 = viewModel.uiState.value.pendingBulkActionFeedback
            assertNotNull(feedback2)
            assertEquals(2, viewModel.uiState.value.pendingMergeUndoStack.size)
            assertEquals(
                feedback2?.id,
                viewModel.uiState.value.pendingMergeUndoStack
                    .last()
                    .id,
            )
            assertTrue(
                viewModel.uiState.value.duplicateCandidatePairs
                    .isEmpty(),
            )

            // First undo reverses pair 2 and surfaces pair 1's undo snapshot
            viewModel.undoBulkAction(feedback2!!.undoAction)
            ShadowLooper.idleMainLooper()
            assertEquals(1, viewModel.uiState.value.duplicateCandidatePairs.size)
            assertEquals(
                pair2.pairKey,
                viewModel.uiState.value.duplicateCandidatePairs
                    .single()
                    .pairKey,
            )
            assertEquals(1, viewModel.uiState.value.pendingMergeUndoStack.size)
            assertEquals(
                feedback1?.id,
                viewModel.uiState.value.pendingBulkActionFeedback
                    ?.id,
            )

            // Second undo reverses pair 1 and empties the stack
            viewModel.undoBulkAction(
                viewModel.uiState.value.pendingBulkActionFeedback!!
                    .undoAction,
            )
            ShadowLooper.idleMainLooper()
            assertEquals(2, viewModel.uiState.value.duplicateCandidatePairs.size)
            assertEquals(initialSpend, viewModel.uiState.value.summary.netSpendPaise)
            assertTrue(
                viewModel.uiState.value.pendingMergeUndoStack
                    .isEmpty(),
            )
            assertNull(viewModel.uiState.value.pendingBulkActionFeedback)
        }

    @Test
    fun viewModel_mergeDuplicateTransactions_returnsStructuredErrorsOnLockedAndInvalidPairs() =
        runBlocking {
            val authManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) }
            val viewModel =
                viewModelTeardown.track(
                    PassbookViewModel(
                        financeAuthSessionManager = authManager,
                        localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                        defaultDispatcher = Dispatchers.Main.immediate,
                        ioDispatcher = Dispatchers.Main.immediate,
                    ),
                )

            val invalidResult = viewModel.mergeDuplicateTransactions("missing_1", "missing_2")
            ShadowLooper.idleMainLooper()
            assertFalse(invalidResult.isSuccess)
            assertEquals(
                PassbookDuplicateMergeResult.Rejected(PassbookDuplicateMergeRejectionReason.INVALID_OR_UNMERGEABLE_PAIR),
                invalidResult,
            )
            val invalidError = viewModel.uiState.value.pendingDuplicateMergeError
            assertNotNull(invalidError)
            assertEquals(PassbookDuplicateMergeRejectionReason.INVALID_OR_UNMERGEABLE_PAIR, invalidError?.reason)

            viewModel.dismissDuplicateMergeError(invalidError!!.id)
            ShadowLooper.idleMainLooper()
            assertNull(viewModel.uiState.value.pendingDuplicateMergeError)

            authManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            authManager.lockSession()
            ShadowLooper.idleMainLooper()

            val lockedResult = viewModel.mergeDuplicateTransactions("any_1", "any_2")
            ShadowLooper.idleMainLooper()
            assertEquals(
                PassbookDuplicateMergeResult.Rejected(PassbookDuplicateMergeRejectionReason.FINANCE_LOCKED),
                lockedResult,
            )
            assertEquals(
                PassbookDuplicateMergeRejectionReason.FINANCE_LOCKED,
                viewModel.uiState.value.pendingDuplicateMergeError
                    ?.reason,
            )
        }

    @Suppress("LongMethod")
    @Test
    fun viewModel_unmergeDuplicateLink_restoresHiddenSmsDuplicateAfterUndoExpiresAndRespectsLock() =
        runBlocking {
            val authManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) }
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
                        financeAuthSessionManager = authManager,
                        localMetadataStore = metadataStore,
                        defaultDispatcher = Dispatchers.Main.immediate,
                        ioDispatcher = Dispatchers.Main.immediate,
                    ),
                )
            val baseTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 3 * 24 * 60 * 60 * 1000L
            val smsA =
                PassbookSmsRecord(
                    smsId = "sms_unmerge_a",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.800.00 on HDFC Bank Card XX1234 at Zomato on 27-Nov-26.",
                    timestampEpochMillis = baseTime,
                )
            val smsB =
                PassbookSmsRecord(
                    smsId = "sms_unmerge_b",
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

            val pair =
                viewModel.uiState.value.duplicateCandidatePairs
                    .single()
            assertTrue(viewModel.mergeDuplicateTransactions(pair.keptTransaction.id, pair.droppedTransaction.id).isSuccess)
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()

            // Dismiss Undo feedback to simulate expired undo window
            val feedbackId =
                viewModel.uiState.value.pendingBulkActionFeedback!!
                    .id
            viewModel.dismissBulkActionFeedback(feedbackId)
            ShadowLooper.idleMainLooper()
            assertNull(viewModel.uiState.value.pendingBulkActionFeedback)
            assertTrue(
                viewModel.uiState.value.pendingMergeUndoStack
                    .isEmpty(),
            )
            assertEquals(1, viewModel.uiState.value.summary.settledActivity.size)
            assertEquals(80_000L, viewModel.uiState.value.summary.netSpendPaise)
            assertEquals(1, viewModel.uiState.value.mergedDuplicateEntries.size)
            assertEquals(
                pair.droppedTransaction.id,
                viewModel.uiState.value.mergedDuplicateEntries
                    .single()
                    .link
                    .droppedTransactionId,
            )

            // Finance Lock blocks unmerge
            authManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            authManager.lockSession()
            ShadowLooper.idleMainLooper()
            assertFalse(viewModel.unmergeDuplicateLink(pair.droppedTransaction.id))
            assertEquals(1, metadataStore.mergedDuplicateLinks.value.size)

            // Unlock and unmerge permanently merged duplicate
            authManager.unlockWithBiometricSuccess()
            authManager.setFinanceLockEnabled(enabled = false)
            ShadowLooper.idleMainLooper()
            assertTrue(viewModel.unmergeDuplicateLink(pair.droppedTransaction.id))
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()

            val restoredState = viewModel.uiState.value
            assertEquals(2, restoredState.summary.settledActivity.size)
            assertEquals(160_000L, restoredState.summary.netSpendPaise)
            assertTrue(restoredState.mergedDuplicateEntries.isEmpty())
            assertTrue(metadataStore.mergedDuplicateLinks.value.isEmpty())
            assertEquals(1, restoredState.duplicateCandidatePairs.size)
        }

    @Suppress("LongMethod")
    @Test
    fun selectTransaction_andObserver_redirectMergedDuplicateToCanonical_andHandleUnavailableAndCycles() =
        runBlocking {
            val authManager =
                FinanceAuthSessionManager().apply {
                    setFinanceLockEnabled(enabled = false)
                }
            val metadataStore =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            metadataStore.awaitPendingWrites()
            val observer = PassbookLocalMetadataModule.providePassbookMergedDuplicateObserver(metadataStore)
            val viewModel =
                viewModelTeardown.track(
                    PassbookViewModel(
                        financeAuthSessionManager = authManager,
                        localMetadataStore = metadataStore,
                        defaultDispatcher = Dispatchers.Main.immediate,
                        ioDispatcher = Dispatchers.Main.immediate,
                    ),
                )

            val baseTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 3 * 24 * 60 * 60 * 1000L
            val smsA =
                PassbookSmsRecord(
                    smsId = "sms_redir_a",
                    senderAddress = "HDFCBK",
                    body = "Spent Rs.900.00 on HDFC Bank Card XX1234 at BESCOM on 27-Nov-26.",
                    timestampEpochMillis = baseTime,
                )
            val smsB =
                PassbookSmsRecord(
                    smsId = "sms_redir_b",
                    senderAddress = "HDFCBK",
                    body = "Rs.900.00 debited from HDFC Card XX1234 at BESCOM India on 27-Nov-26. Avl bal Rs.9,100.00.",
                    timestampEpochMillis = baseTime + 5 * 60 * 1000L,
                )
            viewModel.ingestMessages(
                messages = listOf(smsA, smsB),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
            ShadowLooper.idleMainLooper()

            val pair =
                viewModel.uiState.value.duplicateCandidatePairs
                    .single()
            assertTrue(observer.observeDroppedDuplicateTransactionIds().first().isEmpty())

            assertTrue(viewModel.mergeDuplicateTransactions(pair.keptTransaction.id, pair.droppedTransaction.id).isSuccess)
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()

            // Observer exposes dropped transaction ID live
            assertEquals(setOf(pair.droppedTransaction.id), observer.observeDroppedDuplicateTransactionIds().first())

            // Selecting dropped ID redirects to kept canonical ID
            viewModel.selectTransaction(pair.droppedTransaction.id)
            ShadowLooper.idleMainLooper()
            assertEquals(
                pair.keptTransaction.id,
                viewModel.uiState.value.selectedTransaction
                    ?.id,
            )
            assertNull(viewModel.uiState.value.unavailableSelectedTransactionId)

            // Selecting a dropped ID whose kept target is missing surfaces unavailableSelectedTransactionId
            metadataStore.recordMergedDuplicateLink(
                keptTransactionId = "txn_ghost_missing",
                droppedTransactionId = "txn_ghost_dropped",
            )
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()
            viewModel.selectTransaction("txn_ghost_dropped")
            ShadowLooper.idleMainLooper()
            assertNull(viewModel.uiState.value.selectedTransaction)
            assertEquals("txn_ghost_missing", viewModel.uiState.value.unavailableSelectedTransactionId)

            // Cyclic merge chain terminates safely without infinite loop
            metadataStore.recordMergedDuplicateLink(
                keptTransactionId = "txn_cycle_b",
                droppedTransactionId = "txn_cycle_a",
            )
            metadataStore.recordMergedDuplicateLink(
                keptTransactionId = "txn_cycle_a",
                droppedTransactionId = "txn_cycle_b",
            )
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()
            viewModel.selectTransaction("txn_cycle_a")
            ShadowLooper.idleMainLooper()
            assertNull(viewModel.uiState.value.selectedTransaction)
            assertNotNull(viewModel.uiState.value.unavailableSelectedTransactionId)

            // Unmerging removes dropped ID from observer live
            assertTrue(viewModel.unmergeDuplicateLink(pair.droppedTransaction.id))
            metadataStore.awaitPendingWrites()
            ShadowLooper.idleMainLooper()
            assertFalse(pair.droppedTransaction.id in observer.observeDroppedDuplicateTransactionIds().first())
        }

    @Test
    fun providePassbookMergedDuplicateObserver_exposesHiddenAccountIdsLive() =
        runBlocking {
            val metadataStore =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            metadataStore.awaitPendingWrites()
            val observer = PassbookLocalMetadataModule.providePassbookMergedDuplicateObserver(metadataStore)

            assertTrue(observer.observeHiddenAccountIds().first().isEmpty())

            metadataStore.setAccountHidden("acct_hdfc_1234", hidden = true)
            metadataStore.awaitPendingWrites()
            assertEquals(setOf("acct_hdfc_1234"), observer.observeHiddenAccountIds().first())

            metadataStore.setAccountHidden("acct_icici_5678", hidden = true)
            metadataStore.awaitPendingWrites()
            assertEquals(setOf("acct_hdfc_1234", "acct_icici_5678"), observer.observeHiddenAccountIds().first())

            metadataStore.setAccountHidden("acct_hdfc_1234", hidden = false)
            metadataStore.awaitPendingWrites()
            assertEquals(setOf("acct_icici_5678"), observer.observeHiddenAccountIds().first())

            metadataStore.restoreAllHiddenAccounts()
            metadataStore.awaitPendingWrites()
            assertTrue(observer.observeHiddenAccountIds().first().isEmpty())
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
