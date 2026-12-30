package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.component.resolveCustomSmsRuleValidationError
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1144PassbookCustomSmsRulesUiTest {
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

    private val engine = PassbookLedgerEngine()

    private fun scrollToTag(tag: String) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag(tag))
    }

    private fun setRulesSheet(
        rules: List<CustomSmsParserRule> = emptyList(),
        recentLocalSms: List<PassbookSmsRecord> = emptyList(),
        isLoadingDiagnostics: () -> Boolean = { false },
        onSaveRule: (CustomSmsParserRule, (CustomSmsParserRuleSaveResult) -> Unit) -> Unit = { rule, onResult ->
            onResult(CustomSmsParserRuleSaveResult.Saved(rule))
        },
    ) {
        composeRule.setContent {
            MySmsTheme {
                PassbookCustomSmsRulesSheet(
                    rules = rules,
                    uncapturedSenders = emptyList(),
                    recentLocalSms = recentLocalSms,
                    onDiagnoseSms = { sender, body, overrideRules ->
                        engine.diagnoseSms(
                            sms = PassbookSmsRecord("preview", sender, body, 1_700_000_100_000L),
                            overrideCustomRules = overrideRules,
                        )
                    },
                    onSaveRule = onSaveRule,
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onRefreshDiagnostics = {},
                    onDismiss = {},
                    initialTab = CustomSmsRulesSheetTab.RULES,
                    isLoadingDiagnostics = isLoadingDiagnostics(),
                )
            }
        }
    }

    @Test
    fun `builder displays distinct localized errors for TOO_MANY_KEYWORDS and INVALID_SENDER_PATTERN_CONTROL_CHARS`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        var nextError = CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS
        setRulesSheet(onSaveRule = { _, onResult -> onResult(CustomSmsParserRuleSaveResult.Invalid(nextError)) })

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON).performClick()

        val tooManyKeywordsCopy =
            resolveCustomSmsRuleValidationError(resources, CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS)
        val controlCharsCopy =
            resolveCustomSmsRuleValidationError(
                resources,
                CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS,
            )
        assertNotEquals(tooManyKeywordsCopy, controlCharsCopy)

        scrollToTag(PassbookCustomSmsRulesTestTags.BUILDER_ERROR)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.BUILDER_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(tooManyKeywordsCopy)

        nextError = CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS
        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON).performClick()

        scrollToTag(PassbookCustomSmsRulesTestTags.BUILDER_ERROR)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.BUILDER_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(controlCharsCopy)
    }

    @Test
    fun `saving a rule shows confirmation banner and isLoadingDiagnostics shows progress indicator`() {
        var loadingDiagnostics by mutableStateOf(true)
        setRulesSheet(isLoadingDiagnostics = { loadingDiagnostics })

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.DIAGNOSTICS_LOADING).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT).performTextReplacement("AX-KARNCO-S")
        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON).performClick()

        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_FEEDBACK)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_FEEDBACK).assertIsDisplayed()

        composeRule.runOnUiThread { loadingDiagnostics = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.DIAGNOSTICS_LOADING).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_FEEDBACK).assertIsDisplayed()
    }

    @Test
    fun `editing a saved rule pre-fills matching sample SMS and live preview updates when sample changes`() {
        val savedRule =
            CustomSmsParserRule(
                ruleId = "rule-coop",
                senderPattern = "KARNCO",
                senderMatchMode = CustomSmsSenderMatchMode.PRINCIPAL_CODE,
                debitKeywords = listOf("settled"),
                creditKeywords = listOf("credited"),
                customCurrencyTokens = listOf("PTS"),
            )
        val matchingSms =
            PassbookSmsRecord(
                smsId = "sms-coop-1",
                senderAddress = "AX-KARNCO-S",
                body = "Chit #204 A/c xx8812 settled 1845.50 PTS at Dairy Co-op. Avl Bal 12450.00 PTS",
                timestampEpochMillis = 1_700_000_100_000L,
            )
        setRulesSheet(rules = listOf(savedRule), recentLocalSms = listOf(matchingSms))

        scrollToTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-coop"))
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleEdit("rule-coop")).performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        scrollToTag(PassbookCustomSmsRulesTestTags.SAMPLE_BODY_INPUT)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.SAMPLE_BODY_INPUT)
            .assertIsDisplayed()
            .assertTextContains("1845.50 PTS", substring = true)

        scrollToTag(PassbookCustomSmsRulesTestTags.LIVE_PREVIEW_CARD)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.LIVE_PREVIEW_CARD).assertIsDisplayed()
        composeRule.onNodeWithText("Debit •", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("State: Posted Expense", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("DEBIT •", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("POSTED_EXPENSE", substring = true).assertDoesNotExist()

        scrollToTag(PassbookCustomSmsRulesTestTags.SAMPLE_BODY_INPUT)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.SAMPLE_BODY_INPUT)
            .performTextReplacement("A/c xx8812 settled 999.00 PTS at New Store. Bal 5555.00 PTS")
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        scrollToTag(PassbookCustomSmsRulesTestTags.amountPositionChip(0))
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.amountPositionChip(0))
            .assertTextContains("999.00", substring = true)
    }
}
