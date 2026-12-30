package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.component.resolveCustomSmsRuleValidationError
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1144SettingsSmsParserTesterCopyUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val engine = PassbookLedgerEngine()

    @Test
    fun `inline rule validation renders distinct localized messages for TOO_MANY_KEYWORDS and INVALID_SENDER_PATTERN_CONTROL_CHARS`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        var nextError = CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS

        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = false,
                    recentLocalSms = emptyList(),
                    onDiagnoseSms = { sender, body ->
                        engine.diagnoseSms(
                            PassbookSmsRecord("diag", sender, body, 1_700_000_000_000L),
                        )
                    },
                    onSaveCustomRule = { _, cb ->
                        cb(CustomSmsParserRuleSaveResult.Invalid(nextError))
                    },
                    onLoadRecentLocalSms = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT).performTextInput("VM-COOPBK-S")
        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.BODY_INPUT)
            .performTextInput("A/c xx9012 settled Rs 850.00 at Local Mart")
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.CREATE_RULE_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SAVE_RULE_BUTTON).performClick()

        val tooManyKeywordsCopy =
            resolveCustomSmsRuleValidationError(resources, CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS)
        val controlCharsCopy =
            resolveCustomSmsRuleValidationError(
                resources,
                CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS,
            )
        assertNotEquals(tooManyKeywordsCopy, controlCharsCopy)

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.RULE_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(tooManyKeywordsCopy)

        nextError = CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SAVE_RULE_BUTTON).performClick()

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.RULE_ERROR)
            .assertIsDisplayed()
            .assertTextEquals(controlCharsCopy)
    }

    @Test
    fun `parsed transaction verdict displays localized direction and state labels without raw enum names`() {
        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = false,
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
        composeRule.onNodeWithText("Debit •", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("State: Posted Expense", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("DEBIT •", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("POSTED_EXPENSE", substring = true).assertDoesNotExist()
    }
}
