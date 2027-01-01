package com.mysmsapp.privatesms.feature.finance

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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
class WaveN1202PassbookBudgetRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class CountingList<T>(
        private val delegate: List<T>,
    ) : AbstractList<T>() {
        var iterationCount: Int = 0
            private set

        override val size: Int
            get() = delegate.size

        override fun get(index: Int): T = delegate[index]

        override fun iterator(): Iterator<T> {
            iterationCount += 1
            return delegate.iterator()
        }
    }

    @Test
    fun categoryBudgetsCard_togglingHideBalancesAndUpdatingLambdas_doesNotRebuildRowsOrLoseCallbacks() {
        val customKey = PassbookCategoryKey.custom("coffee")
        val customGroups = CountingList(sampleCustomGroups())
        val customCategories = CountingList(sampleCustomCategories())
        val builtInProgress = sampleBuiltInCategoryProgress()
        val progresses = CountingList(listOf(sampleCustomCategoryProgress(customKey), builtInProgress))

        var hideBalances by mutableStateOf(false)
        var callbackGeneration by mutableIntStateOf(1)
        val clickedKeys = mutableListOf<Pair<Int, PassbookCategoryKey>>()

        composeRule.setContent {
            val generation = callbackGeneration
            MySmsTheme {
                PassbookCategoryBudgetsCard(
                    categoryProgresses = progresses,
                    hideBalances = hideBalances,
                    onEditCategoryBudget = { category -> clickedKeys += generation to PassbookCategoryKey.of(category) },
                    onEditCategoryBudgetKey = { key -> clickedKeys += generation to key },
                    customCategories = customCategories,
                    customCategoryGroups = customGroups,
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_MOVE_MONEY_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.categoryRowByKey(customKey)).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.categoryRolloverBreakdown(builtInProgress.scopeKey), useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(listOf(1, 1, 1), listOf(progresses.iterationCount, customCategories.iterationCount, customGroups.iterationCount))

        composeRule.onNodeWithTag(PassbookBudgetTestTags.categoryRowByKey(customKey)).performClick()
        assertEquals(listOf(1 to customKey), clickedKeys)

        hideBalances = true
        callbackGeneration = 2
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_MOVE_MONEY_BUTTON).assertIsDisplayed()
        assertEquals(listOf(1, 1, 1), listOf(progresses.iterationCount, customCategories.iterationCount, customGroups.iterationCount))

        val builtInRow = composeRule.onNodeWithTag(PassbookBudgetTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING))
        builtInRow.assertIsDisplayed()
        assertMaskedSemantics(builtInRow.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
        builtInRow.performClick()

        hideBalances = false
        callbackGeneration = 3
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_MOVE_MONEY_BUTTON).assertIsDisplayed()
        assertEquals(listOf(1, 1, 1), listOf(progresses.iterationCount, customCategories.iterationCount, customGroups.iterationCount))

        composeRule.onNodeWithTag(PassbookBudgetTestTags.categoryRowByKey(customKey)).performClick()
        assertEquals(
            listOf(
                1 to customKey,
                2 to PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                3 to customKey,
            ),
            clickedKeys,
        )
    }

    @Test
    fun buildPassbookCategoryBudgetCardState_evaluatesMoveMoneyAndFallbackYearMonthBeforeSkippingOrSortingInSinglePass() {
        val skippedWithYearMonthAndBaseLimit =
            sampleBuiltInCategoryProgress().copy(
                yearMonth = "2026-03",
                category = null,
                categoryKey = null,
                categoryLabel = null,
                baseLimitPaise = 50_000L,
            )
        val builtInWithLaterYearMonth =
            sampleBuiltInCategoryProgress().copy(
                yearMonth = "2026-04",
                baseLimitPaise = 0L,
            )
        val progresses = CountingList(listOf(skippedWithYearMonthAndBaseLimit, builtInWithLaterYearMonth))

        val state =
            buildPassbookCategoryBudgetCardState(
                categoryProgresses = progresses,
                customCategoriesById = emptyMap(),
                customGroupsById = emptyMap(),
                onClickCategory = { _, _ -> },
            )

        assertEquals(1, progresses.iterationCount)
        assertTrue(state.canMoveMoney)
        assertEquals("2026-03", state.fallbackYearMonth)
        assertEquals(1, state.rows.size)
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING.label, state.rows.single().label)
    }

    @Test
    fun merchantBudgetsCard_togglingHideBalancesAndUpdatingLambdas_doesNotRebuildRowsOrLoseCallbacks() {
        val swiggyProgress = sampleSwiggyMerchantProgress()
        val progresses = CountingList(listOf(swiggyProgress, sampleFallbackMerchantProgress()))

        var hideBalances by mutableStateOf(false)
        var callbackGeneration by mutableIntStateOf(1)
        val clicks = mutableListOf<Triple<Int, String, String>>()

        composeRule.setContent {
            val generation = callbackGeneration
            MySmsTheme {
                PassbookMerchantBudgetsCard(
                    merchantProgresses = progresses,
                    hideBalances = hideBalances,
                    onEditMerchantBudget = { key, label -> clicks += Triple(generation, key, label) },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBudgetTestTags.MERCHANT_BUDGETS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.merchantRow("swiggy")).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.merchantRow("blue_tokai")).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.merchantRolloverBreakdown(swiggyProgress.scopeKey), useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(1, progresses.iterationCount)

        composeRule.onNodeWithTag(PassbookBudgetTestTags.merchantRow("swiggy")).performClick()
        assertEquals(listOf(Triple(1, "swiggy", "Swiggy")), clicks)

        hideBalances = true
        callbackGeneration = 2
        composeRule.waitForIdle()
        assertEquals(1, progresses.iterationCount)

        val fallbackRow = composeRule.onNodeWithTag(PassbookBudgetTestTags.merchantRow("blue_tokai"))
        fallbackRow.assertIsDisplayed()
        assertMaskedSemantics(fallbackRow.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
        fallbackRow.performClick()

        assertEquals(
            listOf(
                Triple(1, "swiggy", "Swiggy"),
                Triple(2, "blue_tokai", PassbookBudgetCalculator.formatFallbackMerchantDisplayName("blue_tokai")),
            ),
            clicks,
        )
    }

    private fun assertMaskedSemantics(descriptions: List<String>?) {
        val maskedCd = descriptions?.joinToString(" ").orEmpty()
        assertTrue("Expected masked semantics when hideBalances=true, got: $maskedCd", maskedCd.contains("hidden", ignoreCase = true))
    }

    private fun sampleCustomGroups(): List<PassbookCategoryGroup> =
        listOf(
            PassbookCategoryGroup(
                id = "treats",
                label = "Treats",
                iconKey = "local_cafe",
                colorToken = "amber",
                sortOrder = 10,
            ),
        )

    private fun sampleCustomCategories(): List<PassbookCustomCategory> =
        listOf(
            PassbookCustomCategory(
                id = "coffee",
                label = "Coffee Runs",
                groupId = "treats",
                iconKey = "local_cafe",
                colorToken = "amber",
            ),
        )

    private fun sampleBuiltInCategoryProgress(): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
            yearMonth = "2026-04",
            isMonthOverride = false,
            category = PassbookExpenseCategory.FOOD_AND_DINING,
            limitPaise = 120_000L,
            spentPaise = 60_000L,
            remainingPaise = 60_000L,
            overspentPaise = 0L,
            utilizationRatio = 0.5f,
            utilizationPercent = 50,
            alertLevel = BudgetAlertLevel.NORMAL,
            isAlertDismissed = false,
            baseLimitPaise = 100_000L,
            carriedOverPaise = 20_000L,
            effectiveLimitPaise = 120_000L,
            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
        )

    private fun sampleCustomCategoryProgress(customKey: PassbookCategoryKey): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(customKey.rawKey),
            yearMonth = "2026-04",
            isMonthOverride = false,
            category = null,
            limitPaise = 50_000L,
            spentPaise = 40_000L,
            remainingPaise = 10_000L,
            overspentPaise = 0L,
            utilizationRatio = 0.8f,
            utilizationPercent = 80,
            alertLevel = BudgetAlertLevel.WARNING_80,
            isAlertDismissed = false,
            categoryKey = customKey,
            categoryLabel = "Coffee Runs",
        )

    private fun sampleSwiggyMerchantProgress(): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy"),
            yearMonth = "2026-04",
            isMonthOverride = false,
            category = null,
            limitPaise = 120_000L,
            spentPaise = 96_000L,
            remainingPaise = 24_000L,
            overspentPaise = 0L,
            utilizationRatio = 0.8f,
            utilizationPercent = 80,
            alertLevel = BudgetAlertLevel.WARNING_80,
            isAlertDismissed = false,
            baseLimitPaise = 100_000L,
            carriedOverPaise = 20_000L,
            effectiveLimitPaise = 120_000L,
            rolloverPolicy = BudgetRolloverPolicy.SURPLUS_ONLY,
            merchantKey = "swiggy",
            merchantLabel = "Swiggy",
        )

    private fun sampleFallbackMerchantProgress(): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("blue_tokai"),
            yearMonth = "2026-04",
            isMonthOverride = false,
            category = null,
            limitPaise = 40_000L,
            spentPaise = 10_000L,
            remainingPaise = 30_000L,
            overspentPaise = 0L,
            utilizationRatio = 0.25f,
            utilizationPercent = 25,
            alertLevel = BudgetAlertLevel.NORMAL,
            isAlertDismissed = false,
            merchantKey = "blue_tokai",
            merchantLabel = null,
        )
}
