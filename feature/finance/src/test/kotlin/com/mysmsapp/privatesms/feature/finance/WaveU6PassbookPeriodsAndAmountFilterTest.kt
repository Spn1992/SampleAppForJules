package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.component.assertSelectableGroupChildrenAreSelectable
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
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
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveU6PassbookPeriodsAndAmountFilterTest {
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

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
        minute: Int = 0,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, minute)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun debitSms(
        id: String,
        merchant: String,
        rupees: Int,
        epochMillis: Long,
        last4: String = "4321",
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "AX-HDFCBK",
            body = "Rs.$rupees.00 spent on HDFC Bank A/c XX$last4 at $merchant via UPI. Avl Bal Rs.50000.00",
            timestampEpochMillis = epochMillis,
        )

    private fun buildMultiYearCorpus(): List<PassbookSmsRecord> =
        listOf(
            // 2025 Q4 (Nov, Dec)
            debitSms("sms-2025-11", "Zomato", 400, istEpoch(2025, 11, 10)),
            debitSms("sms-2025-12", "Swiggy", 600, istEpoch(2025, 12, 15)),
            // 2026 Q1 (Jan, Feb, Mar)
            debitSms("sms-2026-01", "Uber", 250, istEpoch(2026, 1, 5)),
            debitSms("sms-2026-02", "Amazon", 1500, istEpoch(2026, 2, 14)),
            debitSms("sms-2026-03", "Flipkart", 2000, istEpoch(2026, 3, 20)),
            // 2026 Q2 (Apr, May, Jun)
            debitSms("sms-2026-04", "BigBasket", 800, istEpoch(2026, 4, 12)),
            debitSms("sms-2026-05", "Blinkit", 500, istEpoch(2026, 5, 18)),
            debitSms("sms-2026-06", "Swiggy", 1200, istEpoch(2026, 6, 22)),
            // 2026 Q3 (Jul, Aug, Sep)
            debitSms("sms-2026-07", "Netflix", 649, istEpoch(2026, 7, 1)),
            debitSms("sms-2026-08", "Spotify", 199, istEpoch(2026, 8, 1)),
            debitSms("sms-2026-09", "Airtel", 999, istEpoch(2026, 9, 5)),
            // 2026 Q4 (Oct, Nov, Dec)
            debitSms("sms-2026-10", "Zomato", 1000, istEpoch(2026, 10, 10)),
            debitSms("sms-2026-11", "Uber", 700, istEpoch(2026, 11, 10)),
            debitSms("sms-2026-12", "Amazon", 3000, istEpoch(2026, 12, 15)),
        )

    private fun createViewModel(budgetStore: PassbookBudgetStore = InMemoryPassbookBudgetStore()): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = istEpoch(2026, 12, 20),
            engine = PassbookLedgerEngine(),
            repository = null,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
            budgetStore = budgetStore,
        )

    @Test
    fun `periodEpochBounds uses exact Asia Kolkata midnight boundaries for Quarter, Year, and CustomRange`() {
        val q2Bounds = periodEpochBounds(PassbookPeriodScope.Quarter(2026, 2), YearMonth.of(2026, 5))!!
        assertEquals(istEpoch(2026, 4, 1, 0, 0), q2Bounds.first)
        assertEquals(istEpoch(2026, 7, 1, 0, 0), q2Bounds.second)

        val yearBounds = periodEpochBounds(PassbookPeriodScope.Year(2026), YearMonth.of(2026, 5))!!
        assertEquals(istEpoch(2026, 1, 1, 0, 0), yearBounds.first)
        assertEquals(istEpoch(2027, 1, 1, 0, 0), yearBounds.second)

        val customBounds =
            periodEpochBounds(
                PassbookPeriodScope.CustomRange(LocalDate.of(2026, 2, 14), LocalDate.of(2026, 2, 14)),
                null,
            )!!
        assertEquals(istEpoch(2026, 2, 14, 0, 0), customBounds.first)
        assertEquals(istEpoch(2026, 2, 15, 0, 0), customBounds.second)
    }

    @Test
    @Suppress("LongMethod")
    fun `PassbookViewModel multi-period scope updates totals, analytics, 12-month trend, stepping, and budget isolation`() =
        runBlocking {
            val budgetStore = InMemoryPassbookBudgetStore()
            budgetStore.setBudget(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 200_000L, // ₹2,000 -> exceeded in Dec 2026 (₹3,000)
            )
            val vm = createViewModel(budgetStore)
            vm.ingestMessages(buildMultiYearCorpus(), referenceTimeMillis = istEpoch(2026, 12, 20))

            // Default Month scope (Dec 2026): ₹3,000 spend, 6-month trend window, monthly budget active
            val monthState = vm.uiState.value
            assertEquals(PassbookPeriodScope.Month, monthState.periodScope)
            assertEquals(300_000L, monthState.activePeriodNetSpendPaise)
            assertEquals(1, monthState.filteredSettledActivity.size)
            assertEquals(6, monthState.spendTrendComparison.points.size)
            assertTrue(monthState.isMonthlyBudgetScope)
            assertTrue(monthState.budgetSummary.hasAnyBudget)
            assertTrue(monthState.budgetSummary.activeAlerts.isNotEmpty())

            // Quarter scope (Q4 2026: Oct ₹1000 + Nov ₹700 + Dec ₹3000 = ₹4700)
            vm.selectPeriodScopeKind(PassbookPeriodScopeKind.QUARTER)
            val q4State = vm.uiState.value
            assertEquals(PassbookPeriodScope.Quarter(2026, 4), q4State.periodScope)
            assertEquals(470_000L, q4State.activePeriodNetSpendPaise)
            assertEquals(3, q4State.filteredSettledActivity.size)
            assertEquals(3, q4State.spendTrendComparison.points.size)
            assertFalse(q4State.isMonthlyBudgetScope)
            assertFalse(q4State.budgetSummary.hasAnyBudget)
            assertTrue(q4State.budgetSummary.activeAlerts.isEmpty())
            assertTrue(q4State.canNavigatePreviousPeriod)
            assertFalse(q4State.canNavigateNextPeriod)

            // Step to previous quarter (Q3 2026: Jul ₹649 + Aug ₹199 + Sep ₹999 = ₹1847)
            vm.previousPeriod()
            val q3State = vm.uiState.value
            assertEquals(PassbookPeriodScope.Quarter(2026, 3), q3State.periodScope)
            assertEquals(184_700L, q3State.activePeriodNetSpendPaise)
            assertTrue(q3State.canNavigateNextPeriod)

            // Year scope (2026: all 12 months in 2026 = 12 trend bars)
            vm.selectPeriodScopeKind(PassbookPeriodScopeKind.YEAR)
            val year2026State = vm.uiState.value
            assertEquals(PassbookPeriodScope.Year(2026), year2026State.periodScope)
            assertEquals(12, year2026State.filteredSettledActivity.size)
            assertEquals(12, year2026State.spendTrendComparison.points.size)
            assertTrue(year2026State.canNavigatePreviousPeriod)
            assertFalse(year2026State.canNavigateNextPeriod)

            // Step to previous year (2025: Nov ₹400 + Dec ₹600 = ₹1000)
            vm.previousPeriod()
            val year2025State = vm.uiState.value
            assertEquals(PassbookPeriodScope.Year(2025), year2025State.periodScope)
            assertEquals(100_000L, year2025State.activePeriodNetSpendPaise)
            assertEquals(2, year2025State.filteredSettledActivity.size)
            assertFalse(year2025State.canNavigatePreviousPeriod)
            assertTrue(year2025State.canNavigateNextPeriod)

            // CustomRange (2026-02-14 to 2026-04-12: Feb ₹1500 + Mar ₹2000 + Apr ₹800 = ₹4300)
            vm.setCustomDateRange(LocalDate.of(2026, 2, 14), LocalDate.of(2026, 4, 12))
            val customState = vm.uiState.value
            assertEquals(430_000L, customState.activePeriodNetSpendPaise)
            assertEquals(3, customState.filteredSettledActivity.size)
            assertFalse(customState.canNavigatePreviousPeriod)
            assertFalse(customState.canNavigateNextPeriod)
            assertFalse(customState.isMonthlyBudgetScope)

            // Switching back to Month restores monthly budget summary & alerts
            vm.selectPeriodScopeKind(PassbookPeriodScopeKind.MONTH)
            assertTrue(vm.uiState.value.isMonthlyBudgetScope)
            assertTrue(vm.uiState.value.budgetSummary.hasAnyBudget)
            assertTrue(
                vm.uiState.value.budgetSummary.activeAlerts
                    .isNotEmpty(),
            )
        }

    @Test
    fun `amount range filter is inclusive, rejects invalid bounds, and CSV export honors filters with last4 masking`() =
        runBlocking {
            val vm = createViewModel()
            vm.ingestMessages(buildMultiYearCorpus(), referenceTimeMillis = istEpoch(2026, 12, 20))

            // Switch to Year 2026
            vm.setPeriodScope(PassbookPeriodScope.Year(2026))
            assertEquals(12, vm.uiState.value.filteredSettledActivity.size)

            // Reject min > max
            assertFalse(vm.setAmountRangeFilter(minPaise = 200_000L, maxPaise = 100_000L))
            assertFalse(vm.uiState.value.hasActiveAmountFilter)

            // Inclusive [₹500, ₹1000] in 2026: May ₹500, Jul ₹649, Nov ₹700, Apr ₹800, Sep ₹999, Oct ₹1000 -> 6 rows
            assertTrue(vm.setAmountRangeFilter(minPaise = 50_000L, maxPaise = 100_000L))
            assertTrue(vm.uiState.value.hasActiveAmountFilter)
            assertTrue(vm.uiState.value.hasActiveActivityFilters)
            val filtered = vm.uiState.value.filteredSettledActivity
            assertEquals(6, filtered.size)
            assertTrue(filtered.all { it.amountPaise in 50_000L..100_000L })
            assertTrue(filtered.any { it.amountPaise == 50_000L })
            assertTrue(filtered.any { it.amountPaise == 100_000L })

            // ACTIVE_FILTERED CSV export honors both Year(2026) and [₹500, ₹1000] and masks account to last4
            val out = ByteArrayOutputStream()
            vm.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { out }
            assertEquals(
                PassbookCsvExportFeedback.Success(6, PassbookCsvExportScope.ACTIVE_FILTERED),
                vm.uiState.value.csvExportFeedback,
            )
            val csvText = out.toString(Charsets.UTF_8.name())
            val csvLines = csvText.trim().split("\r\n")
            assertEquals(7, csvLines.size)
            assertTrue(csvText.contains("4321"))
            assertFalse(csvText.contains("3000.00"))
            assertFalse(csvText.contains("199.00"))

            // clearActivityFilters resets amount range
            vm.clearActivityFilters()
            assertFalse(vm.uiState.value.hasActiveAmountFilter)
            assertEquals(12, vm.uiState.value.filteredSettledActivity.size)
        }

    @Test
    @Suppress("LongMethod")
    @Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
    fun `PassbookScreen UI switches periods, validates amount filter dialog, and reflows at 200 percent font scale on 320dp`() {
        val budgetStore = InMemoryPassbookBudgetStore()
        val vm = createViewModel(budgetStore)
        runBlocking {
            budgetStore.setBudget(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                limitPaise = 200_000L,
            )
            vm.ingestMessages(buildMultiYearCorpus(), referenceTimeMillis = istEpoch(2026, 12, 20))
        }

        composeRule.setContent {
            val uiState by vm.uiState.collectAsState()
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                MySmsTheme {
                    PassbookScreen(
                        state = uiState,
                        onToggleHideBalances = vm::toggleHideBalances,
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = vm::selectTransaction,
                        onApplyOverride = vm::applyTransactionOverride,
                        onOpenSourceSms = {},
                        onPreviousMonthClick = vm::previousMonth,
                        onNextMonthClick = vm::nextMonth,
                        onSelectPeriodScope = vm::setPeriodScope,
                        onPreviousPeriodClick = vm::previousPeriod,
                        onNextPeriodClick = vm::nextPeriod,
                        onSetAmountRangeFilter = { min, max -> vm.setAmountRangeFilter(min, max) },
                        onClearAllFilters = vm::clearActivityFilters,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_scope_row").assertIsDisplayed()
        val periodScopeRowNode = composeRule.onNodeWithTag("passbook_period_scope_row").fetchSemanticsNode()
        periodScopeRowNode.assertSubtreeVoiceLabelAndToggleSemantics()
        periodScopeRowNode.assertSelectableGroupChildrenAreSelectable()
        val selectableGroupNode =
            periodScopeRowNode.children.single { SemanticsProperties.SelectableGroup in it.config }
        assertEquals(
            4,
            selectableGroupNode.children.count {
                it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton
            },
        )
        assertTrue(
            "Cycle start day chip must sit outside selectableGroup",
            selectableGroupNode.children.none {
                it.config.getOrNull(SemanticsProperties.TestTag) == "passbook_cycle_start_day_chip"
            },
        )
        composeRule
            .onNodeWithTag("passbook_cycle_start_day_chip")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Cycle: Day 1, financial month start day")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()

        // Switch to Quarter: header updates to Q4 2026 and monthly budget strip hides
        composeRule.onNodeWithTag("passbook_period_scope_QUARTER").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("net_spend_title").assertTextContains("Q4 2026", substring = true)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_prev_month_btn").assertIsEnabled()
        composeRule.onNodeWithTag("passbook_next_month_btn").assertIsNotEnabled()

        // Switch to Activity tab, open Amount filter dialog, verify min > max inline error, then apply valid range
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_filters")
        composeRule
            .onNodeWithTag("passbook_amount_filter_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("2000")
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("500")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_error").assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("800")
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("1500")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertDoesNotExist()
        assertEquals(80_000L, vm.uiState.value.minAmountPaise)
        assertEquals(150_000L, vm.uiState.value.maxAmountPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun `PassbookAmountFilterDialog under hideBalances reveals, hides, preserves untouched bound, and clears`() {
        var appliedRange: Pair<Long?, Long?>? = null
        var dismissedCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookAmountFilterDialog(
                    initialMinPaise = 80_000L,
                    initialMaxPaise = 150_000L,
                    hideBalances = true,
                    onDismiss = { dismissedCount++ },
                    onApply = { min, max -> appliedRange = min to max },
                )
            }
        }
        composeRule.waitForIdle()

        // No plaintext rupee values leaked on open
        composeRule.onNodeWithText("800", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("1500", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_amount_min_privacy_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_amount_max_privacy_hint").assertIsDisplayed()

        val hiddenMatcher =
            SemanticsMatcher("stateDescription is Hidden") { node ->
                node.config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Hidden"
            }
        val revealedMatcher =
            SemanticsMatcher("stateDescription is Revealed in this sheet") { node ->
                node.config.getOrElse(SemanticsProperties.StateDescription) { "" } == "Revealed in this sheet"
            }

        val minRevealBtn = composeRule.onNodeWithTag("passbook_amount_min_reveal_button")
        minRevealBtn.assertIsDisplayed().assert(hiddenMatcher)
        val bounds = minRevealBtn.getUnclippedBoundsInRoot()
        assertTrue("Expected reveal toggle height >= 48dp", (bounds.bottom - bounds.top) >= 48.dp)

        // Reveal min bound -> shows "800", then hide again -> clears back to hidden hint
        minRevealBtn.performClick()
        composeRule.waitForIdle()
        minRevealBtn.assert(revealedMatcher)
        composeRule.onNodeWithTag("passbook_amount_min_input").assertTextContains("800", substring = true)
        composeRule.onNodeWithTag("passbook_amount_min_privacy_hint").assertDoesNotExist()

        minRevealBtn.performClick()
        composeRule.waitForIdle()
        minRevealBtn.assert(hiddenMatcher)
        composeRule.onNodeWithText("800", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_amount_min_privacy_hint").assertIsDisplayed()

        // Editing only max to 500 (< preserved hidden min 800) fails order validation
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("500")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_filter_error").assertIsDisplayed()
        assertEquals(null, appliedRange)

        // Editing max to 2000 preserves untouched hidden min (80_000L) on Apply
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextReplacement("2000")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        assertEquals(80_000L to 200_000L, appliedRange)
        assertEquals(1, dismissedCount)

        // Clear resets both bounds to null even while hidden
        composeRule.onNodeWithTag("passbook_amount_filter_clear_button").performClick()
        composeRule.waitForIdle()
        assertEquals(null to null, appliedRange)
        assertEquals(2, dismissedCount)
    }
}
