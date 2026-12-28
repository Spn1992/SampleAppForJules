package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookRecurringFilterEmptyLiveRegionTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun sampleItem(
        merchantKey: String,
        merchantName: String,
        kind: PassbookCommitmentKind,
        category: PassbookExpenseCategory,
    ): PassbookRecurringBillItem =
        PassbookRecurringBillItem(
            merchantKey = merchantKey,
            merchantDisplayName = merchantName,
            amountPaise = 1_250_000L,
            category = category,
            status = PassbookRecurringBillStatus.PAID_THIS_MONTH,
            dateEpochMillis =
                LocalDate
                    .of(2026, 12, 5)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli(),
            accountLast4 = "4321",
            cadence = PassbookRecurringCadence.MONTHLY,
            commitmentKind = kind,
        )

    private fun buildMismatchedSummary(): PassbookRecurringBillsSummary {
        val subscriptionItem =
            sampleItem("netflix", "Netflix", PassbookCommitmentKind.SUBSCRIPTION, PassbookExpenseCategory.SUBSCRIPTIONS)
        val phantomEmiItem =
            sampleItem("hdfc-emi", "HDFC Home Loan", PassbookCommitmentKind.EMI, PassbookExpenseCategory.EMI_AND_LOANS)
        return PassbookRecurringBillsSummary(
            items = listOf(subscriptionItem),
            totalMonthlyPaise = subscriptionItem.monthlyEquivalentPaise,
            paidCount = 1,
            activeCount = 1,
            groupedSections =
                listOf(
                    PassbookRecurringCommitmentGroup(
                        kind = PassbookCommitmentKind.SUBSCRIPTION,
                        items = listOf(subscriptionItem),
                        activeMonthlyPaise = subscriptionItem.monthlyEquivalentPaise,
                        activeAnnualizedPaise = subscriptionItem.annualizedPaise,
                    ),
                    PassbookRecurringCommitmentGroup(
                        kind = PassbookCommitmentKind.EMI,
                        items = listOf(phantomEmiItem),
                        activeMonthlyPaise = phantomEmiItem.monthlyEquivalentPaise,
                        activeAnnualizedPaise = phantomEmiItem.annualizedPaise,
                    ),
                ),
        )
    }

    @Test
    fun recurringFilterEmptyState_exposesPoliteLiveRegionOnlyOnStatusTextAndLeavesButtonOutside() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val summary = buildMismatchedSummary()

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PassbookRecurringBillsCard(summary = summary, hideBalances = false)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.recurringGroupFilterChip(PassbookCommitmentKind.EMI))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.FILTER_EMPTY_STATE)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNodeWithText(app.getString(R.string.passbook_recurring_filter_empty))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))

        composeRule
            .onNodeWithTag(PassbookRecurringCommitmentsTestTags.FILTER_SHOW_ALL_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Netflix", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun initialStaticEmptySummary_doesNotDeclareLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                PassbookRecurringBillsCard(summary = PassbookRecurringBillsSummary(), hideBalances = false)
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_EMPTY)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }
}
