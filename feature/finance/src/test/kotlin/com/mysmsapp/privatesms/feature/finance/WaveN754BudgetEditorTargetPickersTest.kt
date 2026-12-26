package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN754BudgetEditorTargetPickersTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val customPetCategory =
        PassbookCustomCategory(
            id = "pet_care",
            label = "Pet Care",
        )

    @Test
    fun overallBudgetEditor_rendersSingleOverallChipAndNoCategoryChips() {
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    customCategories = listOf(customPetCategory),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Overall").assertCountEquals(1)
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.OVERALL))
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeChip(null)).assertDoesNotExist()
        PassbookExpenseCategory.entries.forEach { category ->
            composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeChip(category)).assertDoesNotExist()
        }
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeChipByKey(customPetCategory.key))
            .assertDoesNotExist()
    }

    @Test
    fun categoryBudgetEditor_rendersBuiltInAndCustomCategoriesWithoutNestedOverallChip() {
        var savedKey: PassbookCategoryKey? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    customCategories = listOf(customPetCategory),
                    onSaveByKey = { key, _, _ -> savedKey = key },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        // Only the top-level Budget type "Overall" chip exists; no inner Overall chip in category selector
        composeRule.onAllNodesWithText("Overall").assertCountEquals(1)
        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeChip(null)).assertDoesNotExist()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY))
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.OVERALL))
            .assertIsNotSelected()

        val foodChip = composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeChip(PassbookExpenseCategory.FOOD_AND_DINING))
        foodChip
            .performScrollTo()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        val customChip = composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeChipByKey(customPetCategory.key))
        customChip
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()

        // Selecting a category chip keeps scopeType on CATEGORY and updates only selectedCategoryKey
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY))
            .assertIsSelected()
        customChip.assertIsSelected()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextReplacement("1200")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(customPetCategory.key, savedKey)
    }

    @Test
    fun categoryBudgetEditor_dirtyCategorySwitchTriggersDiscardGuardAndStaysInCategoryMode() {
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.FOOD_AND_DINING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 200_000L,
                ),
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.SHOPPING.name),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 350_000L,
                ),
            )
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = PassbookExpenseCategory.FOOD_AND_DINING,
                    monthLabel = "Dec 2026",
                    activeYearMonth = "2026-12",
                    existingBudgets = budgets,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextReplacement("4200")
        val shoppingChipTag = PassbookBudgetTestTags.scopeChip(PassbookExpenseCategory.SHOPPING)
        composeRule.onNodeWithTag(shoppingChipTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("4200", substring = true)

        composeRule.onNodeWithTag(shoppingChipTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.CATEGORY))
            .assertIsSelected()
        composeRule.onNodeWithTag(shoppingChipTag).assertIsSelected()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).assertTextContains("3500", substring = true)
    }

    @Test
    fun manualCashEditorSheet_preservesAutoCategoryChip() {
        composeRule.setContent {
            MySmsTheme {
                PassbookManualCashEditorSheet(
                    existingExpense = null,
                    defaultEpochMillis = 1_765_000_000_000L,
                    onDismiss = {},
                    onSave = {},
                    customCategories = listOf(customPetCategory),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.CATEGORY_AUTO_CHIP)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
    }
}
