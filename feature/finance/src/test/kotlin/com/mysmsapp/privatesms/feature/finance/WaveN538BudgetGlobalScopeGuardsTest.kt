package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN538BudgetGlobalScopeGuardsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    private fun createSeededViewModel(messages: List<PassbookSmsRecord> = multiAccountCorpusN538()): PassbookViewModel {
        val budgetStore =
            RoomPassbookBudgetStore(
                dao = database.passbookMonthlyBudgetDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        PassbookBudgetStoreRegistry.register(context, budgetStore)
        val vm = PassbookViewModel(repository = repository, engine = engine, budgetStore = budgetStore).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = utcEpochN538(2026, 11, 20),
            )
        }
        return vm
    }

    private fun renderPassbook(vm: PassbookViewModel) {
        composeRule.setContent {
            MySmsTheme {
                val uiState by vm.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleAccountFilter = vm::toggleAccountFilter,
                    onPreviousMonthClick = vm::previousMonth,
                    onNextMonthClick = vm::nextMonth,
                    onSelectPeriodScope = vm::setPeriodScope,
                    onPreviousPeriodClick = vm::previousPeriod,
                    onNextPeriodClick = vm::nextPeriod,
                    onSetFinancialMonthStartDay = vm::setFinancialMonthStartDay,
                    onDismissBudgetAlert = vm::dismissBudgetAlert,
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    @Suppress("LongMethod")
    fun filteredAlertDismissal_staysSessionLocalAndRestoresGlobalAlertWhenFilterCleared() =
        runBlocking {
            val vm = createSeededViewModel()
            vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 200_000L, monthOnly = false)
            val hdfcId =
                vm.uiState.value.summary.accounts
                    .first { it.last4 == "1234" }
                    .accountId

            // Unfiltered: ₹2,200 / ₹2,000 -> EXCEEDED_100 active
            assertEquals(
                BudgetAlertLevel.EXCEEDED_100,
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
                    .alertLevel,
            )

            // Filtered to HDFC: ₹1,800 / ₹2,000 -> WARNING_80 active
            vm.toggleAccountFilter(hdfcId)
            val hdfcAlert =
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertEquals(BudgetAlertLevel.WARNING_80, hdfcAlert.alertLevel)

            // Dismiss alert while filtered -> hidden for HDFC, NOT persisted to Room
            vm.dismissBudgetAlert(
                scopeKey = hdfcAlert.scopeKey,
                yearMonth = hdfcAlert.yearMonth,
                level = hdfcAlert.alertLevel,
            )
            assertTrue(
                vm.uiState.value.budgetSummary.activeAlerts
                    .none { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL },
            )
            assertTrue(
                vm.uiState.value.budgetSummary.overallProgress
                    ?.isAlertDismissed == true,
            )
            val persistedAfterFilteredDismiss =
                database
                    .passbookMonthlyBudgetDao()
                    .getAllSnapshot()
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertNull(
                "Filtered alert dismissal must not persist global dismissedAlertLevel",
                persistedAfterFilteredDismiss.dismissedAlertLevel,
            )

            // Clear account filter -> global EXCEEDED_100 alert is restored
            vm.toggleAccountFilter(hdfcId)
            assertNull(vm.uiState.value.selectedAccountId)
            assertEquals(
                BudgetAlertLevel.EXCEEDED_100,
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
                    .alertLevel,
            )

            // Re-filter to HDFC -> session-local dismissal still applies
            vm.toggleAccountFilter(hdfcId)
            assertTrue(
                vm.uiState.value.budgetSummary.activeAlerts
                    .none { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL },
            )

            // Updating budget clears stale session-local dismissal
            vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 200_000L, monthOnly = false)
            assertEquals(
                BudgetAlertLevel.WARNING_80,
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
                    .alertLevel,
            )

            // Unfiltered dismissal persists globally with active month and removes banner
            vm.toggleAccountFilter(hdfcId)
            vm.dismissBudgetAlert(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                level = BudgetAlertLevel.EXCEEDED_100,
            )
            val persistedAfterGlobalDismiss =
                database
                    .passbookMonthlyBudgetDao()
                    .getAllSnapshot()
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertEquals(BudgetAlertLevel.EXCEEDED_100.name, persistedAfterGlobalDismiss.dismissedAlertLevel)
            assertEquals("2026-11", persistedAfterGlobalDismiss.dismissedYearMonth)
            assertTrue(
                "Unfiltered recurring dismissal must remove active alert banner for the current month",
                vm.uiState.value.budgetSummary.activeAlerts
                    .none { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL },
            )
            assertTrue(
                vm.uiState.value.budgetSummary.overallProgress
                    ?.isAlertDismissed == true,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun recurringBudgetAlertDismissal_persistsActiveMonthRestoresInOtherMonthAndIsolatesFilteredByMonth() =
        runBlocking {
            val octoberCorpus =
                listOf(
                    PassbookSmsRecord(
                        smsId = "n627-oct-hdfc-swiggy",
                        senderAddress = "HDFCBK",
                        body =
                            "Rs.1,700.00 debited from A/c XX1234 to VPA swiggy@axisbank on 14-Oct-26. " +
                                "UPI Ref 631810001122. Avl Bal Rs.48,652.00.",
                        timestampEpochMillis = utcEpochN538(2026, 10, 14),
                    ),
                    PassbookSmsRecord(
                        smsId = "n627-oct-icici-swiggy",
                        senderAddress = "ICICIB",
                        body =
                            "Rs.500.00 debited from A/c XX5678 to VPA swiggy@axisbank on 18-Oct-26. " +
                                "UPI Ref 632210003344. Avl Bal Rs.23,000.00.",
                        timestampEpochMillis = utcEpochN538(2026, 10, 18),
                    ),
                )
            val vm = createSeededViewModel(messages = multiAccountCorpusN538() + octoberCorpus)
            vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 200_000L, monthOnly = false)
            val hdfcId =
                vm.uiState.value.summary.accounts
                    .first { it.last4 == "1234" }
                    .accountId

            // 1. Account-filtered recurring dismissal in 2026-11 must not leak to 2026-10
            assertEquals(
                "2026-11",
                vm.uiState.value.selectedYearMonth
                    ?.toString(),
            )
            vm.toggleAccountFilter(hdfcId)
            val novFilteredAlert =
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertEquals(BudgetAlertLevel.WARNING_80, novFilteredAlert.alertLevel)

            vm.dismissBudgetAlert(
                scopeKey = novFilteredAlert.scopeKey,
                yearMonth = novFilteredAlert.yearMonth,
                level = novFilteredAlert.alertLevel,
            )
            assertTrue(
                vm.uiState.value.budgetSummary.activeAlerts
                    .none { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL },
            )

            vm.previousMonth()
            composeRule.waitUntil(3_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.selectedYearMonth
                    ?.toString() == "2026-10"
            }
            assertEquals(
                "2026-10",
                vm.uiState.value.selectedYearMonth
                    ?.toString(),
            )
            assertEquals(
                BudgetAlertLevel.WARNING_80,
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
                    .alertLevel,
            )
            assertFalse(
                vm.uiState.value.budgetSummary.overallProgress
                    ?.isAlertDismissed == true,
            )

            // Returning to 2026-11 keeps the filtered dismissal active for 2026-11
            vm.nextMonth()
            composeRule.waitUntil(3_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.selectedYearMonth
                    ?.toString() == "2026-11"
            }
            assertEquals(
                "2026-11",
                vm.uiState.value.selectedYearMonth
                    ?.toString(),
            )
            assertTrue(
                vm.uiState.value.budgetSummary.activeAlerts
                    .none { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL },
            )

            // 2. Unfiltered recurring dismissal in 2026-11 persists dismissedYearMonth and restores in 2026-10
            vm.toggleAccountFilter(hdfcId)
            assertNull(vm.uiState.value.selectedAccountId)
            val novGlobalAlert =
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertEquals(BudgetAlertLevel.EXCEEDED_100, novGlobalAlert.alertLevel)

            vm.dismissBudgetAlert(
                scopeKey = novGlobalAlert.scopeKey,
                yearMonth = novGlobalAlert.yearMonth,
                level = novGlobalAlert.alertLevel,
            )
            val persisted =
                database
                    .passbookMonthlyBudgetDao()
                    .getAllSnapshot()
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertEquals(BudgetAlertLevel.EXCEEDED_100.name, persisted.dismissedAlertLevel)
            assertEquals("2026-11", persisted.dismissedYearMonth)
            assertTrue(
                vm.uiState.value.budgetSummary.activeAlerts
                    .none { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL },
            )
            assertTrue(
                vm.uiState.value.budgetSummary.overallProgress
                    ?.isAlertDismissed == true,
            )

            // Navigating to 2026-10 restores the recurring alert banner
            vm.previousMonth()
            composeRule.waitUntil(3_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.selectedYearMonth
                    ?.toString() == "2026-10"
            }
            assertEquals(
                "2026-10",
                vm.uiState.value.selectedYearMonth
                    ?.toString(),
            )
            assertEquals(
                BudgetAlertLevel.EXCEEDED_100,
                vm.uiState.value.budgetSummary.activeAlerts
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
                    .alertLevel,
            )
            assertFalse(
                vm.uiState.value.budgetSummary.overallProgress
                    ?.isAlertDismissed == true,
            )

            // Returning to 2026-11 keeps the banner dismissed
            vm.nextMonth()
            composeRule.waitUntil(3_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.selectedYearMonth
                    ?.toString() == "2026-11"
            }
            assertEquals(
                "2026-11",
                vm.uiState.value.selectedYearMonth
                    ?.toString(),
            )
            assertTrue(
                vm.uiState.value.budgetSummary.activeAlerts
                    .none { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL },
            )
        }

    @Test
    fun recurringBudgetAlertDismissal_whenSelectedYearMonthIsNull_persistsNullDismissedYearMonthSafely() =
        runBlocking {
            val testDispatcher = StandardTestDispatcher()
            val budgetStore =
                RoomPassbookBudgetStore(
                    dao = database.passbookMonthlyBudgetDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            try {
                val vm =
                    PassbookViewModel(
                        engine = engine,
                        budgetStore = budgetStore,
                        defaultDispatcher = testDispatcher,
                        ioDispatcher = testDispatcher,
                    ).also(viewModelTeardown::track)
                assertNull(vm.uiState.value.selectedYearMonth)
                vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 200_000L, monthOnly = false)

                vm.dismissBudgetAlert(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    level = BudgetAlertLevel.EXCEEDED_100,
                )

                val persisted =
                    database
                        .passbookMonthlyBudgetDao()
                        .getAllSnapshot()
                        .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
                assertEquals(BudgetAlertLevel.EXCEEDED_100.name, persisted.dismissedAlertLevel)
                assertNull(persisted.dismissedYearMonth)
            } finally {
                viewModelTeardown.cancelAndJoinAll { testDispatcher.scheduler.runCurrent() }
            }
        }

    @Test
    @Suppress("LongMethod")
    fun filteredBudgetSurfaces_displayScopeNotesTalkBackContextAndIsolateBannerDismissal() =
        runBlocking {
            val vm = createSeededViewModel()
            val diningKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
            vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 200_000L, monthOnly = false)
            vm.setBudgetForCategoryKey(categoryKey = diningKey, limitPaise = 150_000L, monthOnly = false)
            renderPassbook(vm)

            val hdfcAccount =
                vm.uiState.value.summary.accounts
                    .first { it.last4 == "1234" }
            val expectedAccountName = resolveAccountDisplayName(hdfcAccount, vm.uiState.value.accountNicknames)

            // 1. Unfiltered state omits filtered-scope notes
            composeRule.onNodeWithTag(PassbookBudgetTestTags.HERO_BUDGET_SCOPE_NOTE).assertDoesNotExist()
            composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PassbookBudgetTestTags.MONTHLY_BUDGET_SCOPE_NOTE).assertDoesNotExist()
            composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_SCOPE_NOTE).assertDoesNotExist()
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertScopeNote(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                .assertDoesNotExist()

            // 2. Filtered to HDFC: Overview hero strip shows scope note & TalkBack context
            vm.toggleAccountFilter(hdfcAccount.accountId)
            composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(PassbookBudgetTestTags.HERO_BUDGET_SCOPE_NOTE).assertIsDisplayed()
            composeRule
                .onNodeWithText("Showing $expectedAccountName spend against all-accounts limit")
                .assertIsDisplayed()
            val heroProgressCd =
                composeRule
                    .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    .orEmpty()
                    .joinToString(" ")
            assertTrue("Expected hero progress CD to mention account: $heroProgressCd", heroProgressCd.contains(expectedAccountName))
            assertTrue(
                "Expected hero progress CD to mention all-accounts limit: $heroProgressCd",
                heroProgressCd.contains("all-accounts limit"),
            )

            // 3. Budgets & Bills tab shows scope notes on monthly card, alert banner, and category budgets card
            composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(PassbookBudgetTestTags.MONTHLY_BUDGET_SCOPE_NOTE).assertIsDisplayed()
            composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_SCOPE_NOTE).assertIsDisplayed()
            composeRule
                .onNodeWithText("Showing $expectedAccountName spend against all-accounts limits")
                .assertIsDisplayed()
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertScopeNote(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                .assertIsDisplayed()
            composeRule.onNodeWithText("₹1,800 of ₹2,000 · ₹200 left", useUnmergedTree = true).assertIsDisplayed()

            val outerAlertNode =
                composeRule
                    .onNodeWithTag(PassbookBudgetTestTags.alertBanner(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                    .fetchSemanticsNode()
            assertNull(
                "Outer budget alert Surface must not carry LiveRegion",
                outerAlertNode.config.getOrNull(SemanticsProperties.LiveRegion),
            )
            assertNull(
                "Outer budget alert Surface must not carry ContentDescription wrapping dismiss button",
                outerAlertNode.config.getOrNull(SemanticsProperties.ContentDescription),
            )

            val alertBannerCd =
                composeRule
                    .onNodeWithTag(PassbookBudgetTestTags.alertStatus(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    .orEmpty()
                    .joinToString(" ")
            assertTrue("Expected alert banner CD to mention account: $alertBannerCd", alertBannerCd.contains(expectedAccountName))
            assertTrue(
                "Expected alert banner CD to mention all-accounts limit: $alertBannerCd",
                alertBannerCd.contains("all-accounts limit"),
            )

            val categoryRowCd =
                composeRule
                    .onNodeWithTag(PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING))
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    .orEmpty()
                    .joinToString(" ")
            assertTrue("Expected category row CD to mention account: $categoryRowCd", categoryRowCd.contains(expectedAccountName))
            assertTrue(
                "Expected category row CD to mention all-accounts limit: $categoryRowCd",
                categoryRowCd.contains("all-accounts limit"),
            )

            // 4. Dismiss alert banner while filtered -> hides banner, leaves DB untouched, restores on filter clear
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertDismiss(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                .performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertBanner(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                .assertDoesNotExist()
            val persisted =
                database
                    .passbookMonthlyBudgetDao()
                    .getAllSnapshot()
                    .first { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL }
            assertNull(persisted.dismissedAlertLevel)

            vm.toggleAccountFilter(hdfcAccount.accountId)
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertBanner(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                .assertIsDisplayed()
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertScopeNote(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                .assertDoesNotExist()
        }

    @Test
    fun budgetEditorDialog_showsGlobalScopeNoticeClearsFilterAndStatesAllAccountsOnClearConfirm() {
        val vm = createSeededViewModel()
        vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 200_000L, monthOnly = false)
        renderPassbook(vm)

        val hdfcAccount =
            vm.uiState.value.summary.accounts
                .first { it.last4 == "1234" }
        val expectedAccountName = resolveAccountDisplayName(hdfcAccount, vm.uiState.value.accountNicknames)

        // Open editor unfiltered -> no filtered scope notice
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_SCOPE_NOTICE).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Filter to HDFC and open editor -> scope notice and one-tap clear filter button appear
        vm.toggleAccountFilter(hdfcAccount.accountId)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_SCOPE_NOTICE).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Filtered by $expectedAccountName. Budgets apply to all accounts—saving or clearing updates the all-accounts limit.",
            ).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_CLEAR_FILTER_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .assertIsDisplayed()

        // Clear confirmation copy states all-accounts impact
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText("all-accounts monthly budget target", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_DISMISS_BUTTON).performClick()
        composeRule.waitForIdle()

        // One-tap "Show all accounts" clears account filter and removes scope notice
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_CLEAR_FILTER_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertNull(vm.uiState.value.selectedAccountId)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_SCOPE_NOTICE).assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun filteredBudgetProgressAndAlertBanner_withHideBalances_masksSpokenAmountsWithoutBullets() {
        val progress =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "",
                isMonthOverride = false,
                category = null,
                limitPaise = 200_000L,
                spentPaise = 180_000L,
                remainingPaise = 20_000L,
                overspentPaise = 0L,
                utilizationRatio = 0.9f,
                utilizationPercent = 90,
                alertLevel = BudgetAlertLevel.WARNING_80,
                isAlertDismissed = false,
            )
        val alert =
            PassbookBudgetAlertBanner(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "",
                category = null,
                limitPaise = 200_000L,
                spentPaise = 180_000L,
                overspentPaise = 0L,
                utilizationPercent = 90,
                alertLevel = BudgetAlertLevel.WARNING_80,
            )

        composeRule.setContent {
            MySmsTheme {
                androidx.compose.foundation.layout.Column {
                    PassbookBudgetHeroStrip(
                        overallProgress = progress,
                        hasAnyBudget = true,
                        monthLabel = "Nov 2026",
                        hideBalances = true,
                        onOpenBudgetEditor = {},
                        selectedAccountDisplayName = "HDFC ••1234",
                    )
                    PassbookBudgetAlertBannerItem(
                        alert = alert,
                        hideBalances = true,
                        onDismiss = {},
                        selectedAccountDisplayName = "HDFC ••1234",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val progressCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue(progressCd.contains("Amount hidden"))
        assertTrue(progressCd.contains("HDFC ••1234"))
        assertTrue(progressCd.contains("all-accounts limit"))
        assertFalse("Filtered progress CD must not contain masked amount bullets", progressCd.contains("₹•"))

        val alertCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.alertStatus(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue(alertCd.contains("Amount hidden"))
        assertTrue(alertCd.contains("HDFC ••1234"))
        assertTrue(alertCd.contains("all-accounts limit"))
        assertFalse("Filtered alert CD must not contain masked amount bullets", alertCd.contains("₹•"))
    }
}

private fun utcEpochN538(
    year: Int,
    month: Int,
    day: Int,
): Long =
    LocalDateTime
        .of(year, month, day, 12, 0)
        .toInstant(ZoneOffset.UTC)
        .toEpochMilli()

private fun multiAccountCorpusN538(): List<PassbookSmsRecord> =
    listOf(
        PassbookSmsRecord(
            smsId = "n538-hdfc-swiggy",
            senderAddress = "HDFCBK",
            body =
                "Rs.1,200.00 debited from A/c XX1234 to VPA swiggy@axisbank on 14-Nov-26. " +
                    "UPI Ref 631810009988. Avl Bal Rs.46,652.00.",
            timestampEpochMillis = utcEpochN538(2026, 11, 14),
        ),
        PassbookSmsRecord(
            smsId = "n538-hdfc-amazon",
            senderAddress = "HDFCBK",
            body =
                "Rs.600.00 debited from A/c XX1234 to VPA amazon@apl on 16-Nov-26. " +
                    "UPI Ref 632010007766. Avl Bal Rs.46,052.00.",
            timestampEpochMillis = utcEpochN538(2026, 11, 16),
        ),
        PassbookSmsRecord(
            smsId = "n538-icici-swiggy",
            senderAddress = "ICICIB",
            body =
                "Rs.400.00 debited from A/c XX5678 to VPA swiggy@axisbank on 18-Nov-26. " +
                    "UPI Ref 632210005544. Avl Bal Rs.22,000.00.",
            timestampEpochMillis = utcEpochN538(2026, 11, 18),
        ),
    )
