package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationPinnedMessagesSyncMemoizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `unrelated ui state changes skip rescan and preserve controller jump state`() {
        val jumpedIds = mutableListOf<String>()
        val controller =
            ConversationPinnedMessagesController(
                strings = defaultStrings,
                onDismissSheet = {},
                reportActionFeedback = {},
                onLocalJumpToMessage = { jumpedIds += it },
            )
        val messages = CountingList((1..20).map { idx -> sampleMessage("sms:$idx") })
        val pins =
            CountingList(
                listOf(
                    samplePin("sms:15", "Newest pin", pinnedAt = 300L),
                    samplePin("sms:10", "Middle pin", pinnedAt = 200L),
                    samplePin("sms:5", "Oldest pin", pinnedAt = 100L),
                ),
            )
        val initialState =
            sampleUiState(
                messages = messages,
                pinnedMessages = pins,
            )

        controller.sync(initialState)
        val initialEffectivePins = controller.effectivePinnedMessages
        assertEquals(listOf("sms:15", "sms:10", "sms:5"), initialEffectivePins.map { it.messageId })
        assertEquals(1, messages.iteratorCalls)
        assertEquals(1, pins.iteratorCalls)

        // First jump focuses pin 0 ("sms:15") and records jump state so the next tap cycles to pin 1.
        controller.jumpToActivePinnedMessage()
        assertEquals(listOf("sms:15"), jumpedIds)
        assertEquals(0, controller.effectiveActivePinnedIndex)

        // Unrelated updates must not rescan messages/pins, allocate new effective list, or reset jump cycle state.
        val draftUpdated = initialState.copy(replyDraft = "Typing a reply...")
        controller.sync(draftUpdated)
        val searchUpdated = draftUpdated.copy(threadSearchQuery = "gate")
        controller.sync(searchUpdated)
        val selectionUpdated = searchUpdated.copy(selectedMessageIds = setOf("sms:1", "sms:2"))
        controller.sync(selectionUpdated)

        assertSame(initialEffectivePins, controller.effectivePinnedMessages)
        assertEquals(1, messages.iteratorCalls)
        assertEquals(1, pins.iteratorCalls)

        // Second jump should cycle directly to pin 1 ("sms:10"), proving local jump state was preserved.
        controller.jumpToActivePinnedMessage()
        controller.sync(selectionUpdated)
        assertEquals(listOf("sms:15", "sms:10"), jumpedIds)
        assertEquals(1, controller.effectiveActivePinnedIndex)
        assertEquals(1, messages.iteratorCalls)
        assertEquals(1, pins.iteratorCalls)
    }

    @Test
    fun `sync filters multiple pins in linear time and preserves ordering, clamping, and verified fallback`() {
        val controller =
            ConversationPinnedMessagesController(
                strings = defaultStrings,
                onDismissSheet = {},
                reportActionFeedback = {},
                onLocalJumpToMessage = {},
            )
        val messages = CountingList((1..50).map { idx -> sampleMessage("sms:$idx") })
        val pins =
            listOf(
                samplePin("sms:40", "Pin A", pinnedAt = 400L),
                samplePin("sms:999", "Unloaded verified pin", isVerified = true, pinnedAt = 300L),
                samplePin("sms:888", "Unloaded unverified pin", isVerified = false, pinnedAt = 200L),
                samplePin("sms:10", "Pin B", pinnedAt = 100L),
            )
        val externalBridge = sampleActionBridge(onTogglePinMessage = {})

        val stateWithMoreOlder =
            sampleUiState(
                messages = messages,
                pinnedMessages = pins,
            ).copy(
                activePinnedMessageIndex = 99,
                hasMoreOlderMessages = true,
                actionBridge = externalBridge,
            )

        controller.sync(stateWithMoreOlder)
        // Multiple pins must scan messages only once (O(P + M)), not once per pin (O(P * M)).
        assertEquals(1, messages.iteratorCalls)
        assertEquals(
            listOf("sms:40", "sms:999", "sms:10"),
            controller.effectivePinnedMessages.map { it.messageId },
        )
        assertEquals(2, controller.effectiveActivePinnedIndex)

        // Changing activePinnedMessageIndex with external bridge updates index without rescanning messages.
        controller.sync(stateWithMoreOlder.copy(activePinnedMessageIndex = 1))
        assertEquals(1, controller.effectiveActivePinnedIndex)
        assertEquals(1, messages.iteratorCalls)

        // When pagination reaches the start of the thread (hasMoreOlderMessages = false), unloaded verified pin is pruned.
        controller.sync(stateWithMoreOlder.copy(hasMoreOlderMessages = false, activePinnedMessageIndex = 2))
        assertEquals(2, messages.iteratorCalls)
        assertEquals(
            listOf("sms:40", "sms:10"),
            controller.effectivePinnedMessages.map { it.messageId },
        )
        assertEquals(1, controller.effectiveActivePinnedIndex)
    }

    @Test
    fun `sync updates accurately when messages or pinnedMessages change`() {
        val jumpedIds = mutableListOf<String>()
        val controller =
            ConversationPinnedMessagesController(
                strings = defaultStrings,
                onDismissSheet = {},
                reportActionFeedback = {},
                onLocalJumpToMessage = { jumpedIds += it },
            )
        val initialMessages = listOf(sampleMessage("sms:1"), sampleMessage("sms:2"), sampleMessage("sms:3"))
        val initialPins =
            listOf(
                samplePin("sms:3", "Pin 3", pinnedAt = 300L),
                samplePin("sms:2", "Pin 2", pinnedAt = 200L),
            )
        val initialState = sampleUiState(messages = initialMessages, pinnedMessages = initialPins)

        controller.sync(initialState)
        controller.jumpToActivePinnedMessage()
        assertEquals(listOf("sms:3"), jumpedIds)

        // Appending an unrelated message recomputes cleanly without resetting local jump cycle state.
        val messagesWithNewReply = initialMessages + sampleMessage("sms:4")
        val stateWithNewReply = initialState.copy(messages = messagesWithNewReply)
        controller.sync(stateWithNewReply)
        assertEquals(listOf("sms:3", "sms:2"), controller.effectivePinnedMessages.map { it.messageId })

        controller.jumpToActivePinnedMessage()
        controller.sync(stateWithNewReply)
        assertEquals(listOf("sms:3", "sms:2"), jumpedIds)
        assertEquals(1, controller.effectiveActivePinnedIndex)

        // Deleting a pinned message prunes it and clamps activePinnedIndex.
        val messagesAfterDelete = listOf(sampleMessage("sms:1"), sampleMessage("sms:3"), sampleMessage("sms:4"))
        val stateAfterDelete = stateWithNewReply.copy(messages = messagesAfterDelete)
        controller.sync(stateAfterDelete)
        assertEquals(listOf("sms:3"), controller.effectivePinnedMessages.map { it.messageId })
        assertEquals(0, controller.effectiveActivePinnedIndex)

        // Updating pinnedMessages adds the new pin in order.
        val updatedPins =
            listOf(
                samplePin("sms:4", "Pin 4", pinnedAt = 400L),
                samplePin("sms:3", "Pin 3", pinnedAt = 300L),
            )
        controller.sync(stateAfterDelete.copy(pinnedMessages = updatedPins))
        assertEquals(listOf("sms:4", "sms:3"), controller.effectivePinnedMessages.map { it.messageId })

        // Clearing messages prunes all effective pins without scanning.
        controller.sync(stateAfterDelete.copy(messages = emptyList(), pinnedMessages = updatedPins))
        assertTrue(controller.effectivePinnedMessages.isEmpty())
        assertEquals(0, controller.effectiveActivePinnedIndex)
    }

    @Test
    fun `rememberConversationPinnedMessagesController skips rescan on unrelated recompositions`() {
        val messages = CountingList(listOf(sampleMessage("sms:1"), sampleMessage("sms:2"), sampleMessage("sms:3")))
        val pins =
            CountingList(
                listOf(
                    samplePin("sms:3", "Thread A pin 1", pinnedAt = 200L),
                    samplePin("sms:2", "Thread A pin 2", pinnedAt = 100L),
                ),
            )
        var currentState by mutableStateOf(
            sampleUiState(
                threadId = 10L,
                rawSender = "+919999999991",
                messages = messages,
                pinnedMessages = pins,
            ),
        )
        var observedController: ConversationPinnedMessagesController? = null

        composeRule.setContent {
            observedController =
                rememberConversationPinnedMessagesController(
                    state = currentState,
                    onDismissSheet = {},
                    reportActionFeedback = {},
                    onLocalJumpToMessage = {},
                )
        }
        composeRule.waitForIdle()

        val controller = requireNotNull(observedController)
        assertEquals(listOf("sms:3", "sms:2"), controller.effectivePinnedMessages.map { it.messageId })
        assertEquals(1, messages.iteratorCalls)
        assertEquals(1, pins.iteratorCalls)

        composeRule.runOnIdle {
            controller.jumpToActivePinnedMessage()
            controller.jumpToActivePinnedMessage()
        }
        composeRule.waitForIdle()
        assertEquals(1, controller.effectiveActivePinnedIndex)

        composeRule.runOnIdle { currentState = currentState.copy(replyDraft = "Hello") }
        composeRule.waitForIdle()
        composeRule.runOnIdle { currentState = currentState.copy(threadSearchQuery = "pin") }
        composeRule.waitForIdle()
        composeRule.runOnIdle { currentState = currentState.copy(selectedMessageIds = setOf("sms:1")) }
        composeRule.waitForIdle()

        assertSame(controller, observedController)
        assertEquals(1, controller.effectiveActivePinnedIndex)
        assertEquals(1, messages.iteratorCalls)
        assertEquals(1, pins.iteratorCalls)
    }

    @Test
    fun `rememberConversationPinnedMessagesController resets controller on thread switch`() {
        val messagesThreadA = CountingList(listOf(sampleMessage("sms:1"), sampleMessage("sms:2")))
        val pinsThreadA = CountingList(listOf(samplePin("sms:2", "Thread A pin", pinnedAt = 200L)))
        var currentState by mutableStateOf(
            sampleUiState(
                threadId = 10L,
                rawSender = "+919999999991",
                messages = messagesThreadA,
                pinnedMessages = pinsThreadA,
            ),
        )
        var observedController: ConversationPinnedMessagesController? = null

        composeRule.setContent {
            observedController =
                rememberConversationPinnedMessagesController(
                    state = currentState,
                    onDismissSheet = {},
                    reportActionFeedback = {},
                    onLocalJumpToMessage = {},
                )
        }
        composeRule.waitForIdle()
        val controllerA = requireNotNull(observedController)
        assertEquals(listOf("sms:2"), controllerA.effectivePinnedMessages.map { it.messageId })

        val messagesThreadB = CountingList(listOf(sampleMessage("sms:101"), sampleMessage("sms:102")))
        val pinsThreadB = CountingList(listOf(samplePin("sms:102", "Thread B pin", pinnedAt = 500L)))
        composeRule.runOnIdle {
            currentState =
                sampleUiState(
                    threadId = 20L,
                    rawSender = "+919999999992",
                    messages = messagesThreadB,
                    pinnedMessages = pinsThreadB,
                )
        }
        composeRule.waitForIdle()

        val controllerB = requireNotNull(observedController)
        assertNotSame(controllerA, controllerB)
        assertEquals(listOf("sms:102"), controllerB.effectivePinnedMessages.map { it.messageId })
        assertEquals(0, controllerB.effectiveActivePinnedIndex)
        assertEquals(1, messagesThreadB.iteratorCalls)
        assertEquals(1, pinsThreadB.iteratorCalls)
    }

    private class CountingList<T>(
        private val delegate: List<T>,
    ) : List<T> by delegate {
        var iteratorCalls: Int = 0
            private set

        override fun iterator(): Iterator<T> {
            iteratorCalls += 1
            return delegate.iterator()
        }
    }

    private companion object {
        val defaultStrings =
            ConversationPinnedMessagesStrings(
                attachmentFallback = "Attachment",
                pinnedFeedback = "Message pinned",
                unpinnedFeedback = "Message unpinned",
            )

        fun samplePin(
            messageId: String,
            preview: String,
            isVerified: Boolean = false,
            pinnedAt: Long = 100L,
        ): PinnedConversationMessageUiModel =
            PinnedConversationMessageUiModel(
                messageId = messageId,
                previewText = preview,
                messageTimestampEpochMillis = 1_766_000_000_000L,
                isVerifiedProviderBacked = isVerified,
                pinnedAtEpochMillis = pinnedAt,
            )

        fun sampleUiState(
            threadId: Long = 1L,
            rawSender: String = "+919999999999",
            messages: List<EvaluatedSmsMessage>,
            pinnedMessages: List<PinnedConversationMessageUiModel> = emptyList(),
        ): ConversationMoveUiState =
            ConversationMoveUiState(
                threadId = threadId,
                threadHeader =
                    TraiHeaderInfo(
                        rawSender = rawSender,
                        normalizedSender = rawSender,
                        suffix = TraiSuffix.NONE,
                        senderKind = SenderKind.PERSONAL_NUMBER,
                    ),
                messages = messages,
                selectedMessageId = null,
                pinnedMessages = pinnedMessages,
            )

        fun sampleMessage(id: String): EvaluatedSmsMessage =
            EvaluatedSmsMessage(
                sms = IncomingSms(messageId = id, sender = "+919999999999", body = "Hello $id"),
                decision =
                    ClassificationDecision(
                        messageId = id,
                        category = SmsCategory.PERSONAL,
                        labels = emptySet(),
                        transactionScore = 0.0,
                        promotionScore = 0.0,
                        confidence = 1.0,
                        traiHeader =
                            TraiHeaderInfo(
                                rawSender = "+919999999999",
                                normalizedSender = "+919999999999",
                                suffix = TraiSuffix.NONE,
                                senderKind = SenderKind.PERSONAL_NUMBER,
                            ),
                        normalizedTemplateHash = "hash-$id",
                        winningRuleId = "rule-personal",
                        rulePackVersion = "1",
                        whyIsThisHere =
                            WhyIsThisHereInfo(
                                traiSuffix = TraiSuffix.NONE,
                                traiSignalSummary = "Personal",
                                traiPriorWeight = 0.0,
                                winningRuleId = "rule-personal",
                                winningSignalSummary = "Personal",
                                compactCardSummary = "Personal",
                                passbookNote = "",
                            ),
                    ),
                financialTransaction = null,
            )

        fun sampleActionBridge(onTogglePinMessage: ((EvaluatedSmsMessage) -> Unit)? = null): ConversationActionBridge =
            ConversationActionBridge(
                onToggleMuteChat = {},
                onSelectNotificationMode = {},
                onSnoozeChat = {},
                onClearChatSnooze = {},
                onScheduleRemindMe = { _, _ -> },
                onReportNotSpam = {},
                onEmptySpam = {},
                onSetCustomScheduleEpochMillis = {},
                onEditScheduledMessage = { _, _, _ -> },
                onSendScheduledMessageNow = {},
                onCancelScheduledMessage = {},
                onSelectChatThemeColor = {},
                onTogglePinMessage = onTogglePinMessage,
            )
    }
}
