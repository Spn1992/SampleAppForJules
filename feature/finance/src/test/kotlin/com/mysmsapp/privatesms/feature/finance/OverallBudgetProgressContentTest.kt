package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OverallBudgetProgressContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleProgress(isMonthOverride: Boolean = false): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = "OVERALL",
            yearMonth = "2026-11",
            isMonthOverride = isMonthOverride,
            category = null,
            limitPaise = 250_000L,
            spentPaise = 180_000L,
            remainingPaise = 70_000L,
            overspentPaise = 0L,
            utilizationRatio = 0.72f,
            utilizationPercent = 72,
            alertLevel = BudgetAlertLevel.NORMAL,
            isAlertDismissed = false,
        )

    private fun exceededProgress(): PassbookBudgetProgress =
        sampleProgress(isMonthOverride = false).copy(
            limitPaise = 100_000L,
            spentPaise = 120_000L,
            remainingPaise = 0L,
            overspentPaise = 20_000L,
            utilizationRatio = 1.2f,
            utilizationPercent = 120,
            alertLevel = BudgetAlertLevel.EXCEEDED_100,
        )

    @Test
    fun heroStrip_monthOverrideHeaderAndRemainingStatus_rendersScopeTitleWithMonthBadge() {
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetHeroStrip(
                    overallProgress = sampleProgress(isMonthOverride = true),
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithText("Monthly budget · Nov 2026 only", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("72%", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹1,800 of ₹2,500 · ₹700 left", useUnmergedTree = true).assertIsDisplayed()

        val progressCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Monthly budget: 72 percent used, ₹1,800 spent of ₹2,500", progressCd)
    }

    @Test
    fun monthlyBudgetSummaryCard_monthOverrideHeader_rendersMonthBadgeWithoutRepeatingScopeTitle() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = sampleProgress(isMonthOverride = true),
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).assertIsDisplayed()
        composeRule.onNodeWithText("Nov 2026 only", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Monthly budget · Nov 2026 only", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("72%", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹1,800 of ₹2,500 · ₹700 left", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun monthlyBudgetSummaryCard_withoutMonthOverride_rightAlignsUtilizationPercent() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = sampleProgress(isMonthOverride = false),
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Nov 2026 only", useUnmergedTree = true).assertDoesNotExist()
        val progressBounds =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .getUnclippedBoundsInRoot()
        val percentBounds =
            composeRule
                .onNodeWithText("72%", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()

        val progressMidX = progressBounds.left + (progressBounds.right - progressBounds.left) / 2f
        assertTrue(
            "Expected utilization percent to be right-aligned (left=${percentBounds.left}, midX=$progressMidX)",
            percentBounds.left > progressMidX,
        )
    }

    @Test
    fun monthlyBudgetSummaryCard_withBlankMonthLabel_rightAlignsUtilizationPercent() {
        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = sampleProgress(isMonthOverride = true),
                    hasAnyBudget = true,
                    monthLabel = "   ",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                )
            }
        }
        composeRule.waitForIdle()

        val progressBounds =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .getUnclippedBoundsInRoot()
        val percentBounds =
            composeRule
                .onNodeWithText("72%", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()

        val progressMidX = progressBounds.left + (progressBounds.right - progressBounds.left) / 2f
        assertTrue(
            "Expected utilization percent to be right-aligned when monthLabel is blank (left=${percentBounds.left}, midX=$progressMidX)",
            percentBounds.left > progressMidX,
        )
    }

    @Test
    fun heroStrip_exceededStateAndPrivacyMasking_hidesUtilizationBarAndMasksVisualStatus() {
        val exceeded = exceededProgress()

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetHeroStrip(
                    overallProgress = exceeded,
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = true,
                    onOpenBudgetEditor = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Monthly budget", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Utilization hidden", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("120%", useUnmergedTree = true).assertDoesNotExist()
        composeRule
            .onNodeWithText("₹••••• of ₹••••• · Budget status hidden", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Over by", substring = true, useUnmergedTree = true).assertDoesNotExist()

        val progressNode = composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).fetchSemanticsNode()
        val cd =
            progressNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Monthly budget: utilization hidden, Amount hidden spent of Amount hidden", cd)
        assertFalse("TalkBack CD must not leak percentage: $cd", cd.contains("120") || cd.contains('%'))
        assertFalse("TalkBack CD must not contain bullets: $cd", cd.contains('•'))

        composeRule
            .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(1f, 0f..1f)), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun monthlyBudgetSummaryCard_exceededStateVisible_rendersOverspentStatusAndClampsProgress() {
        val exceeded = exceededProgress()

        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = exceeded,
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("120%", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹1,200 of ₹1,000 · Over by ₹200", useUnmergedTree = true).assertIsDisplayed()

        val progressNode = composeRule.onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS).fetchSemanticsNode()
        val cd =
            progressNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Monthly budget: 120 percent used, ₹1,200 spent of ₹1,000", cd)

        composeRule
            .onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(1f, 0f..1f)), useUnmergedTree = true)
            .assertExists()
    }
}
