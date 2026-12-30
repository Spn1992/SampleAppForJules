package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
            .onNodeWithTag(PassbookBulkSelectionTestTags.MERGE_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()

        // Tap second compatible row -> 2 selected -> Merge button becomes enabled
        composeRule.onNodeWithTag("txn_row_manual_${manualExpense.id}").performClick()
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
    fun detailManualCashCard_mergeButtonOpensCandidateSheetAndMergesOneTap() {
        val (viewModel, manualExpense, _) = createViewModelWithManualAndSmsDuplicate()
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
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.detailMergeCandidateTag(smsTxn.id))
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
                    onMergeDuplicateTransactions = viewModel::mergeDuplicateTransactions,
                    onDismissDuplicatePair = viewModel::dismissDuplicatePair,
                )
            }
        }
        composeRule.waitForIdle()
    }
}
