package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.designsystem.component.resolveCustomSmsRuleValidationError
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1148SettingsSmsParserTesterAccessibilityUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val engine = PassbookLedgerEngine()

    private fun scrollToTag(tag: String) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun `locked Passbook notice uses AccessibleStatusBanner with polite live region`() {
        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = true,
                    recentLocalSms = emptyList(),
                    onDiagnoseSms = { sender, body ->
                        engine.diagnoseSms(PassbookSmsRecord("d", sender, body, 1_700_000_000_000L))
                    },
                    onSaveCustomRule = { rule, cb -> cb(CustomSmsParserRuleSaveResult.Saved(rule)) },
                    onLoadRecentLocalSms = {},
                    onDismiss = {},
                )
            }
        }

        val lockedBanner = composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.LOCKED_NOTICE)
        lockedBanner.assertIsDisplayed()
        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
    }

    @Test
    fun `recent SMS selector exposes RadioButton semantics and distinct labels for duplicate senders`() {
        val recent =
            listOf(
                PassbookSmsRecord(
                    smsId = "dup-1",
                    senderAddress = "VM-COOPBK-S",
                    body = "A/c xx9012 settled Rs 850.00 at Local Mart",
                    timestampEpochMillis = 1_700_000_200_000L,
                ),
                PassbookSmsRecord(
                    smsId = "dup-2",
                    senderAddress = "VM-COOPBK-S",
                    body = "A/c xx9012 refunded Rs 120.00 from Local Mart",
                    timestampEpochMillis = 1_700_000_100_000L,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = false,
                    recentLocalSms = recent,
                    onDiagnoseSms = { sender, body ->
                        engine.diagnoseSms(PassbookSmsRecord("d", sender, body, 1_700_000_000_000L))
                    },
                    onSaveCustomRule = { rule, cb -> cb(CustomSmsParserRuleSaveResult.Saved(rule)) },
                    onLoadRecentLocalSms = {},
                    onDismiss = {},
                )
            }
        }

        val recentHeader =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.settings_sms_parser_tester_pick_recent)
        composeRule
            .onNodeWithText(recentHeader)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        val firstChip = composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.recentSmsChip("dup-1"))
        val secondChip = composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.recentSmsChip("dup-2"))

        firstChip
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        secondChip
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        val firstLabel = firstChip.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") { it.text }
        val secondLabel = secondChip.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertTrue("Duplicate-sender chips must be distinguishable: '$firstLabel' vs '$secondLabel'", firstLabel != secondLabel)

        secondChip.performClick()
        secondChip.assertIsSelected()
    }

    @Test
    fun `inline rule validation binds error semantics to SENDER_INPUT and diagnostic exposes polite live region`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        var nextError = CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS

        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    isFinanceLocked = false,
                    recentLocalSms = emptyList(),
                    onDiagnoseSms = { sender, body ->
                        engine.diagnoseSms(PassbookSmsRecord("d", sender, body, 1_700_000_000_000L))
                    },
                    onSaveCustomRule = { _, cb -> cb(CustomSmsParserRuleSaveResult.Invalid(nextError)) },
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

        scrollToTag(SettingsSmsParserTesterTestTags.RESULT_CARD)
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RESULT_CARD).assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(SettingsSmsParserTesterTestTags.RESULT_CARD)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ).assertIsDisplayed()

        scrollToTag(SettingsSmsParserTesterTestTags.CREATE_RULE_BUTTON)
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.CREATE_RULE_BUTTON).performClick()

        scrollToTag(SettingsSmsParserTesterTestTags.SAVE_RULE_BUTTON)
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SAVE_RULE_BUTTON).performClick()

        val expectedSenderError =
            resolveCustomSmsRuleValidationError(
                resources,
                CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS,
            )
        scrollToTag(SettingsSmsParserTesterTestTags.SENDER_INPUT)
        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, expectedSenderError))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h640dp-xxhdpi")
    fun `tester sheet renders and reflows cleanly at 200 percent font scale on 320dp width`() {
        composeRule.setContent {
            MySmsTheme {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
                ) {
                    SettingsSmsParserTesterSheet(
                        isFinanceLocked = false,
                        recentLocalSms =
                            listOf(
                                PassbookSmsRecord(
                                    smsId = "r1",
                                    senderAddress = "VM-COOPBK-S",
                                    body = "A/c xx9012 settled Rs 850.00 at Local Mart",
                                    timestampEpochMillis = 1_700_000_200_000L,
                                ),
                            ),
                        onDiagnoseSms = { sender, body ->
                            engine.diagnoseSms(PassbookSmsRecord("d", sender, body, 1_700_000_000_000L))
                        },
                        onSaveCustomRule = { rule, cb -> cb(CustomSmsParserRuleSaveResult.Saved(rule)) },
                        onLoadRecentLocalSms = {},
                        onDismiss = {},
                    )
                }
            }
        }

        scrollToTag(SettingsSmsParserTesterTestTags.SENDER_INPUT)
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT).assertIsDisplayed()
        scrollToTag(SettingsSmsParserTesterTestTags.RUN_BUTTON)
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON).assertIsDisplayed()
    }

    private fun setParserTesterContent(stateProvider: () -> SmsParserTesterUiState) {
        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    state = stateProvider(),
                    isFinanceLocked = false,
                    recentLocalSms = emptyList(),
                    onLoadRecentLocalSms = {},
                    onSelectRecentSms = {},
                    onSenderChange = {},
                    onBodyChange = {},
                    onRunDiagnosis = {},
                    onToggleAmountIndex = {},
                    onOpenInlineRuleForm = {},
                    onDebitKeywordsChange = {},
                    onCreditKeywordsChange = {},
                    onSaveCustomRule = {},
                    onDismiss = {},
                )
            }
        }
    }

    @Test
    fun `diagnosing state keeps run button free of live region and announces progress via polite sibling`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val runActionLabel = context.getString(R.string.settings_sms_parser_tester_run_action)
        val runningStatusLabel = context.getString(R.string.settings_sms_parser_tester_running_status)
        var diagnosing by mutableStateOf(true)

        setParserTesterContent {
            SmsParserTesterUiState(
                isOpen = true,
                sender = "VM-HDFCBK-S",
                body = "Rs 500.00 debited from A/c xx1234",
                isDiagnosing = diagnosing,
            )
        }
        composeRule.waitForIdle()

        val runButtonNode =
            composeRule
                .onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
                .fetchSemanticsNode()
        assertEquals(listOf(runActionLabel), runButtonNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
        assertNull(runButtonNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(runButtonNode.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))

        composeRule
            .onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_PROGRESS, useUnmergedTree = true)
            .assertIsDisplayed()

        val statusNode =
            composeRule
                .onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_STATUS_ANNOUNCEMENT)
                .assertExists()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals(runningStatusLabel, statusNode.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull())

        composeRule.runOnIdle { diagnosing = false }
        composeRule.waitForIdle()

        val clearedNode =
            composeRule
                .onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_STATUS_ANNOUNCEMENT)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertEquals("", clearedNode.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull())
    }
}
