package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@Suppress("LongMethod")
class WaveN1054PassbookCustomSmsRulesUiTest {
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

    @Test
    fun `uncaptured sender review launches guided rule builder and saves custom rule with amount index`() {
        val engine = PassbookLedgerEngine()
        val uncapturedSms =
            PassbookSmsRecord(
                smsId = "sms-ui-1",
                senderAddress = "AX-KARNCO-S",
                body = "Chit #204 A/c xx8812 settled 1845.50 PTS at Dairy Co-op. Avl Bal 12450.00 PTS",
                timestampEpochMillis = 1_700_000_100_000L,
            )
        val groups = engine.findUncapturedSenderGroups(listOf(uncapturedSms))
        assertEquals(1, groups.size)

        var savedRule: CustomSmsParserRule? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookCustomSmsRulesSheet(
                    rules = emptyList(),
                    uncapturedSenders = groups,
                    recentLocalSms = listOf(uncapturedSms),
                    onDiagnoseSms = { sender, body, overrideRules ->
                        engine.diagnoseSms(
                            sms =
                                PassbookSmsRecord(
                                    smsId = "preview",
                                    senderAddress = sender,
                                    body = body,
                                    timestampEpochMillis = 1_700_000_100_000L,
                                ),
                            overrideCustomRules = overrideRules,
                        )
                    },
                    onSaveRule = { rule, onResult ->
                        savedRule = rule
                        onResult(CustomSmsParserRuleSaveResult.Saved(rule))
                    },
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onRefreshDiagnostics = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.uncapturedRow("AX-KARNCO-S"))
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.uncapturedAddButton("AX-KARNCO-S"))
            .performClick()

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.BUILDER_CARD)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.DEBIT_KEYWORDS_INPUT)
            .performScrollTo()
            .performTextReplacement("settled")

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.CURRENCY_TOKENS_INPUT)
            .performScrollTo()
            .performTextReplacement("PTS")

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.SAVE_RULE_BUTTON)
            .performScrollTo()
            .performClick()

        val created = savedRule
        assertNotNull("Expected custom SMS rule to be saved", created)
        assertEquals("AX-KARNCO-S", created?.senderPattern)
        assertEquals(listOf("settled"), created?.debitKeywords)
        assertEquals(listOf("PTS"), created?.customCurrencyTokens)
    }

    @Test
    fun `offline parser tester tab diagnoses pasted SMS and surfaces rejection reason`() {
        val engine = PassbookLedgerEngine()

        composeRule.setContent {
            MySmsTheme {
                PassbookCustomSmsRulesSheet(
                    rules = emptyList(),
                    uncapturedSenders = emptyList(),
                    recentLocalSms = emptyList(),
                    onDiagnoseSms = { sender, body, overrideRules ->
                        engine.diagnoseSms(
                            sms =
                                PassbookSmsRecord(
                                    smsId = "tester",
                                    senderAddress = sender,
                                    body = body,
                                    timestampEpochMillis = 1_700_000_200_000L,
                                ),
                            overrideCustomRules = overrideRules,
                        )
                    },
                    onSaveRule = { rule, onResult ->
                        onResult(CustomSmsParserRuleSaveResult.Saved(rule))
                    },
                    onToggleRule = { _, _ -> },
                    onDeleteRule = {},
                    onRefreshDiagnostics = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TAB_TESTER)
            .performClick()

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TESTER_SENDER_INPUT)
            .performTextInput("AD-PROMOB-P")

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TESTER_BODY_INPUT)
            .performTextInput("Pre-approved loan Rs 50,000 debited offer today")

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TESTER_RUN_BUTTON)
            .performClick()

        composeRule
            .onNodeWithTag(PassbookCustomSmsRulesTestTags.TESTER_RESULT_CARD)
            .assertIsDisplayed()
    }
}
