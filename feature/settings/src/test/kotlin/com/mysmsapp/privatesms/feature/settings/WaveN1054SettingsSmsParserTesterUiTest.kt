package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1054SettingsSmsParserTesterUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `locked finance state hides local SMS picker and shows finance lock notice`() {
        val engine = PassbookLedgerEngine()
        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = true,
                    recentLocalSms =
                        listOf(
                            PassbookSmsRecord(
                                smsId = "s1",
                                senderAddress = "VM-LOCALB-S",
                                body = "A/c 4321 deducted 1200.00 at Store",
                                timestampEpochMillis = 1_700_000_000_000L,
                            ),
                        ),
                    onDiagnoseSms = { sender, body ->
                        engine.diagnoseSms(
                            PassbookSmsRecord(
                                smsId = "diag",
                                senderAddress = sender,
                                body = body,
                                timestampEpochMillis = 1_700_000_000_000L,
                            ),
                        )
                    },
                    onSaveCustomRule = { rule, cb -> cb(CustomSmsParserRuleSaveResult.Saved(rule)) },
                    onLoadRecentLocalSms = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.LOCKED_NOTICE)
            .assertIsDisplayed()
    }

    @Test
    fun `unlocked tester diagnoses pasted SMS offline and allows inline custom rule creation`() {
        val engine = PassbookLedgerEngine()
        var savedRule: CustomSmsParserRule? = null

        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = false,
                    recentLocalSms = emptyList(),
                    onDiagnoseSms = { sender, body ->
                        engine.diagnoseSms(
                            PassbookSmsRecord(
                                smsId = "diag",
                                senderAddress = sender,
                                body = body,
                                timestampEpochMillis = 1_700_000_000_000L,
                            ),
                        )
                    },
                    onSaveCustomRule = { rule, cb ->
                        savedRule = rule
                        cb(CustomSmsParserRuleSaveResult.Saved(rule))
                    },
                    onLoadRecentLocalSms = {},
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT)
            .performTextInput("VM-COOPBK-S")

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.BODY_INPUT)
            .performTextInput("A/c xx9012 settled Rs 850.00 at Local Mart")

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON)
            .performClick()

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.RESULT_CARD)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.CREATE_RULE_BUTTON)
            .performClick()

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.SAVE_RULE_BUTTON)
            .performClick()

        assertNotNull("Expected inline custom rule to be saved", savedRule)
        assertEquals("VM-COOPBK-S", savedRule?.senderPattern)
        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.SAVED_FEEDBACK)
            .assertIsDisplayed()
    }

    @Test
    fun `toggling isFinanceLocked from false to true clears sender and body fields and shows locked notice`() {
        val engine = PassbookLedgerEngine()
        var locked by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = locked,
                    recentLocalSms = emptyList(),
                    onDiagnoseSms = { sender, body ->
                        engine.diagnoseSms(
                            PassbookSmsRecord("diag", sender, body, 1_700_000_000_000L),
                        )
                    },
                    onSaveCustomRule = { rule, cb -> cb(CustomSmsParserRuleSaveResult.Saved(rule)) },
                    onLoadRecentLocalSms = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT).performTextInput("VM-HDFCBK-S")
        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.BODY_INPUT)
            .performTextInput("A/c xx9012 debited Rs 850.00 at Local Mart")
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RESULT_CARD).assertIsDisplayed()

        composeRule.runOnUiThread { locked = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.LOCKED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.BODY_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RESULT_CARD).assertDoesNotExist()

        composeRule.runOnUiThread { locked = false }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.BODY_INPUT).assertIsDisplayed()
        composeRule.onNodeWithText("VM-HDFCBK-S", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("A/c xx9012 debited Rs 850.00 at Local Mart", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RESULT_CARD).assertDoesNotExist()
    }
}
