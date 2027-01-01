package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN272PassbookPeriodHeaderAndBudgetSummaryTest {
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

    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, 12, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun multiMonthCorpus(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "n272-oct-swiggy",
                senderAddress = "HDFCBK",
                body =
                    "Rs.850.00 debited from A/c XX1234 to VPA swiggy@axisbank on 12-Oct-26. " +
                        "UPI Ref 628510001122. Avl Bal Rs.48,501.00.",
                timestampEpochMillis = utcEpoch(2026, 10, 12),
            ),
            PassbookSmsRecord(
                smsId = "n272-nov-swiggy",
                senderAddress = "HDFCBK",
                body =
                    "Rs.1,200.00 debited from A/c XX1234 to VPA swiggy@axisbank on 14-Nov-26. " +
                        "UPI Ref 631810009988. Avl Bal Rs.46,652.00.",
                timestampEpochMillis = utcEpoch(2026, 11, 14),
            ),
            PassbookSmsRecord(
                smsId = "n272-nov-groceries",
                senderAddress = "HDFCBK",
                body =
                    "Rs.600.00 debited from A/c XX1234 to VPA blinkit@okhdfcbank on 18-Nov-26. " +
                        "UPI Ref 632210007766. Avl Bal Rs.46,052.00.",
                timestampEpochMillis = utcEpoch(2026, 11, 18),
            ),
        )

    private fun createSeededViewModel(): PassbookViewModel {
        val budgetStore =
            RoomPassbookBudgetStore(
                dao = database.passbookMonthlyBudgetDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        PassbookBudgetStoreRegistry.register(context, budgetStore)
        val vm = PassbookViewModel(repository = repository, engine = engine, budgetStore = budgetStore).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = multiMonthCorpus(),
                referenceTimeMillis = utcEpoch(2026, 11, 20),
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
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    @Suppress("LongMethod")
    fun sharedPeriodHeader_visibleAndInteractiveAcrossAllThreeTabs_withoutLeavingActiveTab() {
        val vm = createSeededViewModel()
        renderPassbook(vm)

        // Overview: shared period header displays active period, prev/next buttons, scope chips, and cycle start chip
        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_period_header_label").assertTextContains("Nov 2026", substring = true)
        composeRule
            .onNodeWithTag("passbook_prev_month_btn")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("passbook_next_month_btn")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_period_scope_MONTH")
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("passbook_period_scope_QUARTER").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("passbook_period_scope_YEAR").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("passbook_period_scope_CUSTOM").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("passbook_cycle_start_day_chip").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        // Dismiss scope menu by selecting current Month item
        composeRule.onNodeWithTag("passbook_period_scope_MONTH").performClick()
        composeRule.waitForIdle()

        // Switch to Activity: shared period header remains visible and stepping to previous month stays on Activity
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_prev_month_btn").performClick()
        composeRule.waitUntil(3_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.uiState.value.summary.monthLabel
                .contains("Oct 2026")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag("passbook_period_header_label").assertTextContains("Oct 2026", substring = true)

        // Switch to Year directly from Activity: cycle item hides and active tab remains Activity
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_scope_YEAR").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag("passbook_period_header_label").assertTextContains("2026", substring = true)
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_cycle_start_day_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_period_scope_YEAR").performClick()
        composeRule.waitForIdle()

        // Switch to Budgets & Bills: shared period header stays visible with Year scope
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_header_card").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_scope_YEAR").assertIsSelected()
    }

    @Test
    fun budgetsAndBillsTab_showsEmptySetupPrompt_opensEditor_rendersProgressAndRespectsHideBalances() {
        val vm = createSeededViewModel()
        renderPassbook(vm)

        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()

        // With no budgets configured, Monthly Budget summary card displays empty prompt and "Set budget" CTA
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MONTHLY_BUDGET_SUMMARY_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MONTHLY_BUDGET_EMPTY_PROMPT).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertTextContains("Set budget", substring = true)
            .performClick()
        composeRule.waitForIdle()

        // Existing Monthly Spend Budget editor dialog opens and saves overall budget
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_EDITOR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("2500")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        // Summary card now renders overall budget progress and switches CTA to "Edit budget"
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MONTHLY_BUDGET_EMPTY_PROMPT).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_ACTION_BUTTON)
            .assertTextContains("Edit budget", substring = true)
        composeRule.onNodeWithText("₹1,800 of ₹2,500 · ₹700 left", useUnmergedTree = true).assertIsDisplayed()

        // Toggling hideBalances masks amounts in Monthly Budget summary card
        composeRule.onNodeWithTag("toggle_hide_balances").performClick()
        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule.onAllNodesWithText("₹1,800", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        assertEquals(
            0,
            composeRule.onAllNodesWithText("₹2,500", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun budgetsAndBillsTab_nonMonthlyScope_showsNoticeAndSwitchToMonthRestoresMonthlyBudgets() {
        val vm = createSeededViewModel()
        vm.setBudgetForCategoryKey(categoryKey = null, limitPaise = 250_000L, monthOnly = false)
        renderPassbook(vm)

        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()

        // Select Quarter from the shared period header menu while on Budgets & Bills
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_scope_QUARTER").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.NON_MONTHLY_BUDGET_SCOPE_NOTICE).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.SWITCH_TO_MONTH_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Restores Month scope and shows monthly budget progress immediately
        assertEquals(PassbookPeriodScope.Month, vm.uiState.value.periodScope)
        assertTrue(vm.uiState.value.isMonthlyBudgetScope)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.NON_MONTHLY_BUDGET_SCOPE_NOTICE).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_cycle_start_day_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_period_scope_MONTH").performClick()
        composeRule.waitForIdle()

        // Custom range also triggers the non-monthly scope notice and preserves ActiveFiltersSummaryRow dismissal on Activity
        vm.setPeriodScope(PassbookPeriodScope.CustomRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 20)))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_edit_custom_range_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.NON_MONTHLY_BUDGET_SCOPE_NOTICE).assertIsDisplayed()

        // Switch to Activity -> Custom range chip still appears in ActiveFiltersSummaryRow and dismissing restores Month
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_active_filters")
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.DATE_RANGE_CHIP).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookPeriodScope.Month, vm.uiState.value.periodScope)
    }
}
