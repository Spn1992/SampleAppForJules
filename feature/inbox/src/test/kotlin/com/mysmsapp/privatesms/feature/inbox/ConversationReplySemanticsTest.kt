package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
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
class ConversationReplySemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleHeader =
        TraiHeaderInfo(
            rawSender = "AX-HDFCBK-S",
            normalizedSender = "AX-HDFCBK-S",
            suffix = TraiSuffix.S,
            senderKind = SenderKind.DLT_HEADER,
        )

    @Test
    fun conversationReplyBar_simChipExposesButtonRoleAndOnClickLabelAndReplyFieldHasPersistentLabel() {
        val state =
            ConversationMoveUiState(
                threadHeader = sampleHeader,
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                replyDraft = "On my way",
                availableSims =
                    listOf(
                        ActiveSimSlot(1, 0, "Airtel", "Airtel", isDefaultSms = true),
                        ActiveSimSlot(2, 1, "Jio", "Jio", isDefaultSms = false),
                    ),
                selectedSubscriptionId = 1,
                hasReadPhoneStatePermission = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        val simChip = composeRule.onNodeWithTag("conversation_sim_chip")
        simChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals("Switch SIM", simChip.fetchSemanticsNode().config[SemanticsActions.OnClick].label)

        // Send button exposes Role.Button
        composeRule
            .onNodeWithTag("conversation_send_button")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        // Persistent "Reply" label stays visible even when populated
        composeRule.onNodeWithTag("conversation_reply_input").assertIsDisplayed()
        composeRule.onNodeWithText("Reply").assertIsDisplayed()
    }

    @Test
    fun conversationReplyBar_simChipUsesPermissionLabelWhenPhoneStatePermissionMissing() {
        val state =
            ConversationMoveUiState(
                threadHeader = sampleHeader,
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                hasReadPhoneStatePermission = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        val simChip = composeRule.onNodeWithTag("conversation_sim_chip")
        simChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            "Request SIM permission",
            simChip.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
    }

    @Test
    fun conversationTopBar_reflowsWithoutClippingAt200PercentFontScale() {
        val state =
            ConversationMoveUiState(
                threadHeader = sampleHeader,
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            val currentDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = currentDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    ConversationMoveRuleScreen(state = state)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("AX-HDFCBK-S").assertIsDisplayed()
    }

    @Test
    fun conversationSheets_exposeVerticalScrollInCompactViewport() {
        val sampleMessage = sampleEvaluatedMessage()
        val activeMode = androidx.compose.runtime.mutableStateOf(ActiveSheetMode.MESSAGE_ACTIONS)
        val showCustomFolderDialog = androidx.compose.runtime.mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp).height(320.dp)) {
                    ConversationMoveRuleScreen(
                        state =
                            ConversationMoveUiState(
                                threadHeader = sampleHeader,
                                messages = listOf(sampleMessage),
                                selectedMessageId = sampleMessage.sms.messageId,
                                activeSheetMode = activeMode.value,
                                showCustomFolderDialog = showCustomFolderDialog.value,
                            ),
                    )
                }
            }
        }

        val scenarios =
            listOf(
                ActiveSheetMode.MESSAGE_ACTIONS to false,
                ActiveSheetMode.MOVE_AND_SET_RULE to false,
                ActiveSheetMode.WHY_IS_THIS_HERE to false,
                ActiveSheetMode.NONE to true,
            )

        scenarios.forEach { (mode, showCustomFolder) ->
            activeMode.value = mode
            showCustomFolderDialog.value = showCustomFolder
            composeRule.waitForIdle()

            val scrollableNodes =
                composeRule
                    .onAllNodes(
                        SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollBy),
                    ).fetchSemanticsNodes()
            assertTrue(
                "Expected scrollable container for sheet mode $mode (customFolder=$showCustomFolder)",
                scrollableNodes.isNotEmpty(),
            )
        }
    }

    private fun sampleEvaluatedMessage(): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = "msg-sheet-1",
                    sender = "AX-HDFCBK-S",
                    body = "HDFC Bank alert: Rs 1,250 debited.",
                    timestampEpochMs = 1_764_000_000_000L,
                    formattedTime = "10:15 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = "msg-sheet-1",
                    category = SmsCategory.TRANSACTIONS,
                    labels = emptySet(),
                    transactionScore = 0.95,
                    promotionScore = 0.0,
                    confidence = 0.98,
                    traiHeader = sampleHeader,
                    normalizedTemplateHash = "hash-sheet-1",
                    winningRuleId = "trai_service_txn",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiSuffix.S,
                            traiSignalSummary = "TRAI service suffix -S",
                            traiPriorWeight = 0.8,
                            winningRuleId = "trai_service_txn",
                            winningSignalSummary = "Bank debit pattern matched",
                            compactCardSummary = "Transactions",
                            passbookNote = "Included in monthly spend",
                        ),
                ),
            financialTransaction = null,
        )
}
