package com.mysmsapp.privatesms.feature.finance

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookBudgetPaceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val indiaZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun epochAtIndiaNoon(date: LocalDate): Long =
        date
            .atTime(12, 0)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun computeSummary_midMonthOnTrackAndAheadOfPace_calculatesAllowanceAndProjection() {
        val nowMillis = epochAtIndiaNoon(LocalDate.of(2026, 4, 15))
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "2026-04",
                    limitPaise = 300_000L,
                ),
                PassbookBudgetConfig(
                    scopeKey = foodKey.rawKey,
                    yearMonth = "2026-04",
                    limitPaise = 100_000L,
                ),
            )
        val summary =
            PassbookBudgetCalculator.computeSummaryByCategoryKey(
                activeYearMonth = "2026-04",
                netSpendPaise = 120_000L,
                categoryTotalsByKeyPaise = mapOf(foodKey to 80_000L),
                budgets = budgets,
                nowEpochMillis = nowMillis,
                financialMonthStartDay = 1,
                zoneId = indiaZone,
            )

        val overall = summary.overallProgress
        assertNotNull(overall)
        assertEquals(15, overall?.elapsedDays)
        assertEquals(30, overall?.totalCycleDays)
        assertEquals(16, overall?.remainingDays)
        assertEquals(0.5f, overall?.elapsedCycleFraction ?: 0f, 0.01f)
        assertEquals(11_250L, overall?.dailySafeToSpendPaise)
        assertEquals(240_000L, overall?.projectedMonthEndSpendPaise)
        assertFalse(overall?.isPacingAhead == true)

        val food = summary.categoryProgresses.single()
        assertTrue(food.isPacingAhead)
        assertEquals(160_000L, food.projectedMonthEndSpendPaise)
    }

    @Test
    fun computeSummary_overspentAndCustomStartDayAndPastFutureCycles() {
        val customNow = epochAtIndiaNoon(LocalDate.of(2026, 4, 24))
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "2026-04",
                    limitPaise = 100_000L,
                ),
            )
        val overspent =
            PassbookBudgetCalculator
                .computeSummaryByCategoryKey(
                    activeYearMonth = "2026-04",
                    netSpendPaise = 150_000L,
                    categoryTotalsByKeyPaise = emptyMap(),
                    budgets = budgets,
                    nowEpochMillis = customNow,
                    financialMonthStartDay = 20,
                    zoneId = indiaZone,
                ).overallProgress

        assertNotNull(overspent)
        assertEquals(5, overspent?.elapsedDays)
        assertEquals(0L, overspent?.dailySafeToSpendPaise)
        assertTrue(overspent?.isPacingAhead == true)

        val pastCycle =
            PassbookBudgetCalculator
                .computeSummaryByCategoryKey(
                    activeYearMonth = "2026-03",
                    netSpendPaise = 50_000L,
                    categoryTotalsByKeyPaise = emptyMap(),
                    budgets =
                        listOf(
                            PassbookBudgetConfig(
                                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                                yearMonth = "2026-03",
                                limitPaise = 100_000L,
                            ),
                        ),
                    nowEpochMillis = customNow,
                    financialMonthStartDay = 1,
                    zoneId = indiaZone,
                ).overallProgress
        assertNull(pastCycle?.elapsedCycleFraction)
        assertNull(pastCycle?.dailySafeToSpendPaise)
        assertNull(pastCycle?.projectedMonthEndSpendPaise)
    }

    @Test
    fun budgetHeroStrip_rendersPaceMarkerAndLine_andMasksUnderHideBalances() {
        val progress =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-04",
                isMonthOverride = false,
                category = null,
                limitPaise = 300_000L,
                spentPaise = 180_000L,
                remainingPaise = 120_000L,
                overspentPaise = 0L,
                utilizationRatio = 0.6f,
                utilizationPercent = 60,
                alertLevel = BudgetAlertLevel.NORMAL,
                isAlertDismissed = false,
                elapsedCycleFraction = 0.5f,
                elapsedDays = 15,
                totalCycleDays = 30,
                remainingDays = 16,
                dailySafeToSpendPaise = 7_500L,
                projectedMonthEndSpendPaise = 360_000L,
                isPacingAhead = true,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetHeroStrip(
                    overallProgress = progress,
                    hasAnyBudget = true,
                    monthLabel = "Apr 2026",
                    hideBalances = false,
                    onOpenBudgetEditor = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_MARKER, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_LINE, useUnmergedTree = true)
            .assertIsDisplayed()
        val progressCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue(progressCd.contains("Projected"))
    }

    @Test
    fun budgetHeroStrip_whenHideBalancesTrue_omitsPaceMarkerAndMasksAmountsInTalkBack() {
        val progress =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-04",
                isMonthOverride = false,
                category = null,
                limitPaise = 300_000L,
                spentPaise = 180_000L,
                remainingPaise = 120_000L,
                overspentPaise = 0L,
                utilizationRatio = 0.6f,
                utilizationPercent = 60,
                alertLevel = BudgetAlertLevel.NORMAL,
                isAlertDismissed = false,
                elapsedCycleFraction = 0.5f,
                elapsedDays = 15,
                totalCycleDays = 30,
                remainingDays = 16,
                dailySafeToSpendPaise = 7_500L,
                projectedMonthEndSpendPaise = 360_000L,
                isPacingAhead = true,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetHeroStrip(
                    overallProgress = progress,
                    hasAnyBudget = true,
                    monthLabel = "Apr 2026",
                    hideBalances = true,
                    onOpenBudgetEditor = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_MARKER, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_LINE, useUnmergedTree = true)
            .assertDoesNotExist()
        val progressCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertFalse(progressCd.contains("75"))
        assertFalse(progressCd.contains("3,600"))
    }

    @Test
    @Suppress("LongMethod")
    fun resolvePaceMarkerColors_isOpaqueAndMeetsWcag3To1AcrossAllThemesAndStates() {
        val schemes = linkedMapOf<ThemePreference, ColorScheme>()
        composeRule.setContent {
            for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
                MySmsTheme(themePreference = preference) {
                    schemes[preference] = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()

        for ((preference, scheme) in schemes) {
            val indicatorColors =
                listOf(
                    "primary" to scheme.primary,
                    "tertiary" to scheme.tertiary,
                    "error" to scheme.error,
                )
            for ((tokenName, indicatorColor) in indicatorColors) {
                val filledColors =
                    resolvePaceMarkerColors(
                        colorScheme = scheme,
                        indicatorColor = indicatorColor,
                        clampedFraction = 0.4f,
                        clampedProgress = 0.6f,
                    )
                assertEquals(
                    "Expected opaque stroke on filled $tokenName in $preference",
                    1f,
                    filledColors.strokeColor.alpha,
                    0.001f,
                )
                assertEquals(
                    "Expected opaque halo on filled $tokenName in $preference",
                    1f,
                    filledColors.haloColor.alpha,
                    0.001f,
                )
                val filledRatio = contrastRatio(filledColors.strokeColor, indicatorColor)
                assertTrue(
                    "Expected pace marker >= 3.0:1 on filled $tokenName in $preference, got $filledRatio",
                    filledRatio >= 3.0,
                )
                val haloVsStrokeRatio = contrastRatio(filledColors.haloColor, filledColors.strokeColor)
                assertTrue(
                    "Expected halo vs stroke >= 3.0:1 on filled $tokenName in $preference, got $haloVsStrokeRatio",
                    haloVsStrokeRatio >= 3.0,
                )
            }

            val unfilledColors =
                resolvePaceMarkerColors(
                    colorScheme = scheme,
                    indicatorColor = scheme.primary,
                    clampedFraction = 0.8f,
                    clampedProgress = 0.4f,
                )
            assertEquals(
                "Expected opaque stroke on unfilled track in $preference",
                1f,
                unfilledColors.strokeColor.alpha,
                0.001f,
            )
            val unfilledRatio = contrastRatio(unfilledColors.strokeColor, scheme.surfaceContainerHigh)
            assertTrue(
                "Expected pace marker >= 3.0:1 on unfilled surfaceContainerHigh in $preference, got $unfilledRatio",
                unfilledRatio >= 3.0,
            )
        }
    }

    @Test
    @Suppress("LongMethod")
    fun paceLineVisualText_showsExplicitAheadOfPaceStatusForOverallAndCategoryBudgets() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val overallAhead =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-04",
                isMonthOverride = false,
                category = null,
                limitPaise = 300_000L,
                spentPaise = 200_000L,
                remainingPaise = 100_000L,
                overspentPaise = 0L,
                utilizationRatio = 0.67f,
                utilizationPercent = 67,
                alertLevel = BudgetAlertLevel.NORMAL,
                isAlertDismissed = false,
                elapsedCycleFraction = 0.5f,
                elapsedDays = 15,
                totalCycleDays = 30,
                remainingDays = 16,
                dailySafeToSpendPaise = 6_250L,
                projectedMonthEndSpendPaise = 400_000L,
                isPacingAhead = true,
            )
        val categoryAhead =
            overallAhead.copy(
                scopeKey = foodKey.rawKey,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                isPacingAhead = true,
            )
        val categoryOnTrack =
            overallAhead.copy(
                scopeKey = PassbookCategoryKey.of(PassbookExpenseCategory.BILLS_AND_UTILITIES).rawKey,
                category = PassbookExpenseCategory.BILLS_AND_UTILITIES,
                isPacingAhead = false,
            )

        composeRule.setContent {
            MySmsTheme {
                androidx.compose.foundation.layout.Column {
                    PassbookBudgetHeroStrip(
                        overallProgress = overallAhead,
                        hasAnyBudget = true,
                        monthLabel = "Apr 2026",
                        hideBalances = false,
                        onOpenBudgetEditor = {},
                    )
                    PassbookCategoryBudgetsCard(
                        categoryProgresses = listOf(categoryAhead, categoryOnTrack),
                        hideBalances = false,
                        onEditCategoryBudget = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_LINE, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Ahead of pace", substring = true)

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.paceLine(categoryAhead.scopeKey), useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Ahead of pace", substring = true)

        val onTrackText =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.paceLine(categoryOnTrack.scopeKey), useUnmergedTree = true)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .joinToString(" ") { it.text }
        assertTrue("On-track pace line should show On pace: $onTrackText", onTrackText.contains("On pace"))
        assertTrue(onTrackText.contains("Day 15/30"))
        assertFalse("On-track pace line should not show Ahead of pace: $onTrackText", onTrackText.contains("Ahead of pace"))
    }

    @Test
    @Suppress("LongMethod")
    fun paceLine_whenBudgetExceeded_omitsZeroDailyAllowanceInVisualAndTalkBack() {
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val overallOverspent =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-04",
                isMonthOverride = false,
                category = null,
                limitPaise = 300_000L,
                spentPaise = 350_000L,
                remainingPaise = 0L,
                overspentPaise = 50_000L,
                utilizationRatio = 1.17f,
                utilizationPercent = 117,
                alertLevel = BudgetAlertLevel.EXCEEDED_100,
                isAlertDismissed = false,
                elapsedCycleFraction = 0.5f,
                elapsedDays = 15,
                totalCycleDays = 30,
                remainingDays = 16,
                dailySafeToSpendPaise = 0L,
                projectedMonthEndSpendPaise = 700_000L,
                isPacingAhead = true,
            )
        val categoryExactLimit =
            overallOverspent.copy(
                scopeKey = foodKey.rawKey,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                limitPaise = 100_000L,
                spentPaise = 100_000L,
                remainingPaise = 0L,
                overspentPaise = 0L,
                utilizationRatio = 1.0f,
                utilizationPercent = 100,
                projectedMonthEndSpendPaise = 200_000L,
                isPacingAhead = false,
            )

        composeRule.setContent {
            MySmsTheme {
                androidx.compose.foundation.layout.Column {
                    PassbookBudgetHeroStrip(
                        overallProgress = overallOverspent,
                        hasAnyBudget = true,
                        monthLabel = "Apr 2026",
                        hideBalances = false,
                        onOpenBudgetEditor = {},
                    )
                    PassbookCategoryBudgetsCard(
                        categoryProgresses = listOf(categoryExactLimit),
                        hideBalances = false,
                        onEditCategoryBudget = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val overallPaceText =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_LINE, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .joinToString(" ") { it.text }
        assertTrue("Expected Budget exceeded cue: $overallPaceText", overallPaceText.contains("Budget exceeded"))
        assertTrue(overallPaceText.contains("Day 15/30"))
        assertTrue(overallPaceText.contains("Est."))
        assertFalse("Exceeded budget must not show /day left: $overallPaceText", overallPaceText.contains("/day left"))

        val categoryPaceText =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.paceLine(categoryExactLimit.scopeKey), useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .joinToString(" ") { it.text }
        assertTrue("Expected Budget exceeded cue: $categoryPaceText", categoryPaceText.contains("Budget exceeded"))
        assertFalse("Zero-remaining budget must not show /day left: $categoryPaceText", categoryPaceText.contains("/day left"))

        val overallCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Expected budget exceeded in TalkBack: $overallCd", overallCd.contains("budget exceeded"))
        assertTrue("Expected Projected in TalkBack: $overallCd", overallCd.contains("Projected"))
        assertFalse("Exceeded TalkBack must not announce safe to spend: $overallCd", overallCd.contains("safe to spend"))

        val categoryCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Expected budget exceeded in category TalkBack: $categoryCd", categoryCd.contains("budget exceeded"))
        assertFalse("Exceeded category TalkBack must not announce safe to spend: $categoryCd", categoryCd.contains("safe to spend"))
    }

    @Test
    fun paceLine_whenBudgetExceededAndHideBalancesTrue_hidesVisualAndTalkBackPaceCopy() {
        val overallOverspent =
            PassbookBudgetProgress(
                scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                yearMonth = "2026-04",
                isMonthOverride = false,
                category = null,
                limitPaise = 300_000L,
                spentPaise = 350_000L,
                remainingPaise = 0L,
                overspentPaise = 50_000L,
                utilizationRatio = 1.17f,
                utilizationPercent = 117,
                alertLevel = BudgetAlertLevel.EXCEEDED_100,
                isAlertDismissed = false,
                elapsedCycleFraction = 0.5f,
                elapsedDays = 15,
                totalCycleDays = 30,
                remainingDays = 16,
                dailySafeToSpendPaise = 0L,
                projectedMonthEndSpendPaise = 700_000L,
                isPacingAhead = true,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetHeroStrip(
                    overallProgress = overallOverspent,
                    hasAnyBudget = true,
                    monthLabel = "Apr 2026",
                    hideBalances = true,
                    onOpenBudgetEditor = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_MARKER, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PACE_LINE, useUnmergedTree = true)
            .assertDoesNotExist()
        val overallCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertFalse(overallCd.contains("budget exceeded"))
        assertFalse(overallCd.contains("7,000"))
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val fg = if (foreground.alpha < 1f) foreground.compositeOver(background) else foreground
        val l1 = fg.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
