package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookDisclosureStateSemanticsTest {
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
    fun recurringBillsExpandToggle_exposesDisclosureStateTransitions() {
        val summary = sampleRecurringSummary(itemCount = 10)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(
                        summary = summary,
                        hideBalances = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertDisclosureToggleTransitions(
            toggleTag = PassbookAnalyticsTestTags.RECURRING_BILLS_EXPAND_TOGGLE,
            assertCollapsedContent = {
                composeRule.onNodeWithText("Merchant 10", useUnmergedTree = true).assertDoesNotExist()
            },
            assertExpandedContent = {
                composeRule
                    .onNodeWithText("Merchant 10", useUnmergedTree = true)
                    .performScrollTo()
                    .assertIsDisplayed()
            },
        )
    }

    @Test
    fun manualRefundPickerToggle_exposesDisclosureStateTransitions() {
        val refund =
            sampleTransaction(
                id = "refund-disclosure-1",
                sourceSmsId = "sms-refund-disclosure-1",
                occurredAtEpochMillis = 1_765_000_000_000L,
                direction = TransactionDirection.CREDIT,
            )
        val debit =
            sampleTransaction(
                id = "debit-disclosure-1",
                sourceSmsId = "sms-debit-disclosure-1",
                occurredAtEpochMillis = 1_764_900_000_000L,
                direction = TransactionDirection.DEBIT,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRefundLinkingSection(
                        transaction = refund,
                        allTransactions = listOf(refund, debit),
                        refundLinks = emptyList(),
                        annotation = null,
                        isEffectivelyMasked = false,
                        onLinkRefund = { _, _, _ -> },
                        onUnlinkRefund = { _, _ -> },
                        onOpenPairedTransaction = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertDisclosureToggleTransitions(
            toggleTag = PassbookRefundLinkingTestTags.MANUAL_PICKER_TOGGLE,
            assertCollapsedContent = {
                composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_SEARCH).assertDoesNotExist()
            },
            assertExpandedContent = {
                composeRule
                    .onNodeWithTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_SEARCH)
                    .performScrollTo()
                    .assertIsDisplayed()
            },
        )
    }

    @Test
    fun contributionHistoryToggle_exposesDisclosureStateTransitions() {
        val progress = sampleSavingsGoalProgress(contributionCount = 18)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                PassbookSavingsGoalContributionSheet(
                    progress = progress,
                    hideBalances = false,
                    onDismiss = {},
                    onLogContribution = { _, _, _ -> },
                    onDeleteContribution = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertDisclosureToggleTransitions(
            toggleTag = PassbookSavingsGoalsTestTags.CONTRIBUTION_HISTORY_TOGGLE,
            roleSubtreeTag = PassbookSavingsGoalsTestTags.CONTRIBUTION_HISTORY_TOGGLE,
            assertCollapsedContent = {
                composeRule
                    .onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c-16"))
                    .assertDoesNotExist()
            },
            assertExpandedContent = {
                composeRule
                    .onNodeWithTag(PassbookSavingsGoalsTestTags.deleteContributionButton("c-16"))
                    .performScrollTo()
                    .assertIsDisplayed()
            },
        )
    }

    @Test
    fun categoryBreakdownExpandAllToggle_exposesDisclosureStateTransitionsAndDefaultsCollapsed() {
        val items = sampleCategoryBreakdownItems()
        val foodTag = PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)
        val shoppingTag = PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.SHOPPING)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategorySpendBreakdownCard(
                        items = items,
                        hideBalances = false,
                        onSelectCategory = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertDisclosureToggleTransitions(
            toggleTag = PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_EXPAND_ALL_TOGGLE,
            assertCollapsedContent = {
                composeRule.onNodeWithTag(foodTag).assertDoesNotExist()
                composeRule.onNodeWithTag(shoppingTag).assertDoesNotExist()
            },
            assertExpandedContent = {
                composeRule.onNodeWithTag(foodTag).performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag(shoppingTag).performScrollTo().assertIsDisplayed()
            },
        )
    }

    @Test
    fun categoryBreakdown_keepsSelectedCategoryGroupExpandedByDefault() {
        val items = sampleCategoryBreakdownItems()
        val selectedKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val foodTag = PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)
        val shoppingTag = PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.SHOPPING)

        composeRule.setContent {
            MySmsTheme(darkTheme = false, dynamicColor = false) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookCategorySpendBreakdownCard(
                        items = items,
                        hideBalances = false,
                        selectedCategoryKey = selectedKey,
                        onSelectCategory = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(foodTag).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(shoppingTag).assertDoesNotExist()
    }

    private fun sampleCategoryBreakdownItems(): List<PassbookCategorySpendBreakdownItem> =
        listOf(
            PassbookCategorySpendBreakdownItem(
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                categoryLabel = "Food & Dining",
                amountPaise = 200_000L,
                shareFraction = 0.6f,
                sharePercent = 60,
                transactionCount = 4,
            ),
            PassbookCategorySpendBreakdownItem(
                category = PassbookExpenseCategory.SHOPPING,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                categoryLabel = "Shopping",
                amountPaise = 133_000L,
                shareFraction = 0.4f,
                sharePercent = 40,
                transactionCount = 2,
            ),
        )

    private fun assertDisclosureToggleTransitions(
        toggleTag: String,
        assertCollapsedContent: () -> Unit,
        assertExpandedContent: () -> Unit,
        roleSubtreeTag: String? = null,
    ) {
        assertSemanticsInvariants(roleSubtreeTag = roleSubtreeTag)

        val toggle = composeRule.onNodeWithTag(toggleTag)
        toggle.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        assertCollapsedContent()

        toggle.performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants(roleSubtreeTag = roleSubtreeTag)

        assertEquals(
            "Expanded",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        assertExpandedContent()

        toggle.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants(roleSubtreeTag = roleSubtreeTag)

        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        assertCollapsedContent()
    }

    private fun sampleSavingsGoalProgress(contributionCount: Int): PassbookSavingsGoalProgress {
        val utc = ZoneOffset.UTC
        val now =
            LocalDate
                .of(2026, 1, 1)
                .atStartOfDay(utc)
                .toInstant()
                .toEpochMilli()
        val goal =
            PassbookSavingsGoal(
                goalId = "g-disclosure",
                name = "Emergency Fund",
                targetAmountPaise = 5_000_000L,
                createdAtEpochMillis = now,
            )
        val contributions =
            (1..contributionCount).map { index ->
                PassbookSavingsGoalContribution(
                    contributionId = "c-$index",
                    goalId = "g-disclosure",
                    amountPaise = 10_000L,
                    note = "Deposit $index",
                    occurredAtEpochMillis = now + (contributionCount + 1 - index) * 86_400_000L,
                )
            }
        return PassbookSavingsGoalCalculator.evaluateAll(listOf(goal), contributions, now, utc).single()
    }

    private fun assertSemanticsInvariants(roleSubtreeTag: String? = null) {
        composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
            if (roleSubtreeTag == null) {
                root.assertClickableNodesHaveRole()
            }
        }
        if (roleSubtreeTag != null) {
            composeRule.onNodeWithTag(roleSubtreeTag).fetchSemanticsNode().assertClickableNodesHaveRole()
        }
        composeRule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { root ->
            root.assertNoNestedInteractiveNodes()
        }
    }

    private fun sampleRecurringSummary(itemCount: Int): PassbookRecurringBillsSummary {
        val items =
            (1..itemCount).map { idx ->
                PassbookRecurringBillItem(
                    merchantKey = "merchant-$idx",
                    merchantDisplayName = "Merchant $idx",
                    amountPaise = 100_000L * idx,
                    category = PassbookExpenseCategory.BILLS_AND_UTILITIES,
                    status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
                    dateEpochMillis =
                        LocalDate
                            .of(2026, 11, idx)
                            .atStartOfDay(ZoneOffset.UTC)
                            .toInstant()
                            .toEpochMilli(),
                    accountLast4 = "4321",
                    cadence = PassbookRecurringCadence.MONTHLY,
                    commitmentKind = PassbookCommitmentKind.BILL,
                    projectedNextDebitEpochMillis =
                        LocalDate
                            .of(2026, 12, idx)
                            .atStartOfDay(ZoneOffset.UTC)
                            .toInstant()
                            .toEpochMilli(),
                )
            }
        return PassbookRecurringBillsSummary(
            items = items,
            totalMonthlyPaise = items.sumOf { it.monthlyEquivalentPaise },
            totalAnnualizedPaise = items.sumOf { it.annualizedPaise },
            groupedSections = PassbookRecurringCommitmentsEngine.groupItems(items),
        )
    }

    private fun sampleTransaction(
        id: String,
        sourceSmsId: String,
        occurredAtEpochMillis: Long,
        direction: TransactionDirection,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = sourceSmsId,
            accountId = "acct-hdfc-1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = 45_000L,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.UPI,
            direction = direction,
        )
}
