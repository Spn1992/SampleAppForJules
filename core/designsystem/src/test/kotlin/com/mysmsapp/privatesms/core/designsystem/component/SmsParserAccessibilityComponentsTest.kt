package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmsParserAccessibilityComponentsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `SmsParserRuleValidationMapper maps all 10 validation errors to expected fields and localized messages`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val expectedFields =
            mapOf(
                CustomSmsParserRuleValidationError.EMPTY_SENDER_PATTERN to SmsParserRuleValidationField.SENDER,
                CustomSmsParserRuleValidationError.SENDER_PATTERN_TOO_LONG to SmsParserRuleValidationField.SENDER,
                CustomSmsParserRuleValidationError.INVALID_SENDER_PATTERN_CONTROL_CHARS to SmsParserRuleValidationField.SENDER,
                CustomSmsParserRuleValidationError.NO_DIRECTION_KEYWORDS to SmsParserRuleValidationField.KEYWORDS,
                CustomSmsParserRuleValidationError.TOO_MANY_KEYWORDS to SmsParserRuleValidationField.KEYWORDS,
                CustomSmsParserRuleValidationError.KEYWORD_TOO_LONG to SmsParserRuleValidationField.KEYWORDS,
                CustomSmsParserRuleValidationError.TOO_MANY_CURRENCY_TOKENS to SmsParserRuleValidationField.CURRENCY_TOKENS,
                CustomSmsParserRuleValidationError.CURRENCY_TOKEN_TOO_LONG to SmsParserRuleValidationField.CURRENCY_TOKENS,
                CustomSmsParserRuleValidationError.INVALID_AMOUNT_TOKEN_INDEX to SmsParserRuleValidationField.AMOUNT_INDEX,
                CustomSmsParserRuleValidationError.WILDCARD_ONLY_PATTERN to SmsParserRuleValidationField.SENDER,
            )

        assertEquals(CustomSmsParserRuleValidationError.entries.size, expectedFields.size)

        expectedFields.forEach { (error, expectedField) ->
            assertEquals(expectedField, SmsParserRuleValidationMapper.targetField(error))
            val mapped = SmsParserRuleValidationMapper.map(resources, error)
            assertEquals(error, mapped.error)
            assertEquals(expectedField, mapped.field)
            assertTrue("Expected non-blank message for $error", mapped.message.isNotBlank())
        }
    }

    @Test
    fun `SmsParserDiagnosticSummary merges polite live region and speaks ending in last4 instead of bullets`() {
        val tx =
            FinancialTransaction(
                id = "tx-1",
                sourceSmsId = "sms-1",
                accountId = "acct-1",
                institution = "KARNCO",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "Dairy Co-op",
                merchantNormalized = "dairy co-op",
                merchantDisplayName = "Dairy Co-op",
                amountPaise = 184550L,
                occurredAtEpochMillis = 1_700_000_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        val diagnostic =
            SmsExtractionDiagnostic(
                transaction = tx,
                rejectionReason = null,
                matchSource = ExtractionMatchSource.CUSTOM_RULE,
                matchedCustomRuleId = "rule-1",
            )

        composeRule.setContent {
            MySmsTheme {
                SmsParserDiagnosticSummary(
                    diagnostic = diagnostic,
                    modifier = Modifier.testTag("diag_summary"),
                )
            }
        }

        val summaryNode = composeRule.onNodeWithTag("diag_summary")
        summaryNode.assertIsDisplayed()
        summaryNode.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        )
        composeRule.onNodeWithText("••••1234", substring = true, useUnmergedTree = true).assertIsDisplayed()

        val mergedSemantics = summaryNode.fetchSemanticsNode().config
        val spokenDescriptions =
            if (SemanticsProperties.ContentDescription in mergedSemantics) {
                mergedSemantics[SemanticsProperties.ContentDescription].joinToString(" ")
            } else {
                ""
            }
        assertTrue(
            "Expected spoken summary to announce 'ending in 1234' but was: $spokenDescriptions",
            spokenDescriptions.contains("ending in 1234"),
        )
        assertFalse(
            "Spoken summary must not read raw bullet glyphs: $spokenDescriptions",
            spokenDescriptions.contains("••••"),
        )
    }

    @Test
    fun `SmsParserDiagnosticSummary announces rejection reason and non-overridable guard note`() {
        val diagnostic =
            SmsExtractionDiagnostic(
                transaction = null,
                rejectionReason = SmsExtractionRejectionReason.OTP_CHALLENGE,
                matchSource = ExtractionMatchSource.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                SmsParserDiagnosticSummary(
                    diagnostic = diagnostic,
                    modifier = Modifier.testTag("diag_rejected"),
                )
            }
        }

        composeRule
            .onNodeWithTag("diag_rejected")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText("cannot be overridden", substring = true, useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun `RecentSmsSelectorStrip exposes radio semantics, distinguishes duplicate senders, and reflows at 200 percent`() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "s1",
                    senderAddress = "AX-KARNCO-S",
                    body = "Chit #204 settled 1845.50 PTS at Dairy Co-op",
                    timestampEpochMillis = 1_700_000_200_000L,
                ),
                PassbookSmsRecord(
                    smsId = "s2",
                    senderAddress = "AX-KARNCO-S",
                    body = "Refund 500.00 PTS credited to your account",
                    timestampEpochMillis = 1_700_000_100_000L,
                ),
            )
        var selectedId by mutableStateOf("s1")

        composeRule.setContent {
            MySmsTheme {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
                ) {
                    Box(modifier = Modifier.width(320.dp)) {
                        RecentSmsSelectorStrip(
                            messages = messages,
                            isSelected = { it.smsId == selectedId },
                            onSelect = { selectedId = it.smsId },
                            chipTestTag = { "recent_${it.smsId}" },
                            modifier = Modifier.testTag("recent_strip"),
                        )
                    }
                }
            }
        }

        composeRule
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
            .assertExists()

        val firstChip = composeRule.onNodeWithTag("recent_s1")
        val secondChip = composeRule.onNodeWithTag("recent_s2")

        firstChip
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        secondChip
            .assertIsDisplayed()
            .assertIsNotSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        val firstText = firstChip.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") { it.text }
        val secondText = secondChip.fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") { it.text }
        assertTrue("Duplicate-sender chips must have distinct labels: '$firstText' vs '$secondText'", firstText != secondText)

        secondChip.performClick()
        assertEquals("s2", selectedId)
        secondChip.assertIsSelected()
        firstChip.assertIsNotSelected()
    }
}
