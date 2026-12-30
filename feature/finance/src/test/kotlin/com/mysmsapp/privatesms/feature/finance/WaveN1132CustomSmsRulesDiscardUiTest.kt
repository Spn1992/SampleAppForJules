package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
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
class WaveN1132CustomSmsRulesDiscardUiTest {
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
        val engine = PassbookLedgerEngine()
        val ruleA =
            CustomSmsParserRule(
                ruleId = "rule-a",
                senderPattern = "AX-ALPHA-S",
                senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords = listOf("debited"),
                creditKeywords = listOf("credited"),
            )
        val ruleB =
            CustomSmsParserRule(
                ruleId = "rule-b",
                senderPattern = "AX-BETA-S",
                senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords = listOf("spent"),
                creditKeywords = listOf("received"),
            )
        val sampleSms =
            PassbookSmsRecord(
                smsId = "sms-1",
                senderAddress = "AX-SAMPLE-S",
                body = "Chit #101 settled 500.00 PTS at Co-op",
                timestampEpochMillis = 1_700_000_000_000L,
            )
        var dismissCount = 0
        var savedCount = 0
    }

    private fun setSheet(
        harness: Harness,
        initialTab: CustomSmsRulesSheetTab = CustomSmsRulesSheetTab.RULES,
    ) {
        composeRule.setContent {
            MySmsTheme {
                PassbookCustomSmsRulesSheet(
                    rules = listOf(harness.ruleA, harness.ruleB),
                    uncapturedSenders = emptyList(),
                    recentLocalSms = listOf(harness.sampleSms),
                    onDiagnoseSms = { sender, body, overrideRules ->
                        harness.engine.diagnoseSms(
                            sms =
                                PassbookSmsRecord(
                                    smsId = "preview",
                                    senderAddress = sender,
                                    body = body,
                                    timestampEpochMillis = 1_700_000_000_000L,
                                ),
                            overrideCustomRules = overrideRules,
                        )
                    },
                    onSaveRule = { rule, onResult ->
                        harness.savedCount++
                        onResult(CustomSmsParserRuleSaveResult.Saved(rule))
                    },
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onRefreshDiagnostics = {},
                    onDismiss = { harness.dismissCount++ },
                    initialTab = initialTab,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun scrollToTag(tag: String) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun `clean builder executes Done, Cancel, row switch, and sample load without dialog`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookCustomSmsRulesTestTags.DONE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.DONE_BUTTON).performClick()
        assertEquals(1, harness.dismissCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()

        scrollToTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.CANCEL_BUILDER_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.CANCEL_BUILDER_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.BUILDER_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()

        scrollToTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-a"))
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-a")).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-b"))
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-b")).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).assertTextContains("AX-BETA-S")
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `dirty builder guards Done, BackHandler, and sheet dismiss with Keep Editing preservation`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).performTextInput("AX-DIRTY-S")

        scrollToTag(PassbookCustomSmsRulesTestTags.DONE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.DONE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        assertEquals(0, harness.dismissCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).assertTextContains("AX-DIRTY-S")

        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        assertEquals(0, harness.dismissCount)

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SHEET).performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        assertEquals(1, harness.dismissCount)
    }

    @Test
    fun `dirty builder guards inline Cancel, row switch, and tester sample load`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-a"))
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-a")).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).performTextReplacement("AX-ALPHA-MOD")

        scrollToTag(PassbookCustomSmsRulesTestTags.CANCEL_BUILDER_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.CANCEL_BUILDER_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).assertTextContains("AX-ALPHA-MOD")

        scrollToTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-b"))
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-b")).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).assertTextContains("AX-BETA-S")

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).performTextReplacement("AX-BETA-MOD")
        scrollToTag(PassbookCustomSmsRulesTestTags.TAB_TESTER)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.TAB_TESTER).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.recentSmsChip("sms-1"))
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.recentSmsChip("sms-1")).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.TESTER_CREATE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.TESTER_CREATE_RULE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).assertTextContains("AX-SAMPLE-S")
    }

    @Test
    fun `saving custom rule clears dirty state so Done dismisses without dialog`() {
        val harness = Harness()
        setSheet(harness)

        scrollToTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).performTextInput("AX-SAVE-S")
        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON).performClick()
        assertEquals(1, harness.savedCount)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.BUILDER_CARD).assertDoesNotExist()

        scrollToTag(PassbookCustomSmsRulesTestTags.DONE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.DONE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(1, harness.dismissCount)
    }
}
