package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class WaveN709MerchantBudgetUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun merchantBudgetsCard_rendersProgressRolloverAccountNoteAndHidesBalances() {
        var editedKey: String? = null
        var editedLabel: String? = null
        val progress =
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

        composeRule.setContent {
            MySmsTheme {
                PassbookMerchantBudgetsCard(
                    merchantProgresses = listOf(progress),
                    hideBalances = true,
                    selectedAccountDisplayName = "HDFC ••1234",
                    onEditMerchantBudget = { key, label ->
                        editedKey = key
                        editedLabel = label
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBudgetTestTags.MERCHANT_BUDGETS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.MERCHANT_BUDGETS_SCOPE_NOTE).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.merchantRolloverBreakdown(progress.scopeKey), useUnmergedTree = true)
            .assertIsDisplayed()

        val rowNode = composeRule.onNodeWithTag(PassbookBudgetTestTags.merchantRow("swiggy"))
        rowNode.assertIsDisplayed()
        val contentDesc =
            rowNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected masked semantics when hideBalances=true, got: $contentDesc", contentDesc.contains("hidden", ignoreCase = true))
        assertTrue("Must not leak rupee amount in semantics", !contentDesc.contains("960") && !contentDesc.contains("1,200"))

        rowNode.performClick()
        assertEquals("swiggy", editedKey)
        assertEquals("Swiggy", editedLabel)
    }

    @Test
    fun topMerchantsCard_quickBudgetAction_meets48dpAndOpensMerchantSetup() {
        var filteredItem: PassbookTopMerchantSpendItem? = null
        var budgetItem: PassbookTopMerchantSpendItem? = null
        val items =
            listOf(
                PassbookTopMerchantSpendItem(
                    merchantKey = "swiggy",
                    merchantDisplayName = "Swiggy",
                    amountPaise = 55_000L,
                    shareFraction = 1f,
                    sharePercent = 100,
                    transactionCount = 3,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookTopMerchantsCard(
                    items = items,
                    hideBalances = false,
                    onSelectMerchant = { filteredItem = it },
                    budgetedMerchantKeys = emptySet(),
                    onSetMerchantBudget = { budgetItem = it },
                )
            }
        }

        val actionNode = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantBudgetAction(0))
        actionNode.assertIsDisplayed()
        actionNode.assertWidthIsAtLeast(48.dp)
        actionNode.assertHeightIsAtLeast(48.dp)
        actionNode.performClick()

        assertEquals("swiggy", budgetItem?.merchantKey)
        assertEquals("Swiggy", budgetItem?.merchantDisplayName)

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(0)).performClick()
        assertEquals("swiggy", filteredItem?.merchantKey)
    }

    @Test
    fun budgetEditorDialog_merchantScope_validatesBlankMerchantAndSavesCustomMerchant() {
        var savedScopeKey: String? = null
        var savedLimitPaise: Long? = null
        var savedMonthOnly: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Apr 2026",
                    activeYearMonth = "2026-04",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    knownMerchants =
                        listOf(
                            PassbookBudgetMerchantOption("swiggy", "Swiggy"),
                            PassbookBudgetMerchantOption("uber", "Uber"),
                        ),
                    onSaveForScope = { scopeKey, limitPaise, monthOnly, _, _ ->
                        savedScopeKey = scopeKey
                        savedLimitPaise = limitPaise
                        savedMonthOnly = monthOnly
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.MERCHANT)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MONTH_ONLY_CHECKBOX).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("1500")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()

        val merchantInputNode = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_CUSTOM_INPUT).performScrollTo()
        assertNotNull(merchantInputNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_CUSTOM_INPUT).performScrollTo().performTextInput("---")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_CUSTOM_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_CUSTOM_INPUT).performScrollTo().performTextInput("Blue Tokai")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()

        assertEquals("MERCHANT:bluetokai", savedScopeKey)
        assertEquals(150_000L, savedLimitPaise)
        assertEquals(true, savedMonthOnly)
    }

    @Test
    fun budgetEditorDialog_merchantScope_clearConfirmAndDiscardGuard() {
        var clearedScopeKey: String? = null
        val swiggyScope = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy")
        val existingBudgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = swiggyScope,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 200_000L,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Apr 2026",
                    activeYearMonth = "2026-04",
                    existingBudgets = existingBudgets,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    initialMerchantKey = "swiggy",
                    initialMerchantDisplayName = "Swiggy",
                    knownMerchants =
                        listOf(
                            PassbookBudgetMerchantOption("swiggy", "Swiggy"),
                            PassbookBudgetMerchantOption("zomato", "Zomato"),
                        ),
                    onClearForScope = { scopeKey, _ -> clearedScopeKey = scopeKey },
                )
            }
        }

        // Dirty-state discard guard when editing amount and switching scope type
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("5")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.OVERALL)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()

        // Clear confirmation dialog flow
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_CONFIRM_BUTTON).performClick()
        assertEquals(swiggyScope, clearedScopeKey)
    }

    @Test
    fun budgetEditorDialog_multiWordChipSelection_highlightsLoadsExistingShowsClearAndUpdatesInPlace() {
        val store =
            InMemoryPassbookBudgetStore(
                initialBudgets =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy Instamart"),
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 200_000L,
                        ),
                    ),
            )

        val initialBudgets = store.budgets.value
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Apr 2026",
                    activeYearMonth = "2026-04",
                    existingBudgets = initialBudgets,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    knownMerchants =
                        listOf(
                            PassbookBudgetMerchantOption("swiggyinstamart", "Swiggy Instamart"),
                            PassbookBudgetMerchantOption("mcdonalds", "McDonald's"),
                        ),
                    onSaveForScope = { scopeKey, limitPaise, monthOnly, policy, startYm ->
                        store.setBudget(
                            scopeKey = scopeKey,
                            yearMonth = if (monthOnly) "2026-04" else "",
                            limitPaise = limitPaise,
                            rolloverPolicy = policy,
                            rolloverStartYearMonth = startYm,
                        )
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.MERCHANT)).performScrollTo().performClick()
        val instamartChip = composeRule.onNodeWithTag(PassbookBudgetTestTags.merchantOptionChip("swiggyinstamart"))
        instamartChip.performScrollTo().performClick()
        instamartChip.assertIsSelected()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("3500")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()

        val saved = store.budgets.value
        assertEquals(1, saved.size)
        assertEquals("MERCHANT:swiggyinstamart", saved.single().scopeKey)
        assertEquals(350_000L, saved.single().limitPaise)
    }

    @Test
    fun budgetEditorDialog_typingCustomMerchant_preservesUnsavedEditsAcrossExistingMatchAndGuardsChipSwitch() {
        var savedScopeKey: String? = null
        var savedLimitPaise: Long? = null
        var savedMonthOnly: Boolean? = null
        var savedPolicy: BudgetRolloverPolicy? = null
        val existingBudgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.merchantScopeKey("Swiggy"),
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    rolloverPolicy = BudgetRolloverPolicy.NONE,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Apr 2026",
                    activeYearMonth = "2026-04",
                    existingBudgets = existingBudgets,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                    knownMerchants =
                        listOf(
                            PassbookBudgetMerchantOption("swiggy", "Swiggy"),
                            PassbookBudgetMerchantOption("mcdonalds", "McDonald's"),
                        ),
                    onSaveForScope = { scopeKey, limitPaise, monthOnly, policy, _ ->
                        savedScopeKey = scopeKey
                        savedLimitPaise = limitPaise
                        savedMonthOnly = monthOnly
                        savedPolicy = policy
                    },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.MERCHANT)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MONTH_ONLY_CHECKBOX).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(
                PassbookBudgetTestTags.rolloverPolicyChip(BudgetRolloverPolicy.SURPLUS_ONLY),
            ).performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT).performScrollTo().performTextInput("2500")

        // Typing "Swiggy" crosses an existing budget match, then continues to "Swiggy Instamart"
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_CUSTOM_INPUT).performScrollTo().performTextInput("Swiggy")
        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MERCHANT_CUSTOM_INPUT).performScrollTo().performTextInput(" Instamart")

        // Tapping another chip still asks for discard confirmation
        composeRule.onNodeWithTag(PassbookBudgetTestTags.merchantOptionChip("mcdonalds")).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()

        composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON).performScrollTo().performClick()
        assertEquals("MERCHANT:swiggyinstamart", savedScopeKey)
        assertEquals(250_000L, savedLimitPaise)
        assertEquals(true, savedMonthOnly)
        assertEquals(BudgetRolloverPolicy.SURPLUS_ONLY, savedPolicy)
    }
}
