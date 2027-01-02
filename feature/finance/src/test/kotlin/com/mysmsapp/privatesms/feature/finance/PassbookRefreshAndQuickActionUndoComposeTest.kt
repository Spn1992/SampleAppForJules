package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookRefreshAndQuickActionUndoComposeTest {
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
    fun populatedScreen_isLoadingShowsTaggedPoliteRefreshIndicatorWhileKeepingCachedContentVisible() {
        val viewModel = createSeededViewModel()
        var isLoadingOverride by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = uiState.copy(isLoading = isLoadingOverride),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    selectedTab = uiState.selectedTab,
                    onSelectTab = viewModel::selectTab,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRefreshTestTags.REFRESH_INDICATOR)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("passbook_loading_state").assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_lazy_list").assertIsDisplayed()

        composeRule.runOnIdle { isLoadingOverride = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookRefreshTestTags.REFRESH_INDICATOR).assertDoesNotExist()
    }

    @Test
    fun viewModel_restoreActivityFiltersRestoresFullSnapshotAndBlocksWhenFinanceLocked() {
        val authManager = FinanceAuthSessionManager()
        val viewModel = createSeededViewModel(authManager = authManager)
        val accountId =
            viewModel.uiState.value.summary.accounts
                .first()
                .accountId
        val selectedDate = LocalDate.of(2026, 11, 15)
        val customScope =
            PassbookPeriodScope.CustomRange(
                startDate = LocalDate.of(2026, 11, 1),
                endDate = LocalDate.of(2026, 11, 20),
            )

        viewModel.setSearchQuery("coffee")
        viewModel.setDirectionFilter(PassbookDirectionFilter.DEBIT)
        viewModel.setActivitySortOrder(PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW)
        viewModel.toggleAccountFilter(accountId)
        viewModel.toggleCategoryFilter(PassbookExpenseCategory.TRAVEL)
        viewModel.toggleTrendMonthFilter(YearMonth.of(2026, 11))
        viewModel.setAmountRangeFilter(100_00L, 500_00L)
        viewModel.setPeriodScope(customScope)
        viewModel.toggleCalendarDateSelection(selectedDate)

        val snapshot = capturePassbookActivityFilterSnapshot(viewModel.uiState.value)
        assertTrue(snapshot.hasAnyActiveFilterOrSort())

        viewModel.clearActivityFilters()
        assertEquals("", viewModel.uiState.value.searchQuery)
        assertNull(viewModel.uiState.value.selectedAccountId)
        assertNull(viewModel.uiState.value.selectedCalendarDate)

        viewModel.restoreActivityFilters(snapshot)
        val restored = viewModel.uiState.value
        assertEquals("coffee", restored.searchQuery)
        assertEquals(PassbookDirectionFilter.DEBIT, restored.directionFilter)
        assertEquals(PassbookActivitySortOrder.AMOUNT_HIGH_TO_LOW, restored.activitySortOrder)
        assertEquals(accountId, restored.selectedAccountId)
        assertEquals(PassbookExpenseCategory.TRAVEL, restored.selectedCategory)
        assertEquals(YearMonth.of(2026, 11), restored.selectedTrendYearMonth)
        assertEquals(100_00L, restored.minAmountPaise)
        assertEquals(500_00L, restored.maxAmountPaise)
        assertEquals(selectedDate, restored.selectedCalendarDate)
        assertEquals(customScope, restored.periodScope)

        // Fail-closed when Finance Lock is enabled and locked
        viewModel.clearActivityFilters()
        authManager.setFinanceLockEnabled(true)
        authManager.lockSession()
        viewModel.restoreActivityFilters(snapshot)
        assertEquals("", viewModel.uiState.value.searchQuery)
        assertNull(viewModel.uiState.value.selectedAccountId)
    }

    @Test
    fun clearAllFilters_showsUndoSnackbarAndRestoresSnapshotIncludingCalendarDate() {
        val viewModel = createSeededViewModel()
        viewModel.selectTab(PassbookTab.ACTIVITY)
        viewModel.setSearchQuery("Swiggy")
        viewModel.setDirectionFilter(PassbookDirectionFilter.DEBIT)
        val selectedDate = LocalDate.of(2026, 11, 20)
        viewModel.toggleCalendarDateSelection(selectedDate)

        mountPassbookScreen(viewModel)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON))
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals("", viewModel.uiState.value.searchQuery)
        assertNull(viewModel.uiState.value.selectedCalendarDate)
        composeRule.onNodeWithTag(PassbookBulkSelectionTestTags.SNACKBAR_HOST).assertIsDisplayed()
        composeRule.onNodeWithText("All filters cleared").assertIsDisplayed()

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals("Swiggy", viewModel.uiState.value.searchQuery)
        assertEquals(PassbookDirectionFilter.DEBIT, viewModel.uiState.value.directionFilter)
        assertEquals(selectedDate, viewModel.uiState.value.selectedCalendarDate)
    }

    @Test
    fun archiveSavingsGoal_showsUndoSnackbarAndRestoresGoalOnUndo() {
        val savingsStore = InMemoryPassbookSavingsGoalStore()
        val goal = checkNotNull(savingsStore.createGoal(name = "Emergency Fund", targetAmountPaise = 50_000_00L))
        val viewModel = createSeededViewModel(savingsGoalStore = savingsStore)
        viewModel.selectTab(PassbookTab.TRACKERS)

        mountPassbookScreen(viewModel)

        val archiveTag = PassbookSavingsGoalsTestTags.archiveButton(goal.goalId)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(archiveTag))
        composeRule.onNodeWithTag(archiveTag).performClick()
        composeRule.waitForIdle()

        assertTrue(
            savingsStore.goals.value
                .first { it.goalId == goal.goalId }
                .isArchived,
        )
        composeRule.onNodeWithText("Savings goal archived").assertIsDisplayed()

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertFalse(
            savingsStore.goals.value
                .first { it.goalId == goal.goalId }
                .isArchived,
        )
    }

    @Test
    fun hideAccount_showsPrivacySafeUndoSnackbarAndRestoresVisibilityOnUndo() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(localStore = localStore)
        viewModel.toggleHideBalances()
        val account =
            viewModel.uiState.value.summary.accounts
                .first()

        mountPassbookScreen(viewModel)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON))
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountToggle(account.accountId))
            .performClick()
        composeRule.waitForIdle()

        assertTrue(account.accountId in localStore.hiddenAccountIds.value)
        val snackbarTextNode = composeRule.onNodeWithText("Account hidden").assertIsDisplayed()
        assertFalse("Account hidden".contains("₹"))
        assertFalse("Account hidden".contains(account.last4.ifBlank { "1234" }))
        snackbarTextNode.assertIsDisplayed()

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertFalse(account.accountId in localStore.hiddenAccountIds.value)
    }

    @Test
    fun financeLockActivation_dismissesPendingQuickActionUndoSnackbarAndBlocksRollback() {
        val savingsStore = InMemoryPassbookSavingsGoalStore()
        val goal = checkNotNull(savingsStore.createGoal(name = "Vacation", targetAmountPaise = 20_000_00L))
        val viewModel = createSeededViewModel(savingsGoalStore = savingsStore)
        viewModel.selectTab(PassbookTab.TRACKERS)
        var lockedOverride by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = uiState.copy(isFinanceLockEnabled = lockedOverride, isFinanceLocked = lockedOverride),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    selectedTab = uiState.selectedTab,
                    onSelectTab = viewModel::selectTab,
                    onSetSavingsGoalArchived = viewModel::setSavingsGoalArchived,
                )
            }
        }
        composeRule.waitForIdle()

        val archiveTag = PassbookSavingsGoalsTestTags.archiveButton(goal.goalId)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(archiveTag))
        composeRule.onNodeWithTag(archiveTag).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Savings goal archived").assertIsDisplayed()

        // Activating Finance Lock must dismiss the pending Undo snackbar
        composeRule.runOnIdle { lockedOverride = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Savings goal archived").assertDoesNotExist()
        assertTrue(
            savingsStore.goals.value
                .first { it.goalId == goal.goalId }
                .isArchived,
        )
    }

    private fun createSeededViewModel(
        authManager: FinanceAuthSessionManager = FinanceAuthSessionManager(),
        localStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
        savingsGoalStore: PassbookSavingsGoalStore = InMemoryPassbookSavingsGoalStore(),
    ): PassbookViewModel =
        PassbookViewModel(
            financeAuthSessionManager = authManager,
            localMetadataStore = localStore,
            savingsGoalStore = savingsGoalStore,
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
        }

    private fun mountPassbookScreen(viewModel: PassbookViewModel) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalPassbookQuickActionCallbacks provides
                    PassbookQuickActionCallbacks(
                        onRestoreActivityFilters = viewModel::restoreActivityFilters,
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
                        onSelectDirectionFilter = viewModel::setDirectionFilter,
                        onClearAllFilters = viewModel::clearActivityFilters,
                        onToggleCalendarDate = viewModel::toggleCalendarDateSelection,
                        onClearCalendarDate = viewModel::clearCalendarDateSelection,
                        onSetAccountHidden = viewModel::setAccountHidden,
                        onSetSavingsGoalArchived = viewModel::setSavingsGoalArchived,
                        selectedTab = uiState.selectedTab,
                        onSelectTab = viewModel::selectTab,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}
