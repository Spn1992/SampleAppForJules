package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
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
class WaveN1359PassbookMoveMoneyUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val shoppingScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.SHOPPING.name)
    private val diningScope = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name)

    private fun sampleShoppingProgress(
        limitPaise: Long = 500_000L,
        spentPaise: Long = 100_000L,
    ): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = shoppingScope,
            yearMonth = "2026-12",
            isMonthOverride = false,
            category = PassbookExpenseCategory.SHOPPING,
            limitPaise = limitPaise,
            spentPaise = spentPaise,
            remainingPaise = limitPaise - spentPaise,
            overspentPaise = 0L,
            utilizationRatio = spentPaise.toFloat() / limitPaise.toFloat(),
            utilizationPercent = ((spentPaise * 100L) / limitPaise).toInt(),
            alertLevel = BudgetAlertLevel.NORMAL,
            isAlertDismissed = false,
            baseLimitPaise = limitPaise,
            effectiveLimitPaise = limitPaise,
        )

    private fun sampleOverspentDiningProgress(
        limitPaise: Long = 300_000L,
        spentPaise: Long = 420_000L,
    ): PassbookBudgetProgress =
        PassbookBudgetProgress(
            scopeKey = diningScope,
            yearMonth = "2026-12",
            isMonthOverride = false,
            category = PassbookExpenseCategory.FOOD_AND_DINING,
            limitPaise = limitPaise,
            spentPaise = spentPaise,
            remainingPaise = 0L,
            overspentPaise = spentPaise - limitPaise,
            utilizationRatio = spentPaise.toFloat() / limitPaise.toFloat(),
            utilizationPercent = ((spentPaise * 100L) / limitPaise).toInt(),
            alertLevel = BudgetAlertLevel.EXCEEDED_100,
            isAlertDismissed = false,
            baseLimitPaise = limitPaise,
            effectiveLimitPaise = limitPaise,
        )

    private fun sampleOverspentDiningAlert(): PassbookBudgetAlertBanner =
        PassbookBudgetAlertBanner(
            scopeKey = diningScope,
            yearMonth = "2026-12",
            category = PassbookExpenseCategory.FOOD_AND_DINING,
            limitPaise = 300_000L,
            spentPaise = 420_000L,
            overspentPaise = 120_000L, // ₹1,200
            utilizationPercent = 140,
            alertLevel = BudgetAlertLevel.EXCEEDED_100,
        )

    @Test
    @Suppress("LongMethod")
    fun categoryBudgetsCard_moveMoneyFlow_updatesStoreAndShowsPreviewAndMeets48dpTargets() {
        val store =
            InMemoryPassbookBudgetStore(
                initialBudgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = shoppingScope,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 500_000L,
                        ),
                        PassbookBudgetConfig(
                            scopeKey = diningScope,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 300_000L,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookCategoryBudgetsCard(
                    categoryProgresses = listOf(sampleShoppingProgress(), sampleOverspentDiningProgress()),
                    hideBalances = false,
                    onEditCategoryBudget = {},
                    activeYearMonth = "2026-12",
                    budgetStore = store,
                )
            }
        }
        composeRule.waitForIdle()

        val moveMoneyBtn = composeRule.onNodeWithTag(PassbookBudgetTestTags.CATEGORY_BUDGETS_MOVE_MONEY_BUTTON)
        moveMoneyBtn.assertIsDisplayed()
        moveMoneyBtn.assertHeightIsAtLeast(48.dp)
        moveMoneyBtn.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.moveMoneySourceChip(shoppingScope))
            .assertHeightIsAtLeast(48.dp)
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.moveMoneyTargetChip(diningScope))
            .assertHeightIsAtLeast(48.dp)
            .assertIsSelected()

        // Tap quick-fill chip to fill exact overspent ₹1,200
        val quickFillChip = composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_QUICK_FILL_OVERSPENT_CHIP)
        quickFillChip.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        quickFillChip.performClick()
        composeRule.waitForIdle()

        // Verify live before-and-after preview
        val preview = composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_PREVIEW_CARD)
        preview.performScrollTo().assertIsDisplayed()
        preview.assertContentDescriptionContains("Shopping", substring = true)
        preview.assertContentDescriptionContains("Food & Dining", substring = true)

        val confirmBtn = composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_CONFIRM_BUTTON)
        confirmBtn.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        val decShopping = store.budgets.value.first { it.scopeKey == shoppingScope && it.yearMonth == "2026-12" }
        val decDining = store.budgets.value.first { it.scopeKey == diningScope && it.yearMonth == "2026-12" }
        assertEquals(380_000L, decShopping.limitPaise)
        assertEquals(420_000L, decDining.limitPaise)

        // Recurring templates remain untouched
        val recShopping =
            store.budgets.value.first {
                it.scopeKey == shoppingScope && it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
            }
        assertEquals(500_000L, recShopping.limitPaise)
    }

    @Test
    fun alertBanner_coverOverspending_preSelectsDestinationAndPrefillsOverspentAmount_andHiddenInNonMonthlyScope() {
        val store =
            InMemoryPassbookBudgetStore(
                initialBudgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = shoppingScope,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 500_000L,
                        ),
                        PassbookBudgetConfig(
                            scopeKey = diningScope,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 300_000L,
                        ),
                    ),
            )
        val alert = sampleOverspentDiningAlert()

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PassbookBudgetAlertBannerItem(
                        alert = alert,
                        hideBalances = false,
                        onDismiss = {},
                        isMonthlyBudgetScope = true,
                        activeYearMonth = "2026-12",
                        budgetStore = store,
                    )
                    PassbookBudgetAlertBannerItem(
                        alert = alert.copy(scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL, category = null),
                        hideBalances = false,
                        onDismiss = {},
                        isMonthlyBudgetScope = true,
                        activeYearMonth = "2026-12",
                        budgetStore = store,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Overall alert does NOT show Cover overspending
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.alertCoverOverspending(PassbookMonthlyBudgetEntity.SCOPE_OVERALL))
            .assertDoesNotExist()

        // Exceeded category alert DOES show Cover overspending
        val coverBtn = composeRule.onNodeWithTag(PassbookBudgetTestTags.alertCoverOverspending(diningScope))
        coverBtn.assertIsDisplayed()
        coverBtn.assertHeightIsAtLeast(48.dp)
        coverBtn.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.moveMoneyTargetChip(diningScope)).assertIsSelected()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_INPUT).assertTextContains("1200")

        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_CONFIRM_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        val decDining = store.budgets.value.first { it.scopeKey == diningScope && it.yearMonth == "2026-12" }
        assertEquals(420_000L, decDining.limitPaise)
    }

    @Test
    fun moveMoneySheet_validationErrors_blockInvalidSubmissionsWithZeroStoreWrites() {
        var confirmCalls = 0
        val options =
            buildMoveMoneyOptionsFromProgresses(
                categoryProgresses = listOf(sampleShoppingProgress(), sampleOverspentDiningProgress()),
                customCategories = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookMoveMoneySheet(
                    activeYearMonth = "2026-12",
                    categoryOptions = options,
                    hideBalances = false,
                    onDismiss = {},
                    onConfirmMove = { _, _, _ ->
                        confirmCalls += 1
                        PassbookBudgetReallocationResult.InvalidInput(PassbookBudgetReallocationError.NON_POSITIVE_AMOUNT)
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // 1. Blank amount shows inline error and performs zero store writes
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_CONFIRM_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(0, confirmCalls)

        // 2. Amount leaving source <= 0 shows inline error and performs zero store writes
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_INPUT).performScrollTo().performTextInput("5000")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_CONFIRM_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_ERROR).performScrollTo().assertIsDisplayed()
        assertEquals(0, confirmCalls)

        // 3. Same source and target shows inline error and performs zero store writes
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_INPUT).performTextInput("500")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.moveMoneyTargetChip(shoppingScope)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_CONFIRM_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_ERROR).performScrollTo().assertIsDisplayed()
        assertEquals(0, confirmCalls)
    }

    @Test
    fun moveMoneySheet_hideBalances_masksAmountsByDefaultWithoutSpokenBulletsAndRevealsOnToggle() {
        val options =
            buildMoveMoneyOptionsFromProgresses(
                categoryProgresses = listOf(sampleShoppingProgress(), sampleOverspentDiningProgress()),
                customCategories = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookMoveMoneySheet(
                    activeYearMonth = "2026-12",
                    categoryOptions = options,
                    hideBalances = true,
                    initialTargetScopeKey = diningScope,
                    initialAmountPaise = 120_000L, // ₹1,200 pre-filled masked
                    onDismiss = {},
                    onConfirmMove = { source, target, amount ->
                        PassbookBudgetReallocationResult.Success(
                            sourceScopeKey = source,
                            targetScopeKey = target,
                            yearMonth = "2026-12",
                            amountPaise = amount,
                            newSourceLimitPaise = 380_000L,
                            newTargetLimitPaise = 420_000L,
                        )
                    },
                )
            }
        }
        composeRule.waitForIdle()

        // Privacy hint shown, raw 1200 not visible while masked
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_PRIVACY_HINT).performScrollTo().assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("1,200", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // Preview card speaks "Amount hidden" without raw bullet characters
        val previewNode = composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_PREVIEW_CARD).performScrollTo()
        previewNode.assertIsDisplayed()
        val previewCd =
            previewNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Preview CD must announce Amount hidden: $previewCd", previewCd.contains("Amount hidden"))
        assertFalse("Preview CD must not speak raw bullets: $previewCd", previewCd.contains('•'))

        // Tapping reveal button reveals the pre-filled amount
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_REVEAL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MOVE_MONEY_AMOUNT_INPUT).assertTextContains("1200")
        composeRule.onNodeWithText("₹5,000 → ₹3,800", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }
}
