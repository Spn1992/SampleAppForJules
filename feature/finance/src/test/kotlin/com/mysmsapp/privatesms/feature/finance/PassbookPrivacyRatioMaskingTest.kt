package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookPrivacyRatioMaskingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun collectSpokenBulletViolations(node: SemanticsNode): List<String> {
        val violations = mutableListOf<String>()
        val contentDescriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        val errorText = node.config.getOrNull(SemanticsProperties.Error)
        val texts =
            node.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }

        contentDescriptions.forEach { cd ->
            if (cd.contains('•')) {
                violations += "ContentDescription contains bullet: '$cd'"
            }
        }
        if (errorText != null && errorText.contains('•')) {
            violations += "Error semantics contains bullet: '$errorText'"
        }
        if (contentDescriptions.isEmpty()) {
            texts.forEach { text ->
                if (text.contains('•')) {
                    violations += "Unoverridden Text contains bullet: '$text'"
                }
            }
        }
        node.children.forEach { child ->
            violations += collectSpokenBulletViolations(child)
        }
        return violations
    }

    private fun collectPercentageLeaks(node: SemanticsNode): List<String> {
        val leaks = mutableListOf<String>()
        val contentDescriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        val texts =
            node.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }

        contentDescriptions.forEach { cd ->
            if (cd.contains('%') || cd.contains("percent", ignoreCase = true)) {
                leaks += "ContentDescription leaked percentage: '$cd'"
            }
        }
        texts.forEach { text ->
            if (text.contains('%') || text.contains("percent", ignoreCase = true)) {
                leaks += "Text leaked percentage: '$text'"
            }
        }
        node.children.forEach { child ->
            leaks += collectPercentageLeaks(child)
        }
        return leaks
    }

    private fun assertZeroSpokenBullets() {
        val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes()
        val violations = roots.flatMap { collectSpokenBulletViolations(it) }
        assertTrue(
            "Expected zero literal bullet characters in TalkBack semantics, found:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun assertZeroPercentageLeaks() {
        val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
        val leaks = roots.flatMap { collectPercentageLeaks(it) }
        assertTrue(
            "Expected zero leaked percentages when hideBalances is true, found:\n${leaks.joinToString("\n")}",
            leaks.isEmpty(),
        )
    }

    private fun assertZeroProgressBarSemantics() {
        val progressNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals(
            "Expected zero progress bar semantics when hideBalances is true",
            0,
            progressNodes.size,
        )
    }

    @Test
    fun privacyHelpers_neutralizeColorsAndMaskRatiosOnlyWhenHidden() {
        var maskedPercent = ""
        var visiblePercent = ""
        var maskedColor = Color.Unspecified
        var visibleColor = Color.Unspecified
        var expectedNeutral = Color.Unspecified
        var expectedError = Color.Unspecified

        composeRule.setContent {
            MySmsTheme {
                expectedNeutral = MaterialTheme.colorScheme.onSurfaceVariant
                expectedError = MaterialTheme.colorScheme.error
                maskedPercent = passbookMaskedPercentLabel(percent = 120, hideBalances = true)
                visiblePercent = passbookMaskedPercentLabel(percent = 120, hideBalances = false)
                maskedColor = passbookPrivacyStatusColor(hideBalances = true, visibleColor = expectedError)
                visibleColor = passbookPrivacyStatusColor(hideBalances = false, visibleColor = expectedError)
            }
        }
        composeRule.waitForIdle()

        assertEquals("Utilization hidden", maskedPercent)
        assertEquals("120%", visiblePercent)
        assertEquals(expectedNeutral, maskedColor)
        assertEquals(expectedError, visibleColor)
        assertEquals("₹•••••", passbookMaskedAmountWithShare("₹•••••", sharePercent = 75, hideBalances = true))
        assertEquals("₹1,500 (75%)", passbookMaskedAmountWithShare("₹1,500", sharePercent = 75, hideBalances = false))
    }

    @Suppress("LongMethod")
    @Test
    fun analyticsBreakdowns_hidePercentagesBarsAndPreserveSelectionWhenMasked() {
        var hideBalances by mutableStateOf(true)
        var selectedCategory: PassbookExpenseCategory? = null
        var selectedMerchant: String? = null
        var selectedTag: String? = null

        val categoryItem =
            PassbookCategorySpendBreakdownItem(
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                amountPaise = 150_000L,
                shareFraction = 0.75f,
                sharePercent = 75,
                transactionCount = 3,
            )
        val merchantItem =
            PassbookTopMerchantSpendItem(
                merchantKey = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 100_000L,
                shareFraction = 0.50f,
                sharePercent = 50,
                transactionCount = 2,
            )
        val tagItem =
            PassbookTagSpendBreakdownItem(
                tagKey = "trip",
                tagLabel = "trip",
                amountPaise = 80_000L,
                shareFraction = 0.40f,
                sharePercent = 40,
                transactionCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PassbookCategorySpendBreakdownCard(
                        items = listOf(categoryItem),
                        hideBalances = hideBalances,
                        onSelectCategory = { selectedCategory = it },
                    )
                    PassbookTopMerchantsCard(
                        items = listOf(merchantItem),
                        hideBalances = hideBalances,
                        onSelectMerchant = { selectedMerchant = it.merchantKey },
                    )
                    PassbookTagSpendBreakdownCard(
                        items = listOf(tagItem),
                        hideBalances = hideBalances,
                        onSelectTag = { selectedTag = it.tagKey },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupRow(PassbookDefaultCategoryGroups.ESSENTIALS_ID))
            .performClick()
        composeRule.waitForIdle()

        assertZeroPercentageLeaks()
        assertZeroProgressBarSemantics()
        assertZeroSpokenBullets()

        val categoryTag = PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)
        val merchantTag = PassbookAnalyticsTestTags.merchantRow(0)
        val tagRowTag = PassbookAnalyticsTestTags.tagRow("trip")

        val categoryCd =
            composeRule
                .onNodeWithTag(categoryTag)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Food & Dining: Amount hidden, 3 transactions", categoryCd)

        val merchantCd =
            composeRule
                .onNodeWithTag(merchantTag)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Swiggy: Amount hidden, 2 transactions", merchantCd)

        val tagCd =
            composeRule
                .onNodeWithTag(tagRowTag)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Tag trip: Amount hidden, 1 transactions", tagCd)

        // Verify >= 48dp touch height and working selection callbacks while masked
        listOf(categoryTag, merchantTag, tagRowTag).forEach { rowTag ->
            composeRule.onNodeWithTag(rowTag).assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag(rowTag).performClick()
        }
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, selectedCategory)
        assertEquals("swiggy", selectedMerchant)
        assertEquals("trip", selectedTag)

        // Switch to visible mode and confirm exact percentages, progress bars, and TalkBack descriptions return
        composeRule.runOnIdle { hideBalances = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("₹1,500 (75%)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹1,000 (50%)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹800 (40%)", useUnmergedTree = true).assertIsDisplayed()

        val visibleProgressBars =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        // 1 category group rollup + 1 category + 1 merchant + 1 tag
        assertEquals(4, visibleProgressBars.size)

        val visibleCategoryCd =
            composeRule
                .onNodeWithTag(categoryTag)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Food & Dining: ₹1,500, 75 percent of spend, 3 transactions", visibleCategoryCd)
    }

    @Test
    fun spendTrendsCard_hidesDeltaDirectionPercentAndBarsWhenMaskedAndRestoresWhenVisible() {
        var hideBalances by mutableStateOf(true)
        var clickedMonth: YearMonth? = null

        val trend =
            PassbookSpendTrendComparison(
                points =
                    listOf(
                        PassbookMonthlySpendTrendPoint(YearMonth.of(2026, 10), "Oct 2026", 100_000L, 2, false),
                        PassbookMonthlySpendTrendPoint(YearMonth.of(2026, 11), "Nov 2026", 150_000L, 3, true),
                    ),
                previousMonthLabel = "Oct 2026",
                deltaPaise = 50_000L,
                deltaPercent = 50,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookSpendTrendsCard(
                    trend = trend,
                    hideBalances = hideBalances,
                    onSelectTrendMonth = { clickedMonth = it.yearMonth },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Spend change hidden vs Oct 2026", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Up", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Down", substring = true, useUnmergedTree = true).assertDoesNotExist()
        assertZeroPercentageLeaks()
        assertZeroProgressBarSemantics()
        assertZeroSpokenBullets()

        val novTag = PassbookAnalyticsTestTags.trendMonthRow("2026-11")
        composeRule.onNodeWithTag(novTag).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(novTag).performClick()
        assertEquals(YearMonth.of(2026, 11), clickedMonth)

        // Restore visible mode
        composeRule.runOnIdle { hideBalances = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Up ₹500 (+50%) vs Oct 2026", useUnmergedTree = true).assertIsDisplayed()
        val visibleProgressBars =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals(2, visibleProgressBars.size)
    }

    @Suppress("LongMethod")
    @Test
    fun budgetCategoryCardAndAlertBanners_maskRatiosBarsAndWordingWhilePreservingActions() {
        var hideBalances by mutableStateOf(true)
        var editedCategory: PassbookExpenseCategory? = null
        var dismissedExceeded = false
        var dismissedWarning = false

        val categoryProgress =
            PassbookBudgetProgress(
                scopeKey = "FOOD_AND_DINING",
                yearMonth = "2026-11",
                isMonthOverride = false,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                categoryLabel = PassbookExpenseCategory.FOOD_AND_DINING.label,
                limitPaise = 100_000L,
                spentPaise = 120_000L,
                remainingPaise = 0L,
                overspentPaise = 20_000L,
                utilizationRatio = 1.2f,
                utilizationPercent = 120,
                alertLevel = BudgetAlertLevel.EXCEEDED_100,
                isAlertDismissed = false,
            )
        val exceededAlert =
            PassbookBudgetAlertBanner(
                scopeKey = "OVERALL",
                yearMonth = "2026-11",
                category = null,
                limitPaise = 100_000L,
                spentPaise = 120_000L,
                overspentPaise = 20_000L,
                utilizationPercent = 120,
                alertLevel = BudgetAlertLevel.EXCEEDED_100,
            )
        val warningAlert =
            PassbookBudgetAlertBanner(
                scopeKey = "FOOD_AND_DINING",
                yearMonth = "2026-11",
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                limitPaise = 100_000L,
                spentPaise = 85_000L,
                overspentPaise = 0L,
                utilizationPercent = 85,
                alertLevel = BudgetAlertLevel.WARNING_80,
            )

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PassbookBudgetAlertBannerItem(
                        alert = exceededAlert,
                        hideBalances = hideBalances,
                        onDismiss = { dismissedExceeded = true },
                    )
                    PassbookBudgetAlertBannerItem(
                        alert = warningAlert,
                        hideBalances = hideBalances,
                        onDismiss = { dismissedWarning = true },
                    )
                    PassbookCategoryBudgetsCard(
                        categoryProgresses = listOf(categoryProgress),
                        hideBalances = hideBalances,
                        onEditCategoryBudget = { editedCategory = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertZeroPercentageLeaks()
        assertZeroProgressBarSemantics()
        assertZeroSpokenBullets()

        // Masked alerts use neutral copy without percentages or exceeded wording
        composeRule.onNodeWithText("Budget alert · Monthly budget", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Budget alert · Food & Dining", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("exceeded", substring = true, ignoreCase = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Over budget", substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Over by", substring = true, useUnmergedTree = true).assertDoesNotExist()

        // Category row masked copy & TalkBack CD
        val categoryTag = PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)
        composeRule.onNodeWithText("Utilization hidden", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText("₹••••• of ₹••••• · Budget status hidden", useUnmergedTree = true)
            .assertIsDisplayed()
        val categoryCd =
            composeRule
                .onNodeWithTag(categoryTag)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertEquals("Food & Dining: utilization hidden, Amount hidden spent of Amount hidden", categoryCd)

        // Verify touch target heights >= 48dp and functional edit & dismiss actions while masked
        composeRule.onNodeWithTag(categoryTag).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(categoryTag).performClick()
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, editedCategory)

        val exceededDismissTag = PassbookBudgetTestTags.alertDismiss("OVERALL")
        val warningDismissTag = PassbookBudgetTestTags.alertDismiss("FOOD_AND_DINING")
        listOf(exceededDismissTag, warningDismissTag).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag(tag).assertWidthIsAtLeast(48.dp)
            composeRule.onNodeWithTag(tag).performClick()
        }
        assertTrue(dismissedExceeded)
        assertTrue(dismissedWarning)

        // Restore visible mode and confirm exact percentages, overspent wording, and progress bar return
        composeRule.runOnIdle { hideBalances = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Monthly budget budget exceeded (120%)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Food & Dining at 85% of budget", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("120%", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹1,200 of ₹1,000 · Over by ₹200", useUnmergedTree = true).assertIsDisplayed()
        val visibleProgressBars =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals(1, visibleProgressBars.size)
    }

    @Suppress("LongMethod")
    @Test
    fun savingsGoalsCard_masksProgressPercentStatusAndBarsWhilePreservingActions() {
        var hideBalances by mutableStateOf(true)
        var contributedGoalId: String? = null
        var editedGoalId: String? = null
        var toggledArchiveGoalId: String? = null

        val now =
            LocalDate
                .of(2026, 1, 1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val activeGoal =
            PassbookSavingsGoal(
                goalId = "goal-active",
                name = "Emergency Fund",
                targetAmountPaise = 10_000_000L,
                targetDateEpochMillis =
                    LocalDate
                        .of(2026, 5, 1)
                        .atStartOfDay(ZoneOffset.UTC)
                        .toInstant()
                        .toEpochMilli(),
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val archivedGoal =
            PassbookSavingsGoal(
                goalId = "goal-archived",
                name = "Old Laptop",
                targetAmountPaise = 5_000_000L,
                isArchived = true,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        val progresses =
            listOf(
                PassbookSavingsGoalCalculator
                    .evaluateAll(
                        goals = listOf(activeGoal),
                        contributions =
                            listOf(
                                PassbookSavingsGoalContribution("c1", "goal-active", 4_500_000L, occurredAtEpochMillis = now),
                            ),
                        referenceTimeMillis = now,
                        zoneId = ZoneOffset.UTC,
                    ).single(),
                PassbookSavingsGoalCalculator
                    .evaluateAll(
                        goals = listOf(archivedGoal),
                        contributions =
                            listOf(
                                PassbookSavingsGoalContribution("c2", "goal-archived", 5_000_000L, occurredAtEpochMillis = now),
                            ),
                        referenceTimeMillis = now,
                        zoneId = ZoneOffset.UTC,
                    ).single(),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookSavingsGoalsCard(
                    goalProgresses = progresses,
                    hideBalances = hideBalances,
                    onAddGoalClick = {},
                    onContributeClick = { contributedGoalId = it.goal.goalId },
                    onEditGoalClick = { editedGoalId = it.goalId },
                    onToggleArchiveGoal = { toggledArchiveGoalId = it.goalId },
                )
            }
        }
        composeRule.waitForIdle()

        // Expand archived goals so both active and archived cards are verified
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.ARCHIVED_TOGGLE).performClick()
        composeRule.waitForIdle()

        assertZeroPercentageLeaks()
        assertZeroProgressBarSemantics()
        assertZeroSpokenBullets()
        assertEquals(2, composeRule.onAllNodesWithText("Progress hidden", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(2, composeRule.onAllNodesWithText("Status hidden", useUnmergedTree = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithText("On track", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Completed", useUnmergedTree = true).assertDoesNotExist()

        // Action buttons stay usable and meet 48dp touch targets while masked
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.contributeButton("goal-active")).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.editButton("goal-active")).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithTag(PassbookSavingsGoalsTestTags.archiveButton("goal-archived")).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals("goal-active", contributedGoalId)
        assertEquals("goal-active", editedGoalId)
        assertEquals("goal-archived", toggledArchiveGoalId)

        // Restore visible mode and confirm percentages, status badges, progress bars, and TalkBack CD return
        composeRule.runOnIdle { hideBalances = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("45%", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("100%", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("On track", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Completed", useUnmergedTree = true).assertIsDisplayed()
        val visibleProgressNodes =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals(2, visibleProgressNodes.size)
        val progressDescriptions =
            visibleProgressNodes.flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        assertTrue(progressDescriptions.any { it.contains("Emergency Fund, 45 percent complete, On track") })
        assertTrue(progressDescriptions.any { it.contains("Old Laptop, 100 percent complete, Completed") })
    }
}
