package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookMaskedContainerSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cashflowForecastIncomeToggle_usesSpokenSubtitleWithoutBulletsWhenHiddenAndPlainTextWhenVisible() {
        val forecast = sampleForecastWithIncome()
        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    forecast = forecast,
                    hideBalances = true,
                    initialMode = PassbookCashflowDisplayMode.FORECAST,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        composeRule.waitForIdle()

        val toggle = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_FORECAST_INCLUDE_INCOME_TOGGLE)
        toggle.performScrollTo().performClick()
        composeRule.waitForIdle()

        val node =
            toggle
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
                .fetchSemanticsNode()
        assertNull(
            "Merged switch node must not leak visual mask Text alongside ContentDescription",
            node.config.getOrNull(SemanticsProperties.Text),
        )
        val cd =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected toggle title first in ContentDescription ($cd)", cd.startsWith("Include recurring income"))
        assertTrue("Spoken subtitle must include hidden amount label ($cd)", cd.contains("Amount hidden"))
        assertFalse("Spoken subtitle must not leak mask glyphs ($cd)", cd.contains('•'))
    }

    @Test
    fun accountCardsAndWalletStrip_clearChildMaskGlyphsWhilePreservingButtonRoleSelectionClickAndBillDue() {
        val accounts = sampleAccounts()
        val billDue = sampleBillDue()
        var clickedAccountId: String? = null
        var openedReminderId: String? = null

        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = accounts,
                    selectedAccountId = "card-1",
                    hideBalances = true,
                    onToggleAccountFilter = { clickedAccountId = it },
                    cardBillDueByAccountId = mapOf("card-1" to billDue),
                    referenceTimeMillis = 1_764_500_000_000L,
                    onOpenBillReminder = { openedReminderId = it },
                    onOpenManageAccounts = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertClearedSelectableButtonCard(tag = "account_card_bank-1", expectedSelected = false, expectHidden = true)
        assertClearedSelectableButtonCard(tag = "account_card_card-1", expectedSelected = true, expectHidden = true)
        assertClearedSelectableButtonCard(tag = "account_card_wallet-1", expectedSelected = false, expectHidden = true)

        // Child tags under clearAndSetSemantics remain queryable via useUnmergedTree = true
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardTotalLimit("card-1"), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardUtilization("card-1"), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.cardBillingCycle("card-1"), useUnmergedTree = true)
            .assertIsDisplayed()

        // Card click still works and CardBillDueSection remains independently focusable & clickable
        composeRule.onNodeWithTag("account_card_bank-1").performClick()
        assertEquals("bank-1", clickedAccountId)
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.cardViewBillButton("card-1")).assertIsDisplayed().performClick()
        assertEquals("rem-1", openedReminderId)
    }

    @Test
    fun accountCardsAndWalletStrip_visibleMode_exposesSingleContentDescriptionWithoutDuplicateMergedText() {
        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = sampleAccounts(),
                    selectedAccountId = "bank-1",
                    hideBalances = false,
                    onToggleAccountFilter = {},
                    referenceTimeMillis = 1_764_500_000_000L,
                    onOpenManageAccounts = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertClearedSelectableButtonCard(tag = "account_card_bank-1", expectedSelected = true, expectHidden = false)
        assertClearedSelectableButtonCard(tag = "account_card_card-1", expectedSelected = false, expectHidden = false)
        assertClearedSelectableButtonCard(tag = "account_card_wallet-1", expectedSelected = false, expectHidden = false)
    }

    @Test
    fun recurringCommitmentRow_clearsChildMaskGlyphsPreservesRoleSelectedClickAndIndependentManageButton() {
        val summary = sampleRecurringSummary()
        var clickedItem: PassbookRecurringBillItem? = null
        var managedItem: PassbookRecurringBillItem? = null

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = true,
                        selectedRecurringMerchantKey = "netflix",
                        onSelectRecurringBill = { clickedItem = it },
                        onManageRecurringCommitment = { managedItem = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val rowTag = PassbookAnalyticsTestTags.recurringBillRow(0)
        composeRule.onNodeWithTag(rowTag).performScrollTo().assertIsSelected()
        assertClearedSelectableButtonCard(tag = rowTag, expectedSelected = true, expectHidden = true)

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillPriceChangeBadge("netflix"), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag(rowTag).performClick()
        assertEquals("netflix", clickedItem?.merchantKey)
        assertNull(managedItem)

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringBillManageButton("netflix"))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals("netflix", managedItem?.merchantKey)
    }

    private fun assertClearedSelectableButtonCard(
        tag: String,
        expectedSelected: Boolean,
        expectHidden: Boolean,
    ): SemanticsNode {
        val node =
            composeRule
                .onNodeWithTag(tag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, expectedSelected))
                .fetchSemanticsNode()
        assertNotNull("Expected OnClick semantics action on $tag", node.config.getOrNull(SemanticsActions.OnClick))
        assertNull(
            "Merged node $tag must not duplicate visual Text alongside ContentDescription",
            node.config.getOrNull(SemanticsProperties.Text),
        )
        val cdList = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals("Expected single ContentDescription on $tag: $cdList", 1, cdList.size)
        val cd = cdList.first()
        assertFalse("ContentDescription on $tag must not leak mask glyphs: $cd", cd.contains('•'))
        if (expectHidden) {
            assertTrue("Expected hidden amount copy in $tag CD: $cd", cd.contains("Amount hidden"))
        }
        assertEquals("Cleared container $tag should have no merged children", 0, node.children.size)
        return node
    }

    private fun sampleForecastWithIncome(): PassbookForwardCashflowSummary {
        val monthPoint =
            PassbookForecastMonthPoint(
                yearMonth = YearMonth.of(2026, 12),
                monthLabel = "Dec 2026",
                projectedBillsPaise = 500_000L,
                projectedIncomePaise = 3_000_000L,
                netCashflowPaise = 2_500_000L,
                endingLiquidBalancePaise = 4_500_000L,
                billCount = 1,
            )
        val horizon =
            PassbookHorizonForecast(
                horizon = PassbookForecastHorizon.DAYS_30,
                includeRecurringIncome = true,
                startingLiquidBalancePaise = 2_000_000L,
                totalProjectedBillsPaise = 500_000L,
                totalProjectedIncomePaise = 3_000_000L,
                netCashflowPaise = 2_500_000L,
                endingLiquidBalancePaise = 4_500_000L,
                billCount = 1,
                monthlyPoints = listOf(monthPoint),
            )
        return PassbookForwardCashflowSummary(
            startingLiquidBalancePaise = 2_000_000L,
            inferredMonthlyIncomePaise = 3_000_000L,
            billsOnlyByHorizon =
                PassbookForecastHorizon.entries.associateWith {
                    horizon.copy(
                        horizon = it,
                        includeRecurringIncome = false,
                    )
                },
            withIncomeByHorizon = PassbookForecastHorizon.entries.associateWith { horizon.copy(horizon = it) },
        )
    }

    private fun sampleAccounts(): List<FinancialAccountRef> =
        listOf(
            FinancialAccountRef(
                accountId = "bank-1",
                institution = "HDFC Bank",
                displayName = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 250_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1_764_500_000_000L,
                lastSmsId = "SMS-B1",
            ),
            FinancialAccountRef(
                accountId = "card-1",
                institution = "ICICI Bank",
                displayName = "ICICI Bank",
                accountKind = AccountKind.CREDIT_CARD,
                last4 = "9876",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 12_000_000L,
                totalCreditLimitPaise = 15_000_000L,
                billingCycleDay = 15,
                cycleTotalSpendPaise = 3_000_000L,
                lastSmsTimestampMillis = 1_764_500_000_000L,
                lastSmsId = "SMS-C1",
            ),
            FinancialAccountRef(
                accountId = "wallet-1",
                institution = "Amazon Pay",
                displayName = "Amazon Pay",
                accountKind = AccountKind.WALLET,
                last4 = "0000",
                reportedBalancePaise = 75_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1_764_500_000_000L,
                lastSmsId = "SMS-W1",
            ),
        )

    private fun sampleBillDue(): CardBillDueSummary =
        CardBillDueSummary(
            accountId = "card-1",
            reminderId = "rem-1",
            totalDuePaise = 200_000L,
            minimumDuePaise = 10_000L,
            dueEpochMillis = 1_764_800_000_000L,
            providerName = "ICICI Bank",
            maskedLast4 = "9876",
        )

    private fun sampleRecurringSummary(): PassbookRecurringBillsSummary {
        val item =
            PassbookRecurringBillItem(
                merchantKey = "netflix",
                merchantDisplayName = "Netflix",
                amountPaise = 64_900L,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
                status = PassbookRecurringBillStatus.UPCOMING,
                dateEpochMillis =
                    LocalDate
                        .of(2026, 12, 10)
                        .atStartOfDay(ZoneOffset.UTC)
                        .toInstant()
                        .toEpochMilli(),
                accountLast4 = "1234",
                commitmentKind = PassbookCommitmentKind.SUBSCRIPTION,
                cadence = PassbookRecurringCadence.MONTHLY,
                monthlyEquivalentPaise = 64_900L,
                annualizedPaise = 778_800L,
                priceChange =
                    PassbookRecurringPriceChange(
                        previousAmountPaise = 49_900L,
                        latestAmountPaise = 64_900L,
                        deltaPaise = 15_000L,
                        deltaPercent = 30,
                    ),
            )
        return PassbookRecurringBillsSummary(
            items = listOf(item),
            totalMonthlyPaise = 64_900L,
            totalAnnualizedPaise = 778_800L,
            upcomingCount = 1,
            paidCount = 0,
            activeCount = 1,
            groupedSections =
                listOf(
                    PassbookRecurringCommitmentGroup(
                        kind = PassbookCommitmentKind.SUBSCRIPTION,
                        items = listOf(item),
                        activeMonthlyPaise = 64_900L,
                        activeAnnualizedPaise = 778_800L,
                    ),
                ),
        )
    }
}
