package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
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
class PassbookDuplicateMergeComposeTest {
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

    @Test
    fun duplicateBanner_reviewSheetMergeAndUndoRollback() {
        val (viewModel, manualExpense, _) = createViewModelWithManualAndSmsDuplicate()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER_REVIEW_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.duplicateCandidatePairs
                .isEmpty(),
        )
        assertTrue(
            viewModel.uiState.value.manualCashExpenses
                .none { it.id == manualExpense.id },
        )
        composeRule.onNodeWithText("Transactions merged").assertIsDisplayed()

        // Tap Undo on snackbar and verify full rollback
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.manualCashExpenses
                .any { it.id == manualExpense.id },
        )
        assertEquals(1, viewModel.uiState.value.duplicateCandidatePairs.size)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER).assertIsDisplayed()
    }

    @Test
    fun duplicateBanner_notADuplicateDismissesPair() {
        val (viewModel, _, _) = createViewModelWithManualAndSmsDuplicate()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER_REVIEW_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewDismissButtonTag(pair.pairKey))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.duplicateCandidatePairs
                .isEmpty(),
        )
        assertTrue(pair.pairKey in viewModel.uiState.value.dismissedDuplicatePairKeys)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_BANNER).assertDoesNotExist()
    }

    @Test
    fun bulkSelectionBar_mergeButtonEnabledForTwoCompatibleRowsAndMergesOnConfirm() {
        val (viewModel, manualExpense, smsSourceId) = createViewModelWithManualAndSmsDuplicate()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()

        mountPassbookScreen(viewModel)

        // Long press first row -> 1 selected -> Merge button must be disabled
        composeRule.onNodeWithTag("txn_row_$smsSourceId").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MERGE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).performClick()
        composeRule.waitForIdle()

        // Tap second compatible row -> 2 selected -> Merge button in More overflow becomes enabled
        composeRule.onNodeWithTag("txn_row_manual_${manualExpense.id}").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MERGE_BUTTON)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey))
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.manualCashExpenses
                .none { it.id == manualExpense.id },
        )
        assertTrue(
            viewModel.uiState.value.duplicateCandidatePairs
                .isEmpty(),
        )
    }

    @Test
    fun detailManualCashCard_mergeButtonOpensCandidateSheetAndRoutesToComparisonPreview() {
        val (viewModel, manualExpense, _) = createViewModelWithManualAndSmsDuplicate()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()
        val smsTxn =
            viewModel.uiState.value.summary.settledActivity
                .first { !it.id.startsWith(MANUAL_CASH_ID_PREFIX) }

        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag("txn_row_manual_${manualExpense.id}").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.DETAIL_MERGE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DETAIL_MERGE_SHEET).assertIsDisplayed()
        val candidateTag = PassbookBulkSelectionTestTags.detailMergeCandidateTag(smsTxn.id)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(candidateTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule
            .onNodeWithTag(candidateTag)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Must route to side-by-side comparison preview instead of merging on one tap
        assertTrue(
            "Candidate tap must not merge before preview confirmation",
            viewModel.uiState.value.manualCashExpenses
                .any { it.id == manualExpense.id },
        )
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DUPLICATE_REVIEW_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MANUAL_REMOVAL_WARNING)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.manualCashExpenses
                .none { it.id == manualExpense.id },
        )
        assertTrue(
            viewModel.uiState.value.duplicateCandidatePairs
                .isEmpty(),
        )
    }

    @Test
    fun detailMergeCandidateSheet_nullInitialStateDoesNotFlashEmptyMessageAndAsyncScanPopulatesCandidates() {
        val (viewModel, manualExpense, _) = createViewModelWithManualAndSmsDuplicate()
        val allTransactions = viewModel.uiState.value.summary.allTransactions
        val manualTxn = allTransactions.first { it.id == manualExpense.id }
        val smsTxn = allTransactions.first { !it.id.startsWith(MANUAL_CASH_ID_PREFIX) }
        val emptyStateText =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.passbook_detail_merge_no_candidates)
        val candidatesState = mutableStateOf<List<PassbookDetailMergeCandidate>?>(null)

        composeRule.setContent {
            MySmsTheme {
                PassbookDetailMergeCandidateSheet(
                    candidates = candidatesState.value,
                    hideBalances = false,
                    onSelectCandidate = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // While scanning (candidates == null), empty-state copy must not flash
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DETAIL_MERGE_SHEET).assertIsDisplayed()
        composeRule.onNodeWithText(emptyStateText).assertDoesNotExist()

        // Once candidates arrive, candidate row renders and empty-state stays absent
        candidatesState.value =
            PassbookDuplicateMatcher.findMergeCandidatesForTransaction(
                target = manualTxn,
                allTransactions = allTransactions,
            )
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.detailMergeCandidateTag(smsTxn.id))
            .assertIsDisplayed()
        composeRule.onNodeWithText(emptyStateText).assertDoesNotExist()

        // When scan completes with zero matches, empty-state copy renders
        candidatesState.value = emptyList()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(emptyStateText).assertIsDisplayed()
    }

    @Test
    fun duplicateModalsHost_runsDetailMergeCandidateScanOffMainThreadAndDisplaysCandidates() {
        val (viewModel, manualExpense, _) = createViewModelWithManualAndSmsDuplicate()
        val allTransactions = viewModel.uiState.value.summary.allTransactions
        val manualTxn = allTransactions.first { it.id == manualExpense.id }
        val smsTxn = allTransactions.first { !it.id.startsWith(MANUAL_CASH_ID_PREFIX) }
        val emptyStateText =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.passbook_detail_merge_no_candidates)
        val candidateTag = PassbookBulkSelectionTestTags.detailMergeCandidateTag(smsTxn.id)

        composeRule.setContent {
            MySmsTheme {
                PassbookDuplicateModalsHost(
                    isFinanceLocked = false,
                    showDuplicateReviewSheet = false,
                    onDismissDuplicateReviewSheet = {},
                    duplicateCandidatePairs = emptyList(),
                    bulkMergePreviewPair = null,
                    onDismissBulkMergePreview = {},
                    detailMergeTargetTransaction = manualTxn,
                    onDismissDetailMergeTarget = {},
                    allTransactions = allTransactions,
                    annotations = emptyMap(),
                    hideBalances = false,
                    onMergeDuplicateTransactions = { _, _ -> },
                    onDismissDuplicatePair = { _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.DETAIL_MERGE_SHEET).assertIsDisplayed()
        composeRule.onNodeWithText(emptyStateText).assertDoesNotExist()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(candidateTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(candidateTag).assertIsDisplayed()
        composeRule.onNodeWithText(emptyStateText).assertDoesNotExist()
    }

    @Test
    fun hiddenBalances_exposesSpokenHiddenLabelsAndContextualButtonSemanticsWithoutAmountLeak() {
        val (viewModel, _, _) = createViewModelWithManualAndSmsDuplicate()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()
        val expectedDate = PassbookDateFormatters.formatDayMonth(pair.keptTransaction.occurredAtEpochMillis)

        composeRule.setContent {
            MySmsTheme {
                PassbookDuplicateReviewSheet(
                    pairs = listOf(pair),
                    annotations = emptyMap(),
                    hideBalances = true,
                    onMergePair = { _, _ -> },
                    onDismissPair = { _, _ -> },
                    onDismissSheet = {},
                )
            }
        }
        composeRule.waitForIdle()

        val hiddenAmountNodes =
            composeRule
                .onAllNodesWithContentDescription("Amount hidden", substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals(2, hiddenAmountNodes.size)
        composeRule.onNodeWithText("450", substring = true).assertDoesNotExist()

        val mergeDesc =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey))
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected label-first Merge description, got: $mergeDesc", mergeDesc.startsWith("Merge, "))
        assertTrue(mergeDesc.contains("Swiggy"))
        assertTrue(mergeDesc.contains(expectedDate))
        assertTrue(mergeDesc.contains("Bank SMS"))
        assertTrue(mergeDesc.contains("Manual entry"))
        assertFalse("Must not leak currency amount when hideBalances=true: $mergeDesc", mergeDesc.contains("450"))

        val dismissDesc =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewDismissButtonTag(pair.pairKey))
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue(
            "Expected label-first Not a duplicate description, got: $dismissDesc",
            dismissDesc.startsWith("Not a duplicate, "),
        )
        assertTrue(dismissDesc.contains("Swiggy"))
        assertFalse("Must not leak currency amount when hideBalances=true: $dismissDesc", dismissDesc.contains("450"))
    }

    @Test
    fun detailMergeCandidateSheet_hiddenBalancesUsesSpokenLabelAndContextualMergeSemantics() {
        val (viewModel, _, _) = createViewModelWithManualAndSmsDuplicate()
        val smsTxn =
            viewModel.uiState.value.summary.settledActivity
                .first { !it.id.startsWith(MANUAL_CASH_ID_PREFIX) }
        val expectedDate = PassbookDateFormatters.formatDayMonth(smsTxn.occurredAtEpochMillis)

        composeRule.setContent {
            MySmsTheme {
                PassbookDetailMergeCandidateSheet(
                    candidates =
                        listOf(
                            PassbookDetailMergeCandidate(
                                transaction = smsTxn,
                                isFuzzyMatch = true,
                                matchReason = PassbookDuplicateMatchReason.FUZZY_MATCH,
                            ),
                        ),
                    hideBalances = true,
                    onSelectCandidate = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithContentDescription("Amount hidden, $expectedDate", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("450", substring = true).assertDoesNotExist()

        val mergeDesc =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.detailMergeCandidateTag(smsTxn.id))
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected label-first Merge description, got: $mergeDesc", mergeDesc.startsWith("Merge, "))
        assertTrue(mergeDesc.contains("Swiggy"))
        assertTrue(mergeDesc.contains(expectedDate))
        assertTrue(mergeDesc.contains("Bank SMS"))
        assertFalse("Must not leak currency amount when hideBalances=true: $mergeDesc", mergeDesc.contains("450"))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun duplicateComponents_reflowAndStackWithoutTruncationAt200PercentFontScaleAnd320dp() {
        val (viewModel, _, _) = createViewModelWithManualAndSmsDuplicate()
        val basePair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()
        val longMerchant = "Swiggy Gourmet Express Delivery Bangalore South"
        val pair =
            basePair.copy(
                keptTransaction = basePair.keptTransaction.copy(merchantDisplayName = longMerchant),
                droppedTransaction = basePair.droppedTransaction.copy(merchantDisplayName = longMerchant),
            )
        var showReviewSheet by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    PassbookDuplicateReviewBanner(2, { showReviewSheet = true }, {})
                }
                if (showReviewSheet) {
                    PassbookDuplicateReviewSheet(
                        pairs = listOf(pair),
                        annotations = emptyMap(),
                        hideBalances = false,
                        onMergePair = { _, _ -> },
                        onDismissPair = { _, _ -> },
                        onDismissSheet = { showReviewSheet = false },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val bannerTitleBounds =
            composeRule.onNodeWithText("2 possible duplicates found", substring = true).getUnclippedBoundsInRoot()
        val bannerReviewTag = PassbookBulkSelectionTestTags.DUPLICATE_BANNER_REVIEW_BUTTON
        val bannerReviewBounds =
            composeRule.onNodeWithTag(bannerReviewTag).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        assertTrue("Banner Review CTA must reflow below title", bannerReviewBounds.top >= bannerTitleBounds.bottom)

        composeRule.onNodeWithTag(bannerReviewTag).performClick()
        composeRule.waitForIdle()

        val keepBounds = composeRule.onNodeWithText("Keep").getUnclippedBoundsInRoot()
        val removeBounds = composeRule.onNodeWithText("Merge & remove").getUnclippedBoundsInRoot()
        assertTrue("Side cards must stack vertically", removeBounds.top >= keepBounds.bottom)

        val mergeTag = PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey)
        val dismissTag = PassbookBulkSelectionTestTags.duplicateReviewDismissButtonTag(pair.pairKey)
        composeRule.onNodeWithTag(dismissTag).performScrollTo().assertHeightIsAtLeast(48.dp)
        val mergeBounds = composeRule.onNodeWithTag(mergeTag).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        val dismissBounds = composeRule.onNodeWithTag(dismissTag).getUnclippedBoundsInRoot()
        assertTrue("Pair action buttons must stack vertically", dismissBounds.top >= mergeBounds.bottom)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun detailMergeCandidateSheet_andBulkPreview_reflowCleanlyAndOmitDismissSlot() {
        val (viewModel, _, _) = createViewModelWithManualAndSmsDuplicate()
        val pair =
            viewModel.uiState.value.duplicateCandidatePairs
                .single()
        val longMerchant = "Swiggy Gourmet Express Delivery Bangalore South"
        val candidateTxn = pair.keptTransaction.copy(merchantDisplayName = longMerchant)
        val candidate = PassbookDetailMergeCandidate(candidateTxn, isFuzzyMatch = false, matchReason = null)
        var showDetailSheet by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                if (!showDetailSheet) {
                    PassbookDuplicateReviewSheet(
                        pairs = listOf(pair),
                        annotations = emptyMap(),
                        hideBalances = false,
                        showDismissPairAction = false,
                        onMergePair = { _, _ -> },
                        onDismissPair = { _, _ -> },
                        onDismissSheet = {},
                    )
                } else {
                    PassbookDetailMergeCandidateSheet(
                        candidates = listOf(candidate),
                        hideBalances = false,
                        onSelectCandidate = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewDismissButtonTag(pair.pairKey)).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.duplicateReviewMergeButtonTag(pair.pairKey))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeRule.runOnUiThread { showDetailSheet = true }
        composeRule.waitForIdle()

        val merchantBounds = composeRule.onNodeWithText(longMerchant).getUnclippedBoundsInRoot()
        val candidateMergeBounds =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.detailMergeCandidateTag(candidateTxn.id))
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        assertTrue("Candidate Merge button must stack below merchant text", candidateMergeBounds.top >= merchantBounds.bottom)
    }

    private fun createViewModelWithManualAndSmsDuplicate(): Triple<PassbookViewModel, ManualCashExpense, String> {
        val smsTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS - 2 * 24 * 60 * 60 * 1000L
        val smsRecord =
            PassbookSmsRecord(
                smsId = "sms_dup_ui_1",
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
                id = "${MANUAL_CASH_ID_PREFIX}ui_swiggy",
                merchantName = "Swiggy",
                amountPaise = smsTxn.amountPaise,
                occurredAtEpochMillis = smsTime + 15 * 60 * 1000L,
                note = "Manual backup",
            )
        viewModel.upsertManualCashExpense(manualExpense)
        viewModel.selectTab(PassbookTab.ACTIVITY)
        ShadowLooper.idleMainLooper()
        return Triple(viewModel, manualExpense, smsTxn.sourceSmsId)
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
                    onToggleActivitySelectionMode = viewModel::toggleActivitySelectionMode,
                    onToggleTransactionSelection = viewModel::toggleTransactionSelection,
                    onSelectAllVisibleActivity = viewModel::selectAllVisibleActivityTransactions,
                    onClearTransactionSelection = viewModel::clearTransactionSelection,
                    onBulkSetCategoryKeyOverride = viewModel::bulkSetCategoryKeyOverride,
                    onBulkAddTags = viewModel::bulkAddTags,
                    onBulkSetExcludedFromSpend = viewModel::bulkSetExcludedFromSpend,
                    onUndoBulkAction = viewModel::undoBulkAction,
                    onDismissBulkActionFeedback = viewModel::dismissBulkActionFeedback,
                    onMergeDuplicateTransactions = { firstId, secondId ->
                        viewModel.mergeDuplicateTransactions(firstId, secondId)
                    },
                    onDismissDuplicatePair = { firstId, secondId ->
                        viewModel.dismissDuplicatePair(firstId, secondId)
                    },
                    onUnmergeDuplicateLink = { droppedId ->
                        viewModel.unmergeDuplicateLink(droppedId)
                    },
                    onDismissDuplicateMergeError = viewModel::dismissDuplicateMergeError,
                )
            }
        }
        composeRule.waitForIdle()
    }
}
