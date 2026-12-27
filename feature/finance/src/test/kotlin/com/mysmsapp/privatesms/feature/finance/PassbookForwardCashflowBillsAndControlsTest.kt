package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookForwardCashflowBillsAndControlsTest {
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

    @Test
    fun `summary strip and month rows display total and per-month bill counts`() {
        val bills = sampleFiveBills().take(3)
        val forecast = buildForecastSummary(bills = bills, startingLiquidPaise = 5_000_000L)

        setForecastContent(forecast = forecast, hideBalances = false)

        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILL_COUNT, useUnmergedTree = true)
            .assertTextContains("3 bills", substring = false)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastMonthBillCount("2026-12"), useUnmergedTree = true)
            .assertTextContains("2 bills", substring = false)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastMonthBillCount("2027-01"), useUnmergedTree = true)
            .assertTextContains("1 bill", substring = false)
    }

    @Test
    fun `inline upcoming bills render title, due date, source badge, account suffix, and amount`() {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val bills = sampleFiveBills().take(3)
            val forecast = buildForecastSummary(bills = bills, startingLiquidPaise = 5_000_000L)

            setForecastContent(forecast = forecast, hideBalances = false)

            composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_SECTION).assertIsDisplayed()

            val autopayNode =
                composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_1"))
            autopayNode.assertIsDisplayed()
            autopayNode.assertTextContains("Netflix", substring = true)
            autopayNode.assertTextContains("AutoPay", substring = true)
            autopayNode.assertTextContains("05 Dec 2026", substring = true)
            autopayNode.assertTextContains("••4321", substring = true)
            autopayNode.assertTextContains("₹649", substring = true)

            val recurringNode =
                composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_2"))
            recurringNode.assertIsDisplayed()
            recurringNode.assertTextContains("Home Broadband", substring = true)
            recurringNode.assertTextContains("Recurring", substring = true)
            recurringNode.assertTextContains("12 Dec 2026", substring = true)
            recurringNode.assertTextContains("₹1,199", substring = true)

            val cardNode =
                composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_3"))
            cardNode.assertIsDisplayed()
            cardNode.assertTextContains("HDFC Millennia", substring = true)
            cardNode.assertTextContains("Card bill", substring = true)
            cardNode.assertTextContains("18 Jan 2027", substring = true)
            cardNode.assertTextContains("••9876", substring = true)
            cardNode.assertTextContains("₹8,500", substring = true)

            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_EXPAND_TOGGLE)
                .assertDoesNotExist()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `inline upcoming bills render manual recurring source badge`() {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val manualBill =
                PassbookForecastBillItem(
                    id = "bill_manual_1",
                    source = PassbookCalendarBillSource.MANUAL_RECURRING,
                    dueDate = LocalDate.of(2026, 12, 15),
                    title = "House Rent",
                    amountPaise = 2_500_000L,
                    accountId = "acc_1",
                    accountLast4 = "4321",
                )
            val forecast = buildForecastSummary(bills = listOf(manualBill), startingLiquidPaise = 5_000_000L)

            setForecastContent(forecast = forecast, hideBalances = false)

            val manualNode =
                composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_manual_1"))
            manualNode.assertIsDisplayed()
            manualNode.assertTextContains("House Rent", substring = true)
            manualNode.assertTextContains("Manual recurring", substring = true)
            manualNode.assertTextContains("15 Dec 2026", substring = true)
            manualNode.assertTextContains("••4321", substring = true)
            manualNode.assertTextContains("₹25,000", substring = true)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `lists with more than three bills collapse by default and toggle with disclosureState`() {
        val forecast = buildForecastSummary(bills = sampleFiveBills(), startingLiquidPaise = 9_000_000L)

        setForecastContent(forecast = forecast, hideBalances = false)

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_1")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_3")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_4")).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_5")).assertDoesNotExist()

        val toggle = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_EXPAND_TOGGLE)
        toggle.performScrollTo().assertIsDisplayed()
        toggle.assertHeightIsAtLeast(48.dp)
        toggle.assertTextContains("Show 2 more bills", substring = false)
        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )

        toggle.performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_4"))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_5"))
            .performScrollTo()
            .assertIsDisplayed()
        toggle.performScrollTo().assertTextContains("Show fewer bills", substring = false)
        assertEquals(
            "Expanded",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )

        toggle.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_4")).assertDoesNotExist()
        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
    }

    @Test
    fun `shortfall state automatically expands bill lists longer than three items`() {
        val forecast = buildForecastSummary(bills = sampleFiveBills(), startingLiquidPaise = 200_000L)

        setForecastContent(forecast = forecast, hideBalances = false)

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SHORTFALL_INDICATOR).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_4"))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow("bill_5"))
            .performScrollTo()
            .assertIsDisplayed()

        val toggle = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_EXPAND_TOGGLE)
        toggle.performScrollTo().assertTextContains("Show fewer bills", substring = false)
        assertEquals(
            "Expanded",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
    }

    @Test
    fun `hideBalances masks itemized bill amounts visually and in accessibility descriptions`() {
        val forecast = buildForecastSummary(bills = sampleFiveBills().take(3), startingLiquidPaise = 5_000_000L)

        setForecastContent(forecast = forecast, hideBalances = true)

        listOf(
            "bill_1" to "649",
            "bill_2" to "1,199",
            "bill_3" to "8,500",
        ).forEach { (billId, rawAmount) ->
            val node =
                composeRule
                    .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastBillRow(billId))
                    .performScrollTo()
            node.assertIsDisplayed()
            val semantics = node.fetchSemanticsNode().config
            val mergedText = semantics.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
            val mergedCd = semantics.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
            assertTrue("Expected masked visual text for $billId, got: $mergedText", mergedText.contains("••••"))
            assertTrue("Expected masked spoken text for $billId, got: $mergedCd", mergedCd.contains("Amount hidden"))
            assertFalse("Bill amount leaked in text for $billId: $mergedText", mergedText.contains(rawAmount))
            assertFalse("Bill amount leaked in contentDescription for $billId: $mergedCd", mergedCd.contains(rawAmount))
            assertFalse("Rupee symbol leaked in contentDescription for $billId: $mergedCd", mergedCd.contains("₹"))
        }
    }

    @Test
    fun `mode, horizon, and income controls expose standardized roles, groups, and touch targets`() {
        val forecast = buildForecastSummary(bills = sampleFiveBills().take(3), startingLiquidPaise = 5_000_000L)

        setForecastContent(forecast = forecast, hideBalances = false)

        val modeGroup = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_GROUP).fetchSemanticsNode()
        assertNotNull(modeGroup.config.getOrNull(SemanticsProperties.SelectableGroup))

        val horizonGroup =
            composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_GROUP).fetchSemanticsNode()
        assertNotNull(horizonGroup.config.getOrNull(SemanticsProperties.SelectableGroup))

        listOf(
            PassbookAnalyticsTestTags.CASHFLOW_MODE_HISTORY,
            PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST,
            PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_30D,
            PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_60D,
            PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_90D,
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        val incomeToggle = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCLUDE_INCOME_TOGGLE)
        incomeToggle
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .assertTextContains("Bills-only projection", substring = true)

        incomeToggle.performClick()
        composeRule.waitForIdle()

        incomeToggle
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assertTextContains("Includes estimated monthly income", substring = true)
    }

    private fun setForecastContent(
        forecast: PassbookForwardCashflowSummary,
        hideBalances: Boolean,
    ) {
        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = forecast,
                    hideBalances = hideBalances,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun sampleFiveBills(): List<PassbookForecastBillItem> =
        listOf(
            PassbookForecastBillItem(
                id = "bill_1",
                source = PassbookCalendarBillSource.UPCOMING_MANDATE,
                dueDate = LocalDate.of(2026, 12, 5),
                title = "Netflix",
                amountPaise = 64_900L,
                accountId = "acc_1",
                accountLast4 = "4321",
            ),
            PassbookForecastBillItem(
                id = "bill_2",
                source = PassbookCalendarBillSource.RECURRING_COMMITMENT,
                dueDate = LocalDate.of(2026, 12, 12),
                title = "Home Broadband",
                amountPaise = 119_900L,
                accountId = "acc_2",
                accountLast4 = "",
            ),
            PassbookForecastBillItem(
                id = "bill_3",
                source = PassbookCalendarBillSource.CARD_BILL_DUE,
                dueDate = LocalDate.of(2027, 1, 18),
                title = "HDFC Millennia",
                amountPaise = 850_000L,
                accountId = "acc_3",
                accountLast4 = "9876",
            ),
            PassbookForecastBillItem(
                id = "bill_4",
                source = PassbookCalendarBillSource.UPCOMING_MANDATE,
                dueDate = LocalDate.of(2027, 1, 22),
                title = "Cloud Storage",
                amountPaise = 19_900L,
                accountId = "acc_1",
                accountLast4 = "4321",
            ),
            PassbookForecastBillItem(
                id = "bill_5",
                source = PassbookCalendarBillSource.RECURRING_COMMITMENT,
                dueDate = LocalDate.of(2027, 1, 28),
                title = "Gym Membership",
                amountPaise = 250_000L,
                accountId = "acc_2",
                accountLast4 = "1122",
            ),
        )

    private fun buildForecastSummary(
        bills: List<PassbookForecastBillItem>,
        startingLiquidPaise: Long,
    ): PassbookForwardCashflowSummary {
        val totalBills = bills.sumOf { it.amountPaise }
        val decBills = bills.filter { YearMonth.from(it.dueDate) == YearMonth.of(2026, 12) }
        val janBills = bills.filter { YearMonth.from(it.dueDate) == YearMonth.of(2027, 1) }

        fun buildHorizon(includeIncome: Boolean): PassbookHorizonForecast {
            val monthlyIncome = if (includeIncome) 3_000_000L else 0L
            val decTotal = decBills.sumOf { it.amountPaise }
            val janTotal = janBills.sumOf { it.amountPaise }
            val decNet = monthlyIncome - decTotal
            val janNet = monthlyIncome - janTotal
            val decEnd = startingLiquidPaise + decNet
            val janEnd = decEnd + janNet
            val points =
                listOf(
                    PassbookForecastMonthPoint(
                        yearMonth = YearMonth.of(2026, 12),
                        monthLabel = "Dec 2026",
                        projectedBillsPaise = decTotal,
                        projectedIncomePaise = monthlyIncome,
                        netCashflowPaise = decNet,
                        endingLiquidBalancePaise = decEnd,
                        billCount = decBills.size,
                    ),
                    PassbookForecastMonthPoint(
                        yearMonth = YearMonth.of(2027, 1),
                        monthLabel = "Jan 2027",
                        projectedBillsPaise = janTotal,
                        projectedIncomePaise = monthlyIncome,
                        netCashflowPaise = janNet,
                        endingLiquidBalancePaise = janEnd,
                        billCount = janBills.size,
                    ),
                )
            val totalIncome = monthlyIncome * 2
            return PassbookHorizonForecast(
                horizon = PassbookForecastHorizon.DAYS_30,
                includeRecurringIncome = includeIncome,
                startingLiquidBalancePaise = startingLiquidPaise,
                totalProjectedBillsPaise = totalBills,
                totalProjectedIncomePaise = totalIncome,
                netCashflowPaise = totalIncome - totalBills,
                endingLiquidBalancePaise = startingLiquidPaise + totalIncome - totalBills,
                billCount = bills.size,
                monthlyPoints = points,
                bills = bills,
            )
        }

        val billsOnly = buildHorizon(includeIncome = false)
        val withIncome = buildHorizon(includeIncome = true)
        return PassbookForwardCashflowSummary(
            startingLiquidBalancePaise = startingLiquidPaise,
            inferredMonthlyIncomePaise = 3_000_000L,
            inferredIncomeMonthCount = 3,
            billsOnlyByHorizon = PassbookForecastHorizon.entries.associateWith { billsOnly.copy(horizon = it) },
            withIncomeByHorizon = PassbookForecastHorizon.entries.associateWith { withIncome.copy(horizon = it) },
        )
    }
}
