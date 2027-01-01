package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
        assertNull(clickableAvatar.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text))

        headerState.value = sampleHeader
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_top_bar_avatar")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun groupOverlappingAvatarBadge_exposesLocalizedNameAndRoleWithoutLeakedInitials() {
        val participants =
            listOf(
                GroupParticipantUiModel(address = "+919876543210", displayName = "Aarav Kulkarni"),
                GroupParticipantUiModel(address = "+919876543211", displayName = "Priya Nair"),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = sampleHeader,
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            isGroupMmsThread = true,
                            groupParticipants = participants,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        val badge = composeRule.onNodeWithTag("conversation_group_avatar_badge")
        badge
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("View group participants")

        val badgeConfig = badge.fetchSemanticsNode().config
        assertEquals("View group participants", badgeConfig[SemanticsActions.OnClick].label)
        assertNull(badgeConfig.getOrNull(SemanticsProperties.Text))
        composeRule.onAllNodesWithText("AK").assertCountEquals(0)
        composeRule.onAllNodesWithText("PN").assertCountEquals(0)
    }

    @Test
    fun groupParticipantRow_hidesInitialsMergesLabelsAndKeepsMessageButtonSibling() {
        val participants =
            listOf(
                GroupParticipantUiModel(address = "+919876543210", displayName = "Aarav Kulkarni"),
                GroupParticipantUiModel(address = "+919876543211", displayName = "Priya Nair"),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = sampleHeader,
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.GROUP_PARTICIPANTS,
                            isGroupMmsThread = true,
                            groupParticipants = participants,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("AK").assertCountEquals(0)
        composeRule.onAllNodesWithText("PN").assertCountEquals(0)

        val rowNode =
            composeRule
                .onNodeWithTag("group_participant_row_0")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
                .fetchSemanticsNode()
        assertEquals(
            listOf("Aarav Kulkarni", "+919876543210"),
            rowNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
        assertTrue("Expected menu onClick action", SemanticsActions.OnClick in rowNode.config)

        val unmergedChildren =
            composeRule.onNodeWithTag("group_participant_row_0", useUnmergedTree = true).fetchSemanticsNode().children
        val hiddenAvatar = unmergedChildren.firstOrNull { SemanticsProperties.HideFromAccessibility in it.config }
        assertTrue("Expected hidden decorative initials node in group_participant_row_0", hiddenAvatar != null)
        assertNull(hiddenAvatar?.config?.getOrNull(SemanticsProperties.Text))
        assertTrue(
            "Trailing message button must be a semantic sibling",
            unmergedChildren.none { it.config.getOrNull(SemanticsProperties.TestTag) == "group_participant_message_0" },
        )

        composeRule
            .onNodeWithTag("group_participant_message_0")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals("Message Aarav Kulkarni")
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
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Details collapsed"))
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

    @Test
    fun conversationReplyBar_hidesDeadSingleSimChipAndEmptyCounterWhenIdleAndRevealsOnFocusOrTyping() {
        var draft by androidx.compose.runtime.mutableStateOf("")
        val singleSim =
            ActiveSimSlot(
                subscriptionId = 1,
                simSlotIndex = 0,
                carrierName = "Airtel",
                displayName = "Airtel",
                isDefaultSms = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = sampleHeader,
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = draft,
                            availableSims = listOf(singleSim),
                            selectedSubscriptionId = 1,
                            hasReadPhoneStatePermission = true,
                        ),
                    onReplyDraftChanged = { draft = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Idle single-SIM 1:1 thread hides inert SIM chip, empty-draft counter, and collapses metadata row.
        composeRule.onNodeWithTag("conversation_sim_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_segment_counter").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertDoesNotExist()

        // Focusing the reply input reveals the quick-reply trigger while keeping single-SIM chip hidden.
        composeRule.onNodeWithTag("conversation_reply_input").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_sim_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_segment_counter").assertDoesNotExist()

        // Typing a non-blank draft reveals the live SMS segment counter.
        composeRule.onNodeWithTag("conversation_reply_input").performTextInput("Hello")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_segment_counter").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_sim_chip").assertDoesNotExist()
    }

    @Test
    fun conversationReplyBar_showsGroupMmsStatusEvenWhenDraftEmpty() {
        val singleSim =
            ActiveSimSlot(
                subscriptionId = 1,
                simSlotIndex = 0,
                carrierName = "Airtel",
                displayName = "Airtel",
                isDefaultSms = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = sampleHeader,
                            messages = emptyList(),
                            selectedMessageId = null,
                            activeSheetMode = ActiveSheetMode.NONE,
                            replyDraft = "",
                            isGroupMmsThread = true,
                            groupParticipants =
                                listOf(
                                    GroupParticipantUiModel("+919876543210", "Aditi"),
                                    GroupParticipantUiModel("+919876543211", "Rohan"),
                                ),
                            availableSims = listOf(singleSim),
                            selectedSubscriptionId = 1,
                            hasReadPhoneStatePermission = true,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_sim_chip").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_segment_counter").assertIsDisplayed()
    }

    @Test
    fun conversationReplyBar_movingFocusToQuickReplyToggleKeepsItVisibleAndBlurCollapsesMetadataRow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.setInTouchMode(false)
        try {
            val singleSim = singleSimSlot()
            lateinit var focusManager: FocusManager
            lateinit var inputModeManager: InputModeManager

            composeRule.setContent {
                focusManager = LocalFocusManager.current
                inputModeManager = LocalInputModeManager.current
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state =
                            ConversationMoveUiState(
                                threadHeader = sampleHeader,
                                messages = emptyList(),
                                selectedMessageId = null,
                                activeSheetMode = ActiveSheetMode.NONE,
                                replyDraft = "",
                                availableSims = listOf(singleSim),
                                selectedSubscriptionId = 1,
                                hasReadPhoneStatePermission = true,
                            ),
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertDoesNotExist()

            val replyInput = composeRule.onNodeWithTag("conversation_reply_input")
            replyInput.requestFocus()
            composeRule.waitForIdle()
            replyInput.assertIsFocused()

            // Moving focus to the quick-reply toggle inside conversation_reply_bar keeps it visible and activatable.
            val quickReplyToggle = composeRule.onNodeWithTag("conversation_quick_reply_toggle_button")
            quickReplyToggle.assertIsDisplayed().requestFocus()
            composeRule.waitForIdle()
            replyInput.assertIsNotFocused()
            quickReplyToggle.assertIsDisplayed().assertIsFocused().assertIsOff()

            quickReplyToggle.performClick()
            composeRule.waitForIdle()
            quickReplyToggle.assertIsDisplayed().assertIsOn()

            // Closing the strip and moving focus outside conversation_reply_bar collapses metadata on idle single-SIM.
            quickReplyToggle.performClick()
            composeRule.waitForIdle()
            composeRule.runOnIdle { focusManager.clearFocus() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertDoesNotExist()
        } finally {
            instrumentation.setInTouchMode(true)
        }
    }

    @Test
    fun conversationReplyBar_activeScreenReaderExposesQuickReplyToggleWithEmptyDraft() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accessibilityManager =
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val shadowA11y = shadowOf(accessibilityManager)
        shadowA11y.setEnabled(true)
        shadowA11y.setTouchExplorationEnabled(true)
        try {
            composeRule.setContent {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state =
                            ConversationMoveUiState(
                                threadHeader = sampleHeader,
                                messages = emptyList(),
                                selectedMessageId = null,
                                activeSheetMode = ActiveSheetMode.NONE,
                                replyDraft = "",
                                availableSims = listOf(singleSimSlot()),
                                selectedSubscriptionId = 1,
                                hasReadPhoneStatePermission = true,
                            ),
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertIsDisplayed()

            // Live TalkBack toggle updates immediately without recreating the screen.
            composeRule.runOnIdle { shadowA11y.setTouchExplorationEnabled(false) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("conversation_quick_reply_toggle_button").assertDoesNotExist()
        } finally {
            shadowA11y.setTouchExplorationEnabled(false)
            shadowA11y.setEnabled(false)
        }
    }
}

private fun singleSimSlot(): ActiveSimSlot =
    ActiveSimSlot(
        subscriptionId = 1,
        simSlotIndex = 0,
        carrierName = "Airtel",
        displayName = "Airtel",
        isDefaultSms = true,
    )

private fun sampleEvaluatedMessage(
    messageId: String = "msg-sheet-1",
    body: String = "HDFC Bank alert: Rs 1,250 debited.",
): EvaluatedSmsMessage {
    val header =
        TraiHeaderInfo(
            rawSender = "AX-HDFCBK-S",
            normalizedSender = "AX-HDFCBK-S",
            suffix = TraiSuffix.S,
            senderKind = SenderKind.DLT_HEADER,
        )
    return EvaluatedSmsMessage(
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
                traiHeader = header,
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
