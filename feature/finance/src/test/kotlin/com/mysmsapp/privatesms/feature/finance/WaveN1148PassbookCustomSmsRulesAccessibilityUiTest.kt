package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.component.resolveCustomSmsRuleValidationError
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1148PassbookCustomSmsRulesAccessibilityUiTest {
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
        uncapturedSenders: List<com.mysmsapp.privatesms.core.model.UncapturedSenderGroup> = emptyList(),
        initialTab: CustomSmsRulesSheetTab = CustomSmsRulesSheetTab.RULES,
        onSaveRule: (CustomSmsParserRule, (CustomSmsParserRuleSaveResult) -> Unit) -> Unit = { rule, cb ->
            cb(CustomSmsParserRuleSaveResult.Saved(rule))
        },
        onToggleRule: (String, Boolean) -> Unit = { _, _ -> },
    ) {
        composeRule.setContent {
            MySmsTheme {
                PassbookCustomSmsRulesSheet(
                    rules = rules,
                    uncapturedSenders = uncapturedSenders,
                    recentLocalSms = uncapturedSenders.map { it.sampleSms },
                    onDiagnoseSms = { sender, body, overrideRules ->
                        engine.diagnoseSms(
                            sms = PassbookSmsRecord("preview", sender, body, 1_700_000_100_000L),
                            overrideCustomRules = overrideRules,
                        )
                    },
                    onSaveRule = onSaveRule,
                    onToggleRule = onToggleRule,
                    onDeleteRule = {},
                    onRefreshDiagnostics = {},
                    onDismiss = {},
                    initialTab = initialTab,
                )
            }
        }
    }

    @Test
    fun `tabs expose Role Tab, empty states expose polite live regions, and uncaptured Add rule exposes contextual label`() {
        val uncapturedSms =
            PassbookSmsRecord(
                smsId = "sms-a11y-1",
                senderAddress = "AX-KARNCO-S",
                body = "Chit #204 A/c xx8812 settled 1845.50 PTS at Dairy Co-op",
                timestampEpochMillis = 1_700_000_100_000L,
            )
        val groups = engine.findUncapturedSenderGroups(listOf(uncapturedSms))
        setRulesSheet(
            uncapturedSenders = groups,
            initialTab = CustomSmsRulesSheetTab.UNCAPTURED,
        )

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TAB_UNCAPTURED)
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TAB_RULES)
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TAB_TESTER)
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

        val addButton = composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.uncapturedAddButton("AX-KARNCO-S"))
        addButton.assertIsDisplayed()
        val addDescription =
            addButton.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue(
            "Add rule button must start with visible label 'Add rule' for Voice Access: $addDescription",
            addDescription.startsWith("Add rule"),
        )
        assertTrue(
            "Add rule button must include sender context 'AX-KARNCO-S': $addDescription",
            addDescription.contains("AX-KARNCO-S"),
        )

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.TAB_RULES).performClick()
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVED_EMPTY)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun `saved rule row uses single Switch toggle row and contextual Edit and Delete descriptions`() {
        val rule =
            CustomSmsParserRule(
                ruleId = "rule-a11y-1",
                senderPattern = "AX-KARNCO-S",
                senderMatchMode = CustomSmsSenderMatchMode.SUBSTRING,
                debitKeywords = listOf("settled"),
                enabled = true,
                createdAtEpochMillis = 1_700_000_000_000L,
                updatedAtEpochMillis = 1_700_000_000_000L,
            )
        var toggledEnabled: Boolean? = null
        setRulesSheet(
            rules = listOf(rule),
            onToggleRule = { _, enabled -> toggledEnabled = enabled },
        )

        val toggleNode = composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleToggle(rule.ruleId))
        toggleNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        toggleNode.performClick()
        assertEquals(false, toggledEnabled)

        val editNode = composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleEdit(rule.ruleId))
        val editDesc = editNode.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Edit button must start with 'Edit': $editDesc", editDesc.startsWith("Edit"))
        assertTrue("Edit button must include sender pattern: $editDesc", editDesc.contains("AX-KARNCO-S"))

        val deleteNode = composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleDelete(rule.ruleId))
        val deleteDesc = deleteNode.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertTrue("Delete button must start with 'Delete': $deleteDesc", deleteDesc.startsWith("Delete"))
        assertTrue("Delete button must include sender pattern: $deleteDesc", deleteDesc.contains("AX-KARNCO-S"))
    }

    @Test
    fun `builder binds validation errors to failing fields via error semantics and exposes RadioButton chips`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        var nextError = CustomSmsParserRuleValidationError.EMPTY_SENDER_PATTERN
        setRulesSheet(onSaveRule = { _, cb -> cb(CustomSmsParserRuleSaveResult.Invalid(nextError)) })

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.NEW_RULE_BUTTON).performClick()
        scrollToTag(PassbookCustomSmsRulesTestTags.matchModeChip(CustomSmsSenderMatchMode.SUBSTRING))
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.matchModeChip(CustomSmsSenderMatchMode.SUBSTRING))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON).performClick()

        val emptySenderCopy =
            resolveCustomSmsRuleValidationError(resources, CustomSmsParserRuleValidationError.EMPTY_SENDER_PATTERN)
        scrollToTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.SENDER_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, emptySenderCopy))

        nextError = CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS
        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON).performClick()

        val noKeywordsCopy =
            resolveCustomSmsRuleValidationError(resources, CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS)
        scrollToTag(PassbookCustomSmsRulesTestTags.DEBIT_KEYWORDS_INPUT)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.DEBIT_KEYWORDS_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, noKeywordsCopy))
        scrollToTag(PassbookCustomSmsRulesTestTags.CREDIT_KEYWORDS_INPUT)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.CREDIT_KEYWORDS_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, noKeywordsCopy))

        nextError = CustomSmsParserRuleValidationError.TOO_MANY_CURRENCY_TOKENS
        scrollToTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON).performClick()

        val tooManyCurrencyCopy =
            resolveCustomSmsRuleValidationError(resources, CustomSmsParserRuleValidationError.TOO_MANY_CURRENCY_TOKENS)
        scrollToTag(PassbookCustomSmsRulesTestTags.CURRENCY_TOKENS_INPUT)
        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.CURRENCY_TOKENS_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, tooManyCurrencyCopy))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
    fun `sheet renders and reflows cleanly at 200 percent font scale on 320dp width`() {
        val rule =
            CustomSmsParserRule(
                ruleId = "rule-reflow-1",
                senderPattern = "AX-KARNCO-COOP-BANK-S",
                senderMatchMode = CustomSmsSenderMatchMode.SUBSTRING,
                debitKeywords = listOf("settled", "deducted"),
                enabled = true,
                createdAtEpochMillis = 1_700_000_000_000L,
                updatedAtEpochMillis = 1_700_000_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
                ) {
                    PassbookCustomSmsRulesSheet(
                        rules = listOf(rule),
                        uncapturedSenders = emptyList(),
                        recentLocalSms = emptyList(),
                        onDiagnoseSms = { sender, body, overrideRules ->
                            engine.diagnoseSms(
                                sms = PassbookSmsRecord("preview", sender, body, 1_700_000_100_000L),
                                overrideCustomRules = overrideRules,
                            )
                        },
                        onSaveRule = { saved, cb -> cb(CustomSmsParserRuleSaveResult.Saved(saved)) },
                        onToggleRule = { _, _ -> },
                        onDeleteRule = {},
                        onRefreshDiagnostics = {},
                        onDismiss = {},
                        initialTab = CustomSmsRulesSheetTab.RULES,
                    )
                }
            }
        }

        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.TAB_RULES).assertIsDisplayed()
        scrollToTag(PassbookCustomSmsRulesTestTags.savedRuleRow(rule.ruleId))
        composeRule.onNodeWithTag(PassbookCustomSmsRulesTestTags.savedRuleRow(rule.ruleId)).assertIsDisplayed()
    }
}
