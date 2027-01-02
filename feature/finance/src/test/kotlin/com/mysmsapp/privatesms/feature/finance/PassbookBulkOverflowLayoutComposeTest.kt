package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookBulkOverflowLayoutComposeTest {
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
    fun resolveBulkReconciliationMenuVisibility_handlesUnclearedClearedMixedAndReconciledOnly() {
        val annotations =
            mapOf(
                "cleared_1" to
                    TransactionAnnotation(
                        transactionId = "cleared_1",
                        reconciliationStatus = TransactionReconciliationStatus.CLEARED,
                    ),
                "reconciled_1" to
                    TransactionAnnotation(
                        transactionId = "reconciled_1",
                        reconciliationStatus = TransactionReconciliationStatus.RECONCILED,
                    ),
            )

        val allUncleared = resolveBulkReconciliationMenuVisibility(setOf("u1", "u2"), annotations)
        assertTrue(allUncleared.showMarkCleared)
        assertFalse(allUncleared.showMarkUncleared)

        val allCleared = resolveBulkReconciliationMenuVisibility(setOf("cleared_1"), annotations)
        assertFalse(allCleared.showMarkCleared)
        assertTrue(allCleared.showMarkUncleared)

        val mixed = resolveBulkReconciliationMenuVisibility(setOf("u1", "cleared_1"), annotations)
        assertTrue(mixed.showMarkCleared)
        assertTrue(mixed.showMarkUncleared)

        val reconciledOnly = resolveBulkReconciliationMenuVisibility(setOf("reconciled_1"), annotations)
        assertTrue(reconciledOnly.showMarkCleared)
        assertFalse(reconciledOnly.showMarkUncleared)
    }

    @Test
    fun phoneHeight390x844_bulkBarFitsThreeInlinePillsOnOneRowAndMovesSecondaryToMoreMenu() {
        val viewModel = createSeededViewModel()
        val firstTxn =
            viewModel.uiState.value.visibleActivityTransactions
                .first()
        mountPassbookScreen(viewModel)

        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.SELECTED_COUNT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val categoryBounds =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.RECATEGORIZE_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val tagBounds =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.ADD_TAG_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()
        val moreBounds =
            composeRule
                .onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .getUnclippedBoundsInRoot()

        assertEquals(categoryBounds.top.value, tagBounds.top.value, 2f)
        assertEquals(categoryBounds.top.value, moreBounds.top.value, 2f)

        // Secondary actions must not render inline before opening More
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.TOGGLE_EXCLUDE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MARK_UNCLEARED_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MERGE_BUTTON).assertDoesNotExist()

        // Open More -> all uncleared shows Mark cleared and omits Mark uncleared
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_MENU).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.TOGGLE_EXCLUDE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MARK_UNCLEARED_BUTTON).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MERGE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
    }

    @Test
    fun contextualReconciliationMenu_showsMarkUnclearedOnlyWhenAllClearedAndBothWhenMixed() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(localStore)
        val visible = viewModel.uiState.value.visibleActivityTransactions
        val clearedTxn = visible[0]
        val unclearedTxn = visible[1]
        localStore.batchSetReconciliationStatus(
            transactionIds = setOf(clearedTxn.id),
            status = TransactionReconciliationStatus.CLEARED,
        )
        mountPassbookScreen(viewModel)

        // Select only cleared row -> only Mark uncleared appears
        composeRule.onNodeWithTag("txn_row_${clearedTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MARK_UNCLEARED_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()

        // Dismiss menu, add uncleared row -> both Mark cleared and Mark uncleared appear
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SELECTION_BAR).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_${unclearedTxn.sourceSmsId}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MARK_UNCLEARED_BUTTON).assertIsDisplayed()

        // Selecting Mark cleared dismisses overflow menu immediately
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_MENU).assertDoesNotExist()
    }

    @Test
    fun fontScale200Percent_bulkBarAndOverflowMenuReflowWithoutClipping() {
        val viewModel = createSeededViewModel()
        val firstTxn =
            viewModel.uiState.value.visibleActivityTransactions
                .first()
        mountPassbookScreen(viewModel, fontScale = 2f)

        composeRule.onNodeWithTag("txn_row_${firstTxn.sourceSmsId}").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.RECATEGORIZE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.ADD_TAG_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MORE_ACTIONS_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.TOGGLE_EXCLUDE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MARK_CLEARED_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PassbookBulkSelectionTestTags.MERGE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    private fun createSeededViewModel(localStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore()): PassbookViewModel =
        PassbookViewModel(
            financeAuthSessionManager = FinanceAuthSessionManager(),
            localMetadataStore = localStore,
            defaultDispatcher = Dispatchers.Main.immediate,
            ioDispatcher = Dispatchers.Main.immediate,
        ).apply {
            runBlocking {
                ingestMessages(
                    messages = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus(),
                    referenceTimeMillis = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS,
                    monthLabelOverride = "Nov 2026",
                )
            }
            selectTab(PassbookTab.ACTIVITY)
        }

    private fun mountPassbookScreen(
        viewModel: PassbookViewModel,
        fontScale: Float = 1f,
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
                LocalPassbookReconciliationCallbacks provides
                    PassbookReconciliationCallbacks(
                        onBulkSetReconciliationStatus = viewModel::bulkSetReconciliationStatus,
                    ),
            ) {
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
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
