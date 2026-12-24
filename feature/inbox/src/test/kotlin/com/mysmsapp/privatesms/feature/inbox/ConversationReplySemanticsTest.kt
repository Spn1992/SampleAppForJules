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
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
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

    @Test
    fun conversationTopBarAvatar_unsavedNumericSenderExposesLabelAndNonClickableIsHidden() {
        val headerState = androidx.compose.runtime.mutableStateOf(TraiHeaderParser.parse("+919876543210"))
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = headerState.value,
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val clickableAvatar = composeRule.onNodeWithTag("conversation_top_bar_avatar")
        clickableAvatar
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("+919876543210")
        assertEquals(
            "Add to contacts",
            clickableAvatar.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )

        headerState.value = sampleHeader
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_top_bar_avatar")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun messageBubbles_normalModeExposesButtonWithoutSelectionStateAndPreservesCustomActions() {
        val incoming = sampleEvaluatedMessage(messageId = "msg-in-1", body = "Hello incoming")
        val outbound = sampleEvaluatedMessage(messageId = "msg-out-1", body = "Hello outbound")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = sampleHeader,
                            messages = listOf(incoming, outbound),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            outboundMetaByMessageId =
                                mapOf("msg-out-1" to OutboundMessageMeta("content://sms/2", OutboundMessageStatus.SENT)),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        listOf("sms_bubble_msg-in-1", "outbound_sms_bubble_msg-out-1").forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            val actionLabels = node.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
            assertTrue("Expected Select message action on $tag", "Select message" in actionLabels)
            assertTrue("Expected Reply action on $tag", "Reply" in actionLabels)
        }
    }

    @Test
    fun messageBubbles_multiSelectModeExposesCheckboxStateAndPreservesReplyAction() {
        val incoming = sampleEvaluatedMessage(messageId = "msg-in-1", body = "Hello incoming")
        val outbound = sampleEvaluatedMessage(messageId = "msg-out-1", body = "Hello outbound")
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = sampleHeader,
                            messages = listOf(incoming, outbound),
                            selectedMessageId = null,
                            selectedMessageIds = setOf("msg-in-1"),
                            activeSheetMode = ActiveSheetMode.NONE,
                            outboundMetaByMessageId =
                                mapOf("msg-out-1" to OutboundMessageMeta("content://sms/2", OutboundMessageStatus.SENT)),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val selectedBubble = composeRule.onNodeWithTag("sms_bubble_msg-in-1")
        selectedBubble
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Selected"))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        assertTrue(
            "Reply" in selectedBubble.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )

        val unselectedBubble = composeRule.onNodeWithTag("outbound_sms_bubble_msg-out-1")
        unselectedBubble
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not selected"))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        assertTrue(
            "Reply" in unselectedBubble.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label },
        )
    }

    private fun sampleEvaluatedMessage(
        messageId: String = "msg-sheet-1",
        body: String = "HDFC Bank alert: Rs 1,250 debited.",
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = messageId,
                    sender = "AX-HDFCBK-S",
                    body = body,
                    timestampEpochMs = 1_764_000_000_000L,
                    formattedTime = "10:15 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = messageId,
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
