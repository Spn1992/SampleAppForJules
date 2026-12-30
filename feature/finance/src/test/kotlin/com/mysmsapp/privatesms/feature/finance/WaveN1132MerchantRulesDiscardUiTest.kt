package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1132MerchantRulesDiscardUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class Harness {
        val store =
            InMemoryPassbookCustomCategoryStore().apply {
                saveMerchantRule(
                    pattern = "Swiggy Instamart",
                    matchMode = PassbookMerchantRuleMatchMode.EXACT,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                )
                saveMerchantRule(
                    pattern = "zomato",
                    matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                )
            }
        var exactRules by mutableStateOf(store.merchantRules.value)
        var exactRuleLabels by mutableStateOf(store.merchantRuleLabels.value)
        var patternRules by mutableStateOf(store.merchantPatternRules.value)
        var dismissCount = 0
        var openCustomSmsCount = 0

        fun saveRule(
            pattern: String,
            mode: PassbookMerchantRuleMatchMode,
            categoryKey: PassbookCategoryKey,
            replacingPattern: String?,
            replacingMode: PassbookMerchantRuleMatchMode?,
        ): PassbookMerchantRuleSaveResult {
            val result = store.saveMerchantRule(pattern, mode, categoryKey, replacingPattern, replacingMode)
            exactRules = store.merchantRules.value
            exactRuleLabels = store.merchantRuleLabels.value
            patternRules = store.merchantPatternRules.value
            return result
        }
    }

    private fun setSheet(harness: Harness) {
        composeRule.setContent {
            MySmsTheme {
                PassbookMerchantRulesSheet(
                    exactRules = harness.exactRules,
                    patternRules = harness.patternRules,
                    customCategories = emptyList(),
                    allTransactions = emptyList(),
                    categoryKeyOverrides = emptyMap(),
                    exactRuleLabels = harness.exactRuleLabels,
                    onSaveRule = harness::saveRule,
                    onDeleteRule = { _, _ -> false },
                    onApplyRuleRetroactively = { _, _, _ -> 0 },
                    onDismiss = { harness.dismissCount++ },
                    onOpenCustomSmsParserRules = { harness.openCustomSmsCount++ },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun scrollToTag(tag: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun `clean editor executes Done, Cancel, row switch, and Custom SMS navigation without dialog`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookMerchantRulesTestTags.DONE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.DONE_BUTTON).performClick()
        assertEquals(1, harness.dismissCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()

        scrollToTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performClick()
        scrollToTag(PassbookMerchantRulesTestTags.CANCEL_EDIT_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.CANCEL_EDIT_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.EDITOR_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()

        val swiggyEdit = PassbookMerchantRulesTestTags.editButton(PassbookMerchantRuleMatchMode.EXACT, "swiggyinstamart")
        val zomatoEdit = PassbookMerchantRulesTestTags.editButton(PassbookMerchantRuleMatchMode.CONTAINS, "zomato")
        scrollToTag(swiggyEdit)
        composeRule.onNodeWithTag(swiggyEdit).performClick()
        scrollToTag(zomatoEdit)
        composeRule.onNodeWithTag(zomatoEdit).performClick()
        scrollToTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).assertTextContains("zomato")
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()

        scrollToTag(PassbookCustomSmsRulesTestTags.OPEN_FROM_MERCHANT_RULES_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.OPEN_FROM_MERCHANT_RULES_BUTTON).performClick()
        assertEquals(1, harness.openCustomSmsCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `dirty editor guards Done, BackHandler, and sheet dismiss with Keep Editing preservation`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performClick()
        scrollToTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextInput("uber")

        scrollToTag(PassbookMerchantRulesTestTags.DONE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.DONE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(0, harness.dismissCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        scrollToTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).assertTextContains("uber")

        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        assertEquals(0, harness.dismissCount)

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SHEET).performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        assertEquals(1, harness.dismissCount)
    }

    @Test
    fun `dirty editor guards inline Cancel, row switch, and Custom SMS navigation`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performClick()
        scrollToTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextInput("blinkit")

        scrollToTag(PassbookMerchantRulesTestTags.CANCEL_EDIT_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.CANCEL_EDIT_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        scrollToTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).assertTextContains("blinkit")

        val zomatoEdit = PassbookMerchantRulesTestTags.editButton(PassbookMerchantRuleMatchMode.CONTAINS, "zomato")
        scrollToTag(zomatoEdit)
        composeRule.onNodeWithTag(zomatoEdit).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        scrollToTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).assertTextContains("zomato")

        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextReplacement("zomato pro")
        scrollToTag(PassbookCustomSmsRulesTestTags.OPEN_FROM_MERCHANT_RULES_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.OPEN_FROM_MERCHANT_RULES_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(0, harness.openCustomSmsCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        assertEquals(1, harness.openCustomSmsCount)
    }

    @Test
    fun `saving rule clears dirty state and renders localized extra actions labels`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.ADD_RULE_BUTTON).performClick()
        scrollToTag(PassbookMerchantRulesTestTags.MORE_ACTIONS_TOGGLE)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.MORE_ACTIONS_TOGGLE).performClick()
        composeRule.onNodeWithText("Hide rename, tags & spend exclusion").assertIsDisplayed()
        composeRule.onNodeWithText("Rename merchant (optional)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Tags to add (optional)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Exclude from spend").performScrollTo().assertIsDisplayed()

        scrollToTag(PassbookMerchantRulesTestTags.PATTERN_INPUT)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.PATTERN_INPUT).performTextInput("uber")
        scrollToTag(PassbookMerchantRulesTestTags.SAVE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.SAVE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.EDITOR_CARD).assertDoesNotExist()

        scrollToTag(PassbookMerchantRulesTestTags.DONE_BUTTON)
        composeRule.onNodeWithTag(PassbookMerchantRulesTestTags.DONE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, harness.dismissCount)
    }
}
