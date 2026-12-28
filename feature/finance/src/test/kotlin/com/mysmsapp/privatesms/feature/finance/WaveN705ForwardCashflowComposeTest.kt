package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN705ForwardCashflowComposeTest {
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

    private fun sampleForecastSummary(
        startingLiquidPaise: Long = 2_000_000L,
        bills30Paise: Long = 500_000L,
        bills60Paise: Long = 1_500_000L,
        bills90Paise: Long = 2_500_000L,
        monthlyIncomePaise: Long = 3_000_000L,
    ): PassbookForwardCashflowSummary {
        fun horizon(
            h: PassbookForecastHorizon,
            billsTotal: Long,
            includeIncome: Boolean,
        ): PassbookHorizonForecast {
            val incomeTotal = if (includeIncome) monthlyIncomePaise * h.monthSpanCount else 0L
            val net = incomeTotal - billsTotal
            val ending = startingLiquidPaise + net
            val points =
                (1..h.monthSpanCount).map { idx ->
                    val ym = YearMonth.of(2026, 11).plusMonths(idx.toLong())
                    val monthBills = billsTotal / h.monthSpanCount
                    val monthIncome = if (includeIncome) monthlyIncomePaise else 0L
                    val monthNet = monthIncome - monthBills
                    val runningEnd = startingLiquidPaise + (monthNet * idx)
                    PassbookForecastMonthPoint(
                        yearMonth = ym,
                        monthLabel = "${ym.month.name.take(3)} ${ym.year}",
                        projectedBillsPaise = monthBills,
                        projectedIncomePaise = monthIncome,
                        netCashflowPaise = monthNet,
                        endingLiquidBalancePaise = runningEnd,
                        billCount = 1,
                    )
                }
            return PassbookHorizonForecast(
                horizon = h,
                includeRecurringIncome = includeIncome,
                startingLiquidBalancePaise = startingLiquidPaise,
                totalProjectedBillsPaise = billsTotal,
                totalProjectedIncomePaise = incomeTotal,
                netCashflowPaise = net,
                endingLiquidBalancePaise = ending,
                billCount = h.monthSpanCount,
                monthlyPoints = points,
            )
        }

        return PassbookForwardCashflowSummary(
            startingLiquidBalancePaise = startingLiquidPaise,
            inferredMonthlyIncomePaise = monthlyIncomePaise,
            inferredIncomeMonthCount = if (monthlyIncomePaise > 0L) 3 else 0,
            billsOnlyByHorizon =
                mapOf(
                    PassbookForecastHorizon.DAYS_30 to horizon(PassbookForecastHorizon.DAYS_30, bills30Paise, false),
                    PassbookForecastHorizon.DAYS_60 to horizon(PassbookForecastHorizon.DAYS_60, bills60Paise, false),
                    PassbookForecastHorizon.DAYS_90 to horizon(PassbookForecastHorizon.DAYS_90, bills90Paise, false),
                ),
            withIncomeByHorizon =
                mapOf(
                    PassbookForecastHorizon.DAYS_30 to horizon(PassbookForecastHorizon.DAYS_30, bills30Paise, true),
                    PassbookForecastHorizon.DAYS_60 to horizon(PassbookForecastHorizon.DAYS_60, bills60Paise, true),
                    PassbookForecastHorizon.DAYS_90 to horizon(PassbookForecastHorizon.DAYS_90, bills90Paise, true),
                ),
        )
    }

    @Test
    fun `LiquidPositionSummaryCard renders 30d safe-to-spend shortfall warning and masks when hideBalances enabled`() {
        var hideBalances by mutableStateOf(false)
        val shortfallSummary =
            PassbookLiquidPositionSummary(
                totalLiquidBalancePaise = 1_000_000L,
                totalCardDuesPaise = 600_000L,
                netLiquidPositionPaise = 400_000L,
                reportingLiquidAccountCount = 1,
                totalLiquidAccountCount = 1,
                reportingCardDueCount = 1,
                oldestBalanceSmsTimestampMillis = null,
                upcoming30dObligationsPaise = 1_250_000L,
                upcoming30dObligationCount = 2,
                safeToSpend30dPaise = -250_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = shortfallSummary,
                    hideBalances = hideBalances,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_ROW).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_VALUE, useUnmergedTree = true)
            .assertTextContains("-₹2,500", substring = true)
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_SHORTFALL_BADGE, useUnmergedTree = true)
            .assertIsDisplayed()

        // Enabling hideBalances masks safe-to-spend and hides shortfall indicator
        hideBalances = true
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_VALUE, useUnmergedTree = true)
            .assertTextContains("••••", substring = true)
        composeRule
            .onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_SHORTFALL_BADGE, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun `LiquidPositionSummaryCard hides 30d safe-to-spend row when no liquid balance data exists`() {
        val cardDuesOnly =
            PassbookLiquidPositionSummary(
                totalLiquidBalancePaise = null,
                totalCardDuesPaise = 900_000L,
                netLiquidPositionPaise = null,
                reportingLiquidAccountCount = 0,
                totalLiquidAccountCount = 0,
                reportingCardDueCount = 1,
                oldestBalanceSmsTimestampMillis = null,
                upcoming30dObligationsPaise = 900_000L,
                upcoming30dObligationCount = 1,
                safeToSpend30dPaise = null,
            )

        composeRule.setContent {
            MySmsTheme {
                LiquidPositionSummaryCard(
                    summary = cardDuesOnly,
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookLiquidPositionTestTags.SAFE_TO_SPEND_ROW).assertDoesNotExist()
    }

    @Test
    fun `PassbookCashflowTrendCard switches History to Forecast, horizons 30d 90d, and income toggle`() {
        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = sampleTrendSummary(),
                    forecast = sampleForecastSummary(),
                    hideBalances = false,
                )
            }
        }
        composeRule.waitForIdle()

        // Starts in History mode
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_HISTORY).assertIsSelected()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowMonthRow("2026-11")).assertIsDisplayed()

        // Switch to Forecast mode -> defaults to 30d bills-only
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST).assertIsSelected()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_30D).assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_TOTAL, useUnmergedTree = true)
            .assertTextContains("₹5,000", substring = true)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_ENDING_BALANCE, useUnmergedTree = true)
            .assertTextContains("₹15,000", substring = true)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCOME_TOTAL, useUnmergedTree = true)
            .assertDoesNotExist()

        // Switch to 90d -> triggers shortfall (₹25,000 bills vs ₹20,000 liquid -> -₹5,000)
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_90D).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_HORIZON_90D).assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_ENDING_BALANCE, useUnmergedTree = true)
            .assertTextContains("-₹5,000", substring = true)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SHORTFALL_INDICATOR)
            .assertIsDisplayed()

        // Toggle Include recurring income -> clears shortfall and shows Est. income
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCLUDE_INCOME_TOGGLE).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCOME_TOTAL, useUnmergedTree = true)
            .assertTextContains("₹90,000", substring = true)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SHORTFALL_INDICATOR)
            .assertDoesNotExist()
    }

    @Test
    fun `PassbookCashflowTrendCard masks forecast amounts and exposes TalkBack descriptions under hideBalances`() {
        var hideBalances by mutableStateOf(false)
        val forecast = sampleForecastSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = forecast,
                    hideBalances = hideBalances,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                )
            }
        }
        composeRule.waitForIdle()

        val forecastChipCd =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue(forecastChipCd.contains("projection", ignoreCase = true))

        hideBalances = true
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_BILLS_TOTAL, useUnmergedTree = true)
            .assertTextContains("••••", substring = true)
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_ENDING_BALANCE, useUnmergedTree = true)
            .assertTextContains("••••", substring = true)
        composeRule.onAllNodesWithContentDescription("Progress", substring = true).assertCountEquals(0)
    }

    @Test
    fun `PassbookCashflowTrendCard renders empty forecast state when no bills are projected`() {
        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = PassbookForwardCashflowSummary.EMPTY,
                    hideBalances = false,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_EMPTY).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SUMMARY_STRIP).assertDoesNotExist()
    }

    private fun sampleOverdueForecastSummary(): PassbookForwardCashflowSummary {
        val decPoint =
            PassbookForecastMonthPoint(
                yearMonth = YearMonth.of(2026, 12),
                monthLabel = "Dec 2026",
                projectedBillsPaise = 500_000L,
                projectedIncomePaise = 0L,
                netCashflowPaise = -500_000L,
                endingLiquidBalancePaise = -500_000L,
                billCount = 1,
            )
        val horizon30 =
            PassbookHorizonForecast(
                horizon = PassbookForecastHorizon.DAYS_30,
                includeRecurringIncome = false,
                startingLiquidBalancePaise = 1_000_000L,
                totalProjectedBillsPaise = 1_500_000L,
                totalProjectedIncomePaise = 0L,
                netCashflowPaise = -1_500_000L,
                endingLiquidBalancePaise = -500_000L,
                billCount = 2,
                overdueBillsPaise = 1_000_000L,
                overdueBillCount = 1,
                monthlyPoints = listOf(decPoint),
            )
        return PassbookForwardCashflowSummary(
            startingLiquidBalancePaise = 1_000_000L,
            billsOnlyByHorizon = mapOf(PassbookForecastHorizon.DAYS_30 to horizon30),
            withIncomeByHorizon = mapOf(PassbookForecastHorizon.DAYS_30 to horizon30),
        )
    }

    @Test
    fun `CashflowForecastContent renders dedicated overdue row above monthly rows without past-month bars`() {
        var hideBalances by mutableStateOf(false)
        val forecast = sampleOverdueForecastSummary()

        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = forecast,
                    hideBalances = hideBalances,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                )
            }
        }
        composeRule.waitForIdle()

        val overdueNode =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_OVERDUE_ROW)
                .assertIsDisplayed()
        val decNode =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastMonthRow("2026-12"))
                .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.cashflowForecastMonthRow("2026-11"))
            .assertDoesNotExist()
        assertTrue(
            "Expected overdue row to appear above current-month row",
            overdueNode.fetchSemanticsNode().boundsInRoot.bottom <= decNode.fetchSemanticsNode().boundsInRoot.top + 1f,
        )
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SHORTFALL_INDICATOR)
            .assertIsDisplayed()
            .assertTextContains("Overdue and upcoming bills exceed liquid cash", substring = true)

        hideBalances = true
        composeRule.waitForIdle()
        val maskedOverdueNode =
            composeRule
                .onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_OVERDUE_ROW)
                .fetchSemanticsNode()
        val maskedOverdueCd =
            maskedOverdueNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        val maskedOverdueText =
            maskedOverdueNode.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(" ") { it.text }
                .orEmpty()
        assertTrue("Expected empty Text semantics on masked overdue row", maskedOverdueText.isEmpty())
        assertTrue("Expected masked TalkBack description to mention Amount hidden", maskedOverdueCd.contains("Amount hidden"))
        assertTrue("Expected zero bullet characters in TalkBack description", !maskedOverdueCd.contains('•'))
    }

    private fun sampleTrendSummary(): PassbookCashflowTrendSummary =
        PassbookCashflowTrendSummary(
            points =
                listOf(
                    PassbookMonthlyCashflowPoint(
                        yearMonth = YearMonth.of(2026, 11),
                        monthLabel = "Nov 2026",
                        incomePaise = 5_000_000L,
                        spendPaise = 2_000_000L,
                        netCashflowPaise = 3_000_000L,
                        incomeCount = 1,
                        spendCount = 2,
                        isSelectedMonth = true,
                    ),
                ),
        )
}
