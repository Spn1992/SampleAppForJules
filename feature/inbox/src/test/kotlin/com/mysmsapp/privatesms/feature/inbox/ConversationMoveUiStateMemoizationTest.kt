package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ConversationMoveUiStateMemoizationTest {
    @Test
    fun `toDualSimSelectionState caches instance per state and recomputes on copy`() {
        val sim1 = sampleSim(subscriptionId = 11, slotIndex = 0, carrier = "Jio", isDefaultSms = true)
        val sim2 = sampleSim(subscriptionId = 22, slotIndex = 1, carrier = "Airtel")
        val state =
            sampleUiState(
                messages = emptyList(),
                selectedMessageId = null,
                availableSims = listOf(sim1, sim2),
                selectedSubscriptionId = 11,
                hasReadPhoneStatePermission = true,
            )

        val first = state.toDualSimSelectionState()
        val second = state.toDualSimSelectionState()
        val third = state.toDualSimSelectionState()

        assertSame(first, second)
        assertSame(first, third)
        assertEquals(11, first.selectedSubscriptionId)

        val copiedWithNewSim = state.copy(selectedSubscriptionId = 22)
        val copiedState = copiedWithNewSim.toDualSimSelectionState()

        assertNotSame(first, copiedState)
        assertEquals(22, copiedState.selectedSubscriptionId)
        assertSame(copiedState, copiedWithNewSim.toDualSimSelectionState())
    }

    @Test
    fun `selectedSim and selectedSimChipLabel cache lookups and preserve fallback behavior`() {
        val sim1 = sampleSim(subscriptionId = 11, slotIndex = 0, carrier = "Jio")
        val sim2 = sampleSim(subscriptionId = 22, slotIndex = 1, carrier = "Airtel", isDefaultSms = true)
        val countingSims = CountingList(listOf(sim1, sim2))
        val exactMatchState =
            sampleUiState(
                messages = emptyList(),
                selectedMessageId = null,
                availableSims = countingSims,
                selectedSubscriptionId = 22,
                hasReadPhoneStatePermission = true,
            )

        assertEquals(sim2, exactMatchState.selectedSim)
        val scansAfterSelectedSim = countingSims.iteratorCalls
        assertEquals(1, scansAfterSelectedSim)
        repeat(5) {
            assertSame(sim2, exactMatchState.selectedSim)
        }
        assertEquals(scansAfterSelectedSim, countingSims.iteratorCalls)

        assertEquals("SIM 2 · Airtel", exactMatchState.selectedSimChipLabel)
        val scansAfterChipLabel = countingSims.iteratorCalls
        assertEquals(2, scansAfterChipLabel)
        repeat(5) {
            assertEquals("SIM 2 · Airtel", exactMatchState.selectedSimChipLabel)
        }
        assertEquals(scansAfterChipLabel, countingSims.iteratorCalls)

        val defaultFallbackState = exactMatchState.copy(selectedSubscriptionId = 999)
        assertEquals(sim2, defaultFallbackState.selectedSim)
        assertEquals("SIM 2 · Airtel", defaultFallbackState.selectedSimChipLabel)

        val firstSimFallbackState =
            exactMatchState.copy(
                availableSims = listOf(sim1, sim2.copy(isDefaultSms = false)),
                selectedSubscriptionId = 999,
            )
        assertEquals(sim1, firstSimFallbackState.selectedSim)
        assertEquals("SIM 1 · Jio", firstSimFallbackState.selectedSimChipLabel)

        val emptySimsState = exactMatchState.copy(availableSims = emptyList(), selectedSubscriptionId = -1)
        assertNull(emptySimsState.selectedSim)
        assertEquals(DualSimSelectionState.DEFAULT_SIM_LABEL, emptySimsState.selectedSimChipLabel)
    }

    @Test
    fun `selectedItem scans messages only once across repeated reads and recomputes on copy`() {
        val backing = (1..5).map { idx -> sampleMessage("msg-$idx") }
        val countingMessages = CountingList(backing)
        val state =
            sampleUiState(
                messages = countingMessages,
                selectedMessageId = "msg-2",
            )

        val firstRead = state.selectedItem
        assertSame(backing[1], firstRead)
        assertEquals(1, countingMessages.iteratorCalls)
        assertEquals(1, countingMessages.getCalls)

        repeat(10) {
            assertSame(firstRead, state.selectedItem)
        }
        assertEquals(1, countingMessages.iteratorCalls)
        assertEquals(1, countingMessages.getCalls)

        val copiedState = state.copy(selectedMessageId = "msg-3")
        assertSame(backing[2], copiedState.selectedItem)
        assertEquals(2, countingMessages.iteratorCalls)
    }

    @Test
    fun `selectedItem fast path avoids linear scan and preserves all fallback edge cases`() {
        val backing = (1..4).map { idx -> sampleMessage("msg-$idx") }
        val countingMessages = CountingList(backing)

        val lastSelectedState = sampleUiState(messages = countingMessages, selectedMessageId = "msg-4")
        repeat(5) {
            assertSame(backing.last(), lastSelectedState.selectedItem)
        }
        assertEquals(0, countingMessages.iteratorCalls)
        assertEquals(1, countingMessages.getCalls)

        val nullSelectedState = sampleUiState(messages = countingMessages, selectedMessageId = null)
        assertSame(backing.last(), nullSelectedState.selectedItem)
        assertEquals(0, countingMessages.iteratorCalls)

        val missingSelectedState = sampleUiState(messages = countingMessages, selectedMessageId = "missing-id")
        assertSame(backing.last(), missingSelectedState.selectedItem)
        assertEquals(1, countingMessages.iteratorCalls)

        val emptyNullState = sampleUiState(messages = emptyList(), selectedMessageId = null)
        assertNull(emptyNullState.selectedItem)

        val emptyWithIdState = sampleUiState(messages = emptyList(), selectedMessageId = "msg-1")
        assertNull(emptyWithIdState.selectedItem)
    }

    @Test
    fun `lazy body properties do not affect data class equality or hashCode`() {
        val messages = listOf(sampleMessage("msg-1"), sampleMessage("msg-2"))
        val sims = listOf(sampleSim(subscriptionId = 7, slotIndex = 0, carrier = "Vi", isDefaultSms = true))
        val evaluated =
            sampleUiState(
                messages = messages,
                selectedMessageId = "msg-1",
                availableSims = sims,
                selectedSubscriptionId = 7,
                hasReadPhoneStatePermission = true,
            )
        val unevaluated =
            sampleUiState(
                messages = messages,
                selectedMessageId = "msg-1",
                availableSims = sims,
                selectedSubscriptionId = 7,
                hasReadPhoneStatePermission = true,
            )

        assertEquals("msg-1", evaluated.selectedItem?.sms?.messageId)
        assertEquals("SIM 1 · Vi", evaluated.selectedSimChipLabel)
        assertEquals(7, evaluated.toDualSimSelectionState().selectedSubscriptionId)

        assertEquals(evaluated, unevaluated)
        assertEquals(evaluated.hashCode(), unevaluated.hashCode())
    }

    private class CountingList<T>(
        private val delegate: List<T>,
    ) : List<T> by delegate {
        var iteratorCalls: Int = 0
            private set
        var getCalls: Int = 0
            private set

        override fun get(index: Int): T {
            getCalls += 1
            return delegate[index]
        }

        override fun iterator(): Iterator<T> {
            iteratorCalls += 1
            return delegate.iterator()
        }
    }

    private companion object {
        fun sampleUiState(
            messages: List<EvaluatedSmsMessage>,
            selectedMessageId: String?,
            availableSims: List<ActiveSimSlot> = emptyList(),
            selectedSubscriptionId: Int = -1,
            hasReadPhoneStatePermission: Boolean = false,
        ): ConversationMoveUiState =
            ConversationMoveUiState(
                threadHeader =
                    TraiHeaderInfo(
                        rawSender = "+919999999999",
                        normalizedSender = "+919999999999",
                        suffix = TraiSuffix.NONE,
                        senderKind = SenderKind.PERSONAL_NUMBER,
                    ),
                messages = messages,
                selectedMessageId = selectedMessageId,
                availableSims = availableSims,
                selectedSubscriptionId = selectedSubscriptionId,
                hasReadPhoneStatePermission = hasReadPhoneStatePermission,
            )

        fun sampleSim(
            subscriptionId: Int,
            slotIndex: Int,
            carrier: String,
            isDefaultSms: Boolean = false,
        ): ActiveSimSlot =
            ActiveSimSlot(
                subscriptionId = subscriptionId,
                simSlotIndex = slotIndex,
                carrierName = carrier,
                displayName = carrier,
                isDefaultSms = isDefaultSms,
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
    }
}
