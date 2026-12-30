package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN789PassbookSemanticsPrimitivesTest {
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
    fun `recurring group filter row exposes selectableGroup and RadioButton roles`() {
        val emiItem =
            PassbookRecurringBillItem(
                merchantKey = "hdfc-emi",
                merchantDisplayName = "HDFC Home Loan",
                amountPaise = 1_500_000L,
                category = PassbookExpenseCategory.EMI_AND_LOANS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = epochOf(2026, 12, 5),
                accountLast4 = "4321",
                cadence = PassbookRecurringCadence.MONTHLY,
                commitmentKind = PassbookCommitmentKind.EMI,
            )
        val subItem =
            PassbookRecurringBillItem(
                merchantKey = "netflix",
                merchantDisplayName = "Netflix",
                amountPaise = 64_900L,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
                status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                dateEpochMillis = epochOf(2026, 12, 12),
                accountLast4 = "4321",
                cadence = PassbookRecurringCadence.MONTHLY,
                commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
            )
        val summary =
            PassbookRecurringBillsSummary(
                items = listOf(emiItem, subItem),
                totalMonthlyPaise = emiItem.monthlyEquivalentPaise + subItem.monthlyEquivalentPaise,
                paidCount = 1,
                upcomingCount = 1,
                activeCount = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(summary = summary, hideBalances = false)
                }
            }
        }
        composeRule.waitForIdle()

        val groupNode = composeRule.onNodeWithTag(PassbookRecurringCommitmentsTestTags.FILTER_GROUP).fetchSemanticsNode()
        assertNotNull(groupNode.config.getOrNull(SemanticsProperties.SelectableGroup))

        listOf(
            PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(null),
            PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(PassbookCommitmentKind.EMI),
            PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(PassbookCommitmentKind.SUBSCRIPTION),
        ).forEach { tag ->
            composeRule
                .onNodeWithTag(tag)
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }
    }

    @Test
    fun `cashflow history and forecast month rows announce rowCd once with zero progress live regions`() {
        val trend =
            PassbookCashflowTrendSummary(
                points =
                    listOf(
                        PassbookMonthlyCashflowPoint(
                            yearMonth = YearMonth.of(2026, 11),
                            monthLabel = "Nov 2026",
                            incomePaise = 5_000_000L,
                            spendPaise = 2_000_000L,
                            netCashflowPaise = 3_000_000L,
                            incomeCount = 2,
                            spendCount = 4,
                            isSelectedMonth = true,
                        ),
                    ),
                totalIncomePaise = 5_000_000L,
                totalSpendPaise = 2_000_000L,
                netCashflowPaise = 3_000_000L,
            )
        val forecast = sampleShortfallForecastSummary()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCashflowTrendCard(
                        trend = trend,
                        forecast = forecast,
                        hideBalances = false,
                        initialMode = PassbookCashflowDisplayMode.HISTORY,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertSingleRowCdAndNoLiveRegions(PassbookAnalyticsTestTags.cashflowMonthRow("2026-11"))

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST).performClick()
        composeRule.waitForIdle()

        assertSingleRowCdAndNoLiveRegions(PassbookAnalyticsTestTags.cashflowForecastMonthRow("2026-12"))
    }

    @Test
    fun `forecast empty state and shortfall warning expose polite live regions`() {
        var forecast by mutableStateOf(PassbookForwardCashflowSummary.EMPTY)

        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = forecast,
                    hideBalances = false,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                )
            }
        }
        composeRule.waitForIdle()

        val emptyNode = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_EMPTY).fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, emptyNode.config.getOrNull(SemanticsProperties.LiveRegion))

        forecast = sampleShortfallForecastSummary()
        composeRule.waitForIdle()

        val shortfallNode =
            composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_SHORTFALL_INDICATOR).fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, shortfallNode.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun `budget merchant zero-match search and empty IOU filter expose polite live regions`() {
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "December 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    initialMerchantKey = "swiggy",
                    knownMerchants =
                        listOf(
                            PassbookBudgetMerchantOption(
                                merchantKey = "swiggy",
                                displayName = "Swiggy",
                            ),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_SEARCH_INPUT)
            .performScrollTo()
            .performTextInput("zzznomatch")
        composeRule.waitForIdle()

        val noMatchNode =
            composeRule
                .onNodeWithText("No matching merchants in ledger", substring = true)
                .fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, noMatchNode.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun `empty IOU filter text exposes polite live region`() {
        val openEntry =
            PassbookIouEntry(
                iouId = "iou-open-1",
                counterpartyName = "Rahul Sharma",
                normalizedCounterpartyKey = "rahul sharma",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 100_000L,
                updatedAtEpochMillis = epochOf(2026, 12, 1),
            )
        val summary = PassbookIouCalculator.evaluateLedger(listOf(openEntry), emptyList())

        composeRule.setContent {
            MySmsTheme {
                PassbookIouLedgerCard(
                    summary = summary,
                    hideBalances = false,
                    onAddIouClick = {},
                    onOpenCounterparty = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookIouTestTags.FILTER_SETTLED).performClick()
        composeRule.waitForIdle()

        val emptyFilterNode =
            composeRule
                .onNodeWithText("No settled counterparties yet.", substring = false)
                .fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, emptyFilterNode.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun `settlement delete button names item context and respects hideBalances`() {
        var hideBalances by mutableStateOf(false)
        val entry =
            PassbookIouEntry(
                iouId = "iou-1",
                counterpartyName = "Rahul Sharma",
                normalizedCounterpartyKey = "rahul sharma",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 150_000L,
                updatedAtEpochMillis = epochOf(2026, 12, 1),
            )
        val settlement =
            PassbookIouSettlementLink("s-1", "iou-1", amountPaise = 50_000L, settledAtEpochMillis = epochOf(2026, 12, 2))
        val entrySummary =
            PassbookIouEntrySummary(entry, listOf(settlement), 150_000L, 50_000L, 100_000L, PassbookIouStatus.OPEN)

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = entrySummary,
                    candidateTransactions = emptyList(),
                    hideBalances = hideBalances,
                    onDismiss = {},
                    onRecordSettlement = { _, _, _, _ -> },
                    onDeleteSettlement = {},
                )
            }
        }
        composeRule.waitForIdle()

        val buttonTag = PassbookIouTestTags.deleteSettlementButton("s-1")
        composeRule.onNodeWithTag(buttonTag).performScrollTo().assertIsDisplayed()
        val unmaskedCd = contentDescriptionOf(buttonTag)
        assertTrue("Expected Rahul Sharma in settlement delete CD: $unmaskedCd", unmaskedCd.contains("Rahul Sharma"))
        assertTrue("Expected ₹500 in settlement delete CD: $unmaskedCd", unmaskedCd.contains("₹500"))

        hideBalances = true
        composeRule.waitForIdle()

        val maskedCd = contentDescriptionOf(buttonTag)
        assertTrue("Expected Amount hidden in masked settlement delete CD: $maskedCd", maskedCd.contains("Amount hidden"))
        assertTrue("Expected Rahul Sharma in masked settlement delete CD: $maskedCd", maskedCd.contains("Rahul Sharma"))
        assertFalse("Raw amount leaked in masked settlement delete CD: $maskedCd", maskedCd.contains("500"))
    }

    @Test
    fun `savings goal edit and contribution delete buttons name item context and respect hideBalances`() {
        var hideBalances by mutableStateOf(false)
        val goal =
            PassbookSavingsGoal(
                goalId = "g-1",
                name = "Emergency Fund",
                targetAmountPaise = 1_000_000L,
                createdAtEpochMillis = epochOf(2026, 12, 1),
                updatedAtEpochMillis = epochOf(2026, 12, 1),
            )
        val contribution =
            PassbookSavingsGoalContribution("c-1", "g-1", 250_000L, occurredAtEpochMillis = epochOf(2026, 12, 10))
        val progress =
            PassbookSavingsGoalCalculator
                .evaluateAll(listOf(goal), listOf(contribution), epochOf(2026, 12, 12), ZoneOffset.UTC)
                .single()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookSavingsGoalsCard(listOf(progress), hideBalances, {}, {}, {}, {})
                    PassbookSavingsGoalContributionSheet(progress, hideBalances, {}, { _, _, _ -> }, {})
                }
            }
        }
        composeRule.waitForIdle()

        val editCd = contentDescriptionOf(PassbookSavingsGoalsTestTags.editButton("g-1"))
        assertTrue("Expected goal name in edit button CD: $editCd", editCd.contains("Emergency Fund"))

        val contribTag = PassbookSavingsGoalsTestTags.deleteContributionButton("c-1")
        composeRule.onNodeWithTag(contribTag).performScrollTo()
        val unmaskedContribCd = contentDescriptionOf(contribTag)
        assertTrue("Expected ₹2,500 in contribution delete CD: $unmaskedContribCd", unmaskedContribCd.contains("₹2,500"))

        hideBalances = true
        composeRule.waitForIdle()

        val maskedContribCd = contentDescriptionOf(contribTag)
        assertTrue("Expected Amount hidden in masked contribution delete CD: $maskedContribCd", maskedContribCd.contains("Amount hidden"))
        assertFalse("Raw amount leaked in masked contribution delete CD: $maskedContribCd", maskedContribCd.contains("2,500"))
    }

    private fun contentDescriptionOf(tag: String): String =
        composeRule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(" ")
            .orEmpty()

    private fun assertSingleRowCdAndNoLiveRegions(rowTag: String) {
        val mergedNode = composeRule.onNodeWithTag(rowTag).fetchSemanticsNode()
        val descriptions = mergedNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected rowCd exactly once for $rowTag, got: $descriptions", 1, descriptions.size)
        assertNull("Row $rowTag must not set LiveRegion", mergedNode.config.getOrNull(SemanticsProperties.LiveRegion))

        fun collectSubtree(root: SemanticsNode): List<SemanticsNode> = listOf(root) + root.children.flatMap(::collectSubtree)

        val unmergedRow = composeRule.onNodeWithTag(rowTag, useUnmergedTree = true).fetchSemanticsNode()
        val liveRegionNodes = collectSubtree(unmergedRow).filter { it.config.getOrNull(SemanticsProperties.LiveRegion) != null }
        assertTrue("Expected zero LiveRegion nodes inside $rowTag, found ${liveRegionNodes.size}", liveRegionNodes.isEmpty())
    }

    private fun sampleShortfallForecastSummary(): PassbookForwardCashflowSummary {
        val decPoint =
            PassbookForecastMonthPoint(
                yearMonth = YearMonth.of(2026, 12),
                monthLabel = "Dec 2026",
                projectedBillsPaise = 2_500_000L,
                projectedIncomePaise = 0L,
                netCashflowPaise = -2_500_000L,
                endingLiquidBalancePaise = -500_000L,
                billCount = 2,
            )
        val horizon =
            PassbookHorizonForecast(
                horizon = PassbookForecastHorizon.DAYS_30,
                includeRecurringIncome = false,
                startingLiquidBalancePaise = 2_000_000L,
                totalProjectedBillsPaise = 2_500_000L,
                totalProjectedIncomePaise = 0L,
                netCashflowPaise = -2_500_000L,
                endingLiquidBalancePaise = -500_000L,
                billCount = 2,
                monthlyPoints = listOf(decPoint),
            )
        return PassbookForwardCashflowSummary(
            startingLiquidBalancePaise = 2_000_000L,
            billsOnlyByHorizon = PassbookForecastHorizon.entries.associateWith { horizon.copy(horizon = it) },
            withIncomeByHorizon = PassbookForecastHorizon.entries.associateWith { horizon.copy(horizon = it) },
        )
    }

    private fun epochOf(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atStartOfDay(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()
}
