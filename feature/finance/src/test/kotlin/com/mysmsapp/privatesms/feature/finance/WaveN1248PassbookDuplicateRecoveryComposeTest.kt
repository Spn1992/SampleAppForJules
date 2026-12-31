package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN1248PassbookDuplicateRecoveryComposeTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Suppress("LongMethod")
    @Test
    fun multiPairReviewSheet_showsInSheetUndoBannerAndReversesConsecutiveMergesInLifoOrder() {
        val viewModel = createViewModelWithTwoDuplicatePairs()
        val pairs = viewModel.uiState.value.duplicateCandidatePairs
        assertEquals(2, pairs.size)
        val firstPair = pairs[0]
        val secondPair = pairs[1]

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER_REVIEW_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()

        // Merge first pair -> sheet stays open and renders Undo banner inside the modal window
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(firstPair.pairKey))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BANNER)
            .assertIsDisplayed()
        val undoTextNode =
            composeRule
                .onNodeWithText("Transactions merged")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, undoTextNode.config.getOrNull(SemanticsProperties.LiveRegion))
        val bannerText =
            undoTextNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(" ") { it.text }
                .orEmpty()
        assertFalse("Undo banner must not leak monetary amounts: $bannerText", bannerText.contains("450") || bannerText.contains("800"))
        assertFalse("Undo banner must not leak card digits: $bannerText", bannerText.contains("4321") || bannerText.contains("1234"))
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .assertIsDisplayed()

        // Merge second pair -> LIFO stack preserves both snapshots
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(secondPair.pairKey))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.duplicateCandidatePairs
                .isEmpty(),
        )
        assertEquals(2, viewModel.uiState.value.pendingMergeUndoStack.size)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BANNER).assertIsDisplayed()

        // Tap Undo inside sheet once -> reverses second pair, surfaces Undo for first pair
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, viewModel.uiState.value.duplicateCandidatePairs.size)
        assertEquals(
            secondPair.pairKey,
            viewModel.uiState.value.duplicateCandidatePairs
                .single()
                .pairKey,
        )
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BANNER).assertIsDisplayed()

        // Tap Undo inside sheet second time -> reverses first pair
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, viewModel.uiState.value.duplicateCandidatePairs.size)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_UNDO_BANNER).assertDoesNotExist()
    }

    @Suppress("LongMethod")
    @Test
    fun persistentMergedDuplicates_unmergeFromKeptTransactionDetailAndReviewSheet() {
        val viewModel = createViewModelWithSmsDuplicates()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()
        val keptTxn = pair.keptTransaction
        val droppedTxn = pair.droppedTransaction

        // Merge and dismiss Undo to simulate expired Undo window
        assertTrue(viewModel.mergeDuplicateTransactions(keptTxn.id, droppedTxn.id).isSuccess)
        ShadowLooper.idleMainLooper()
        viewModel.dismissBulkActionFeedback(
            viewModel.uiState.value.pendingBulkActionFeedback!!
                .id,
        )
        ShadowLooper.idleMainLooper()

        mountPassbookScreen(viewModel)

        // Merged duplicates entry chip is visible when no unmerged candidates remain
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_ENTRY_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .assertIsDisplayed()

        // 1) Unmerge from kept TransactionDetailSheet
        composeRule.onNodeWithTag("txn_row_${keptTxn.sourceSmsId}").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.DETAIL_MERGED_DUPLICATES_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.detailUnmergeButtonTag(droppedTxn.id))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, viewModel.uiState.value.summary.settledActivity.size)
        assertEquals(160_000L, viewModel.uiState.value.summary.netSpendPaise)
        assertTrue(
            viewModel.uiState.value.mergedDuplicateEntries
                .isEmpty(),
        )
        composeRule.onNodeWithText("Merged transaction restored").assertIsDisplayed()

        // Dismiss detail sheet and re-merge, then unmerge from PassbookDuplicateReviewSheet
        viewModel.selectTransaction(null)
        assertTrue(viewModel.mergeDuplicateTransactions(keptTxn.id, droppedTxn.id).isSuccess)
        ShadowLooper.idleMainLooper()
        viewModel.dismissBulkActionFeedback(
            viewModel.uiState.value.pendingBulkActionFeedback!!
                .id,
        )
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_ENTRY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_SECTION)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.reviewUnmergeButtonTag(droppedTxn.id))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, viewModel.uiState.value.summary.settledActivity.size)
        assertEquals(160_000L, viewModel.uiState.value.summary.netSpendPaise)
        assertTrue(
            viewModel.uiState.value.mergedDuplicateEntries
                .isEmpty(),
        )
    }

    @Test
    fun mergedDuplicatesRecovery_respectsHideBalancesPrivacySemantics() {
        val viewModel = createViewModelWithSmsDuplicates()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()
        assertTrue(viewModel.mergeDuplicateTransactions(pair.keptTransaction.id, pair.droppedTransaction.id).isSuccess)
        ShadowLooper.idleMainLooper()
        val entry =
            viewModel.uiState.value.mergedDuplicateEntries
                .single()

        composeRule.setContent {
            MySmsTheme {
                PassbookDuplicateReviewSheet(
                    pairs = emptyList(),
                    annotations = emptyMap(),
                    hideBalances = true,
                    mergedDuplicateEntries = listOf(entry),
                    onMergePair = { _, _ -> },
                    onDismissPair = { _, _ -> },
                    onUnmergeDuplicateLink = {},
                    onDismissSheet = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MERGED_DUPLICATES_SECTION).assertIsDisplayed()
        composeRule.onNodeWithText("800", substring = true).assertDoesNotExist()
        val unmergeDesc =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.reviewUnmergeButtonTag(entry.link.droppedTransactionId))
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected label-first Unmerge description, got: $unmergeDesc", unmergeDesc.startsWith("Unmerge, "))
        assertFalse("Unmerge semantics must not leak amount when hideBalances=true: $unmergeDesc", unmergeDesc.contains("800"))
    }

    @Test
    fun mergeSheets_preserveDetailCandidateAndComparisonPreviewAcrossStateRestoration() {
        val (viewModel, manualExpense, smsTxnId) = createViewModelWithManualAndSmsDuplicate()
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = viewModel::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = viewModel::selectTransaction,
                    onApplyOverride = viewModel::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onClearAllFilters = viewModel::clearActivityFilters,
                    selectedTab = uiState.selectedTab,
                    onSelectTab = viewModel::selectTab,
                    onMergeDuplicateTransactions = viewModel::mergeDuplicateTransactions,
                    onDismissDuplicatePair = viewModel::dismissDuplicatePair,
                    onUnmergeDuplicateLink = viewModel::unmergeDuplicateLink,
                    onDismissDuplicateMergeError = viewModel::dismissDuplicateMergeError,
                )
            }
        }
        composeRule.waitForIdle()

        // Open detail merge candidate sheet and simulate configuration change / rotation
        composeRule.onNodeWithTag("txn_row_manual_${manualExpense.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DETAIL_MERGE_BUTTON).performClick()
        composeRule.waitForIdle()
        val candidateTag = PassbookBulkSelectionTestTags.detailMergeCandidateTag(smsTxnId)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(candidateTag).fetchSemanticsNodes().isNotEmpty()
        }

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DETAIL_MERGE_SHEET).assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(candidateTag).fetchSemanticsNodes().isNotEmpty()
        }

        // Route to comparison preview and simulate configuration change / rotation again
        composeRule.onNodeWithTag(candidateTag).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MANUAL_REMOVAL_WARNING)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun mergeRejectionError_showsInSheetErrorBannerWithoutLeakingAmounts() {
        val viewModel = createViewModelWithSmsDuplicates()

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER_REVIEW_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()

        // Trigger a real rejected merge while the review sheet is open
        val rejected = viewModel.mergeDuplicateTransactions("stale_kept_id", "stale_dropped_id")
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()
        assertEquals(
            PassbookDuplicateMergeResult.Rejected(PassbookDuplicateMergeRejectionReason.INVALID_OR_UNMERGEABLE_PAIR),
            rejected,
        )

        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_ERROR_BANNER)
            .assertIsDisplayed()
        val errorTextNode =
            composeRule
                .onNodeWithText("These transactions can no longer be merged.")
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, errorTextNode.config.getOrNull(SemanticsProperties.LiveRegion))
        val errorText =
            errorTextNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(" ") { it.text }
                .orEmpty()
        assertFalse("Error banner must not leak amounts: $errorText", errorText.contains("800"))
        assertFalse("Error banner must not leak card digits: $errorText", errorText.contains("1234"))
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_ERROR_DISMISS_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_ERROR_BANNER).assertDoesNotExist()
        assertEquals(null, viewModel.uiState.value.pendingDuplicateMergeError)
    }

    private fun createViewModelWithTwoDuplicatePairs(): PassbookViewModel {
        val baseTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 2 * 24 * 60 * 60 * 1000L
        val smsSwiggy =
            PassbookSmsRecord(
                smsId = "sms_w1248_swiggy",
                senderAddress = "HDFCBK",
                body = "Spent Rs.450.00 on HDFC Bank Card XX4321 at Swiggy on 28-Nov-26. Avl bal Rs.12,000.00.",
                timestampEpochMillis = baseTime,
            )
        val smsZomatoA =
            PassbookSmsRecord(
                smsId = "sms_w1248_zomato_a",
                senderAddress = "HDFCBK",
                body = "Spent Rs.800.00 on HDFC Bank Card XX1234 at Zomato on 27-Nov-26.",
                timestampEpochMillis = baseTime - 24 * 60 * 60 * 1000L,
            )
        val smsZomatoB =
            PassbookSmsRecord(
                smsId = "sms_w1248_zomato_b",
                senderAddress = "HDFCBK",
                body = "Rs.800.00 debited from HDFC Card XX1234 at Zomato India on 27-Nov-26. Avl bal Rs.9,200.00.",
                timestampEpochMillis = baseTime - 24 * 60 * 60 * 1000L + 5 * 60 * 1000L,
            )
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) },
                defaultDispatcher = Dispatchers.Main.immediate,
                ioDispatcher = Dispatchers.Main.immediate,
            )
        runBlocking {
            viewModel.ingestMessages(
                messages = listOf(smsSwiggy, smsZomatoA, smsZomatoB),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        }
        ShadowLooper.idleMainLooper()
        viewModel.upsertManualCashExpense(
            ManualCashExpense(
                id = "${MANUAL_CASH_ID_PREFIX}w1248_swiggy",
                merchantName = "Swiggy",
                amountPaise = 45_000L,
                occurredAtEpochMillis = baseTime + 15 * 60 * 1000L,
            ),
        )
        viewModel.selectTab(PassbookTab.ACTIVITY)
        ShadowLooper.idleMainLooper()
        return viewModel
    }

    private fun createViewModelWithSmsDuplicates(): PassbookViewModel {
        val baseTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 3 * 24 * 60 * 60 * 1000L
        val smsA =
            PassbookSmsRecord(
                smsId = "sms_w1248_rec_a",
                senderAddress = "HDFCBK",
                body = "Spent Rs.800.00 on HDFC Bank Card XX1234 at Zomato on 27-Nov-26.",
                timestampEpochMillis = baseTime,
            )
        val smsB =
            PassbookSmsRecord(
                smsId = "sms_w1248_rec_b",
                senderAddress = "HDFCBK",
                body = "Rs.800.00 debited from HDFC Card XX1234 at Zomato India on 27-Nov-26. Avl bal Rs.9,200.00.",
                timestampEpochMillis = baseTime + 5 * 60 * 1000L,
            )
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) },
                defaultDispatcher = Dispatchers.Main.immediate,
                ioDispatcher = Dispatchers.Main.immediate,
            )
        runBlocking {
            viewModel.ingestMessages(
                messages = listOf(smsA, smsB),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        }
        viewModel.selectTab(PassbookTab.ACTIVITY)
        ShadowLooper.idleMainLooper()
        return viewModel
    }

    private fun createViewModelWithManualAndSmsDuplicate(): Triple<PassbookViewModel, ManualCashExpense, String> {
        val smsTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 2 * 24 * 60 * 60 * 1000L
        val smsRecord =
            PassbookSmsRecord(
                smsId = "sms_w1248_rot_1",
                senderAddress = "HDFCBK",
                body = "Spent Rs.450.00 on HDFC Bank Card XX4321 at Swiggy on 28-Nov-26. Avl bal Rs.12,000.00.",
                timestampEpochMillis = smsTime,
            )
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = FinanceAuthSessionManager().apply { setFinanceLockEnabled(false) },
                defaultDispatcher = Dispatchers.Main.immediate,
                ioDispatcher = Dispatchers.Main.immediate,
            )
        runBlocking {
            viewModel.ingestMessages(
                messages = listOf(smsRecord),
                referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                monthLabelOverride = "Nov 2026",
            )
        }
        ShadowLooper.idleMainLooper()
        val smsTxn =
            viewModel.uiState.value.summary.settledActivity
                .single()
        val manualExpense =
            ManualCashExpense(
                id = "${MANUAL_CASH_ID_PREFIX}w1248_rot",
                merchantName = "Swiggy",
                amountPaise = smsTxn.amountPaise,
                occurredAtEpochMillis = smsTime + 15 * 60 * 1000L,
                note = "Manual backup",
            )
        viewModel.upsertManualCashExpense(manualExpense)
        viewModel.selectTab(PassbookTab.ACTIVITY)
        ShadowLooper.idleMainLooper()
        return Triple(viewModel, manualExpense, smsTxn.id)
    }

    private fun mountPassbookScreen(viewModel: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = viewModel::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = viewModel::selectTransaction,
                    onApplyOverride = viewModel::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onClearAllFilters = viewModel::clearActivityFilters,
                    selectedTab = uiState.selectedTab,
                    onSelectTab = viewModel::selectTab,
                    onUndoBulkAction = viewModel::undoBulkAction,
                    onDismissBulkActionFeedback = viewModel::dismissBulkActionFeedback,
                    onMergeDuplicateTransactions = viewModel::mergeDuplicateTransactions,
                    onDismissDuplicatePair = viewModel::dismissDuplicatePair,
                    onUnmergeDuplicateLink = viewModel::unmergeDuplicateLink,
                    onDismissDuplicateMergeError = viewModel::dismissDuplicateMergeError,
                )
            }
        }
        composeRule.waitForIdle()
    }
}
