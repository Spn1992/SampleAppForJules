package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import android.telephony.SubscriptionManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN458ConversationRowRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sim1 =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = true,
            iconTintArgb = 0xFF00796B.toInt(),
        )

    private val sim2 =
        ActiveSimSlot(
            subscriptionId = 2,
            simSlotIndex = 1,
            carrierName = "Jio",
            displayName = "Jio",
            isDefaultSms = false,
            iconTintArgb = 0xFF3949AB.toInt(),
        )

    @After
    fun tearDown() {
        onConversationMessageRowComposedForTest = null
    }

    @Test
    fun buildConversationMessageEntries_precomputesSenderAttributionFallbackOrder() {
        val exactSender = "+1 (555) 111-2222"
        val normalizedOnlySender = "+1 (555) 333-4444"
        val normalizedKey = ActiveSimProvider.normalizePhoneKey(normalizedOnlySender)
        val rawFallbackSender = "+1 (555) 555-6666"
        val messages =
            listOf(
                sampleMessage("m1", " $exactSender ", "First from Alice", 1_760_000_001_000L),
                sampleMessage("m2", exactSender, "Second consecutive from Alice", 1_760_000_002_000L),
                sampleMessage("m3", normalizedOnlySender, "From Bob via normalized key", 1_760_000_003_000L),
                sampleMessage("m4", " $rawFallbackSender ", "From unknown sender", 1_760_000_004_000L),
                sampleMessage("m5", "   ", "Blank sender", 1_760_000_005_000L),
                sampleMessage("m6", exactSender, "Outbound reply", 1_760_000_006_000L),
            )
        val state =
            baseUiState(messages = messages, isGroupMmsThread = true).copy(
                senderDisplayNamesByAddress =
                    mapOf(
                        exactSender to "Alice Exact",
                        ActiveSimProvider.normalizePhoneKey(exactSender) to "Alice Normalized",
                        normalizedKey to "Bob Normalized",
                    ),
                outboundMetaByMessageId =
                    mapOf(
                        "m6" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/6",
                                status = OutboundMessageStatus.SENT,
                                subscriptionId = 1,
                                simLabel = "SIM 1",
                            ),
                    ),
            )

        val entries =
            buildConversationMessageEntries(state)
                .timelineItems
                .filterIsInstance<ConversationTimelineItem.MessageItem>()
                .map { it.entry }
                .associateBy { it.item.sms.messageId }

        assertEquals("Alice Exact", entries["m1"]?.senderAttributionLabel)
        assertNull("Consecutive incoming message from same sender must not repeat attribution", entries["m2"]?.senderAttributionLabel)
        assertEquals("Bob Normalized", entries["m3"]?.senderAttributionLabel)
        assertEquals(rawFallbackSender, entries["m4"]?.senderAttributionLabel)
        assertNull("Blank sender must resolve to null attribution", entries["m5"]?.senderAttributionLabel)
        assertNull("Outbound message must not carry incoming sender attribution", entries["m6"]?.senderAttributionLabel)
    }

    @Test
    fun buildConversationMessageEntries_precomputesMmsMetaSubIdAndDualSimLabels() {
        val mms2 = MmsMessageMeta(mmsId = 20L, subscriptionId = 2, simLabel = "MMS SIM 2")
        val mms3 = MmsMessageMeta(mmsId = 30L, subscriptionId = 2, simLabel = "MMS Fallback")
        val messages =
            listOf(
                sampleMessage("m1", "+15550001111", "Outbound on SIM 1", 1_760_000_001_000L),
                sampleMessage("m2", "+15550001111", "Incoming with map subId and label", 1_760_000_002_000L),
                sampleMessage("m3", "+15550001111", "Incoming with MMS fallback subId and label", 1_760_000_003_000L),
                sampleMessage("m4", "+15550001111", "Incoming with no subId", 1_760_000_004_000L),
            )
        val dualSimState =
            baseUiState(messages = messages).copy(
                availableSims = listOf(sim1, sim2),
                outboundMetaByMessageId =
                    mapOf(
                        "m1" to
                            OutboundMessageMeta(
                                providerUri = "content://sms/1",
                                status = OutboundMessageStatus.SENT,
                                subscriptionId = 1,
                                simLabel = "SIM 1",
                            ),
                    ),
                mmsMetaByMessageId = mapOf("m2" to mms2, "m3" to mms3),
                messageSubIdByMessageId = mapOf("m2" to 1),
                messageSimLabelByMessageId = mapOf("m2" to "SIM 1 Airtel", "m3" to "  "),
            )

        val dualEntries =
            buildConversationMessageEntries(dualSimState)
                .timelineItems
                .filterIsInstance<ConversationTimelineItem.MessageItem>()
                .map { it.entry }
                .associateBy { it.item.sms.messageId }

        assertEquals(1, dualEntries["m1"]?.messageSubId)
        assertNull(dualEntries["m1"]?.incomingSimLabel)

        assertEquals(mms2, dualEntries["m2"]?.mmsMeta)
        assertEquals(1, dualEntries["m2"]?.messageSubId)
        assertEquals("SIM 1 Airtel", dualEntries["m2"]?.incomingSimLabel)

        assertEquals(mms3, dualEntries["m3"]?.mmsMeta)
        assertEquals(2, dualEntries["m3"]?.messageSubId)
        assertEquals("MMS Fallback", dualEntries["m3"]?.incomingSimLabel)

        assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, dualEntries["m4"]?.messageSubId)
        assertNull(dualEntries["m4"]?.incomingSimLabel)

        val singleSimEntries =
            buildConversationMessageEntries(dualSimState.copy(availableSims = listOf(sim1)))
                .timelineItems
                .filterIsInstance<ConversationTimelineItem.MessageItem>()
                .map { it.entry }
                .associateBy { it.item.sms.messageId }

        assertNull("Single-SIM threads must suppress incoming SIM labels", singleSimEntries["m2"]?.incomingSimLabel)
        assertNull("Single-SIM threads must suppress incoming MMS SIM labels", singleSimEntries["m3"]?.incomingSimLabel)
    }

    @Test
    fun conversationRows_skipRecompositionOnDraftAndSheetUpdates() {
        val rowCompositions = ConcurrentHashMap<String, AtomicInteger>()
        onConversationMessageRowComposedForTest = { messageId ->
            rowCompositions.computeIfAbsent(messageId) { AtomicInteger(0) }.incrementAndGet()
        }

        var uiState by mutableStateOf(threeRowGroupDualSimState())
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = uiState)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Alice").assertIsDisplayed()
        composeRule.onNodeWithText("Bob").assertIsDisplayed()
        composeRule.onNodeWithText("Cara").assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sim_indicator_msg-1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sim_indicator_msg-2", useUnmergedTree = true).assertIsDisplayed()

        val initial1 = countFor(rowCompositions, "msg-1")
        val initial2 = countFor(rowCompositions, "msg-2")
        val initial3 = countFor(rowCompositions, "msg-3")
        assertTrue("Expected initial composition for all visible rows", initial1 > 0 && initial2 > 0 && initial3 > 0)

        composeRule.runOnIdle { uiState = uiState.copy(replyDraft = "Drafting a quick reply...") }
        composeRule.waitForIdle()
        assertRowCounts(rowCompositions, initial1, initial2, initial3, "replyDraft change")

        composeRule.runOnIdle {
            uiState = uiState.copy(activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR, selectedMessageId = "msg-2")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_bar").assertIsDisplayed()
        assertRowCounts(rowCompositions, initial1, initial2 + 1, initial3, "sheet open on msg-2")

        composeRule.runOnIdle {
            uiState = uiState.copy(activeSheetMode = ActiveSheetMode.NONE, selectedMessageId = null)
        }
        composeRule.waitForIdle()
        assertRowCounts(rowCompositions, initial1, initial2 + 2, initial3, "sheet close on msg-2")
    }

    @Test
    fun conversationRows_skipRecompositionOnSingleStarToggle() {
        val rowCompositions = ConcurrentHashMap<String, AtomicInteger>()
        onConversationMessageRowComposedForTest = { messageId ->
            rowCompositions.computeIfAbsent(messageId) { AtomicInteger(0) }.incrementAndGet()
        }

        var uiState by mutableStateOf(threeRowGroupDualSimState())
        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = uiState)
            }
        }
        composeRule.waitForIdle()

        val initial1 = countFor(rowCompositions, "msg-1")
        val initial2 = countFor(rowCompositions, "msg-2")
        val initial3 = countFor(rowCompositions, "msg-3")

        composeRule.runOnIdle { uiState = uiState.copy(starredMessageIds = setOf("msg-2")) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("starred_indicator_msg-2", useUnmergedTree = true).assertIsDisplayed()
        assertRowCounts(rowCompositions, initial1, initial2 + 1, initial3, "star msg-2")

        composeRule.runOnIdle { uiState = uiState.copy(starredMessageIds = emptySet()) }
        composeRule.waitForIdle()
        assertRowCounts(rowCompositions, initial1, initial2 + 2, initial3, "unstar msg-2")
    }

    @Test
    fun spamThread_suppressesEntityActionChipsWhenPrecomputed() {
        val message =
            sampleMessage(
                id = "msg-spam-1",
                sender = "+15559990000",
                body = "Your booking reference PNR AB12CD is confirmed",
                timestampMs = 1_760_000_001_000L,
            )
        var uiState by mutableStateOf(baseUiState(messages = listOf(message)).copy(isSpamThread = true))

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = uiState,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("copy_reference_code_chip_msg-spam-1", useUnmergedTree = true).assertDoesNotExist()

        composeRule.runOnIdle {
            uiState = uiState.copy(isSpamThread = false)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("copy_reference_code_chip_msg-spam-1", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("copy_reference_code_chip_msg-spam-1", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun lazyColumnItemsLambda_containsNoDirectStateReadsOrNormalizePhoneKeyCalls() {
        val sourceFile =
            listOf(
                File("src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/ConversationMoveRuleScreen.kt"),
                File("feature/inbox/src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/ConversationMoveRuleScreen.kt"),
            ).firstOrNull { it.isFile }
                ?: error("Could not locate ConversationMoveRuleScreen.kt")
        val content = sourceFile.readText()
        val startMarker = "is ConversationTimelineItem.MessageItem -> {"
        val endMarker = "// Requirement 2: Phishing banner"
        val startIdx = content.indexOf(startMarker)
        val endIdx = content.indexOf(endMarker, startIndex = startIdx)
        assertTrue("Expected MessageItem branch in LazyColumn items lambda", startIdx >= 0 && endIdx > startIdx)

        val messageItemBlock = content.substring(startIdx, endIdx)
        assertFalse(
            "LazyColumn MessageItem lambda must not read ConversationMoveUiState fields directly",
            Regex("""\bstate\.""").containsMatchIn(messageItemBlock),
        )
        assertFalse(
            "LazyColumn MessageItem lambda must not call ActiveSimProvider.normalizePhoneKey()",
            messageItemBlock.contains("normalizePhoneKey"),
        )
    }

    @Test
    fun buildConversationMessageEntries_computesMultiDaySeparatorsAndUnreadDividerInSinglePass() {
        val nowMs = System.currentTimeMillis()
        val oneDayMs = 86_400_000L
        val messages =
            listOf(
                sampleMessage("m1", "+15551000001", "Two days ago", nowMs - (2 * oneDayMs)),
                sampleMessage("m2", "+15551000001", "Yesterday first", nowMs - oneDayMs),
                sampleMessage("m3", "+15551000001", "No timestamp", 0L),
                sampleMessage("m4", "+15551000001", "Today unread 1", nowMs - 60_000L),
                sampleMessage("m5", "+15551000001", "Today unread 2", nowMs),
            )
        val state =
            baseUiState(messages = messages).copy(
                firstUnreadMessageId = "m4",
                unreadMessageCount = 2,
            )

        val listState = buildConversationMessageEntries(state)

        assertTrue("Multi-day thread must enable per-day separators", listState.usePerDaySeparators)
        val dayHeaders = listState.timelineItems.filterIsInstance<ConversationTimelineItem.DayHeader>()
        assertEquals(3, dayHeaders.size)
        assertTrue(dayHeaders[0].isFirst)
        assertEquals("Yesterday", dayHeaders[1].label)
        assertEquals("Today", dayHeaders[2].label)

        val unreadIndex =
            listState.timelineItems.indexOfFirst { it is ConversationTimelineItem.UnreadDivider }
        assertTrue("Expected unread divider in timeline", unreadIndex >= 0)
        val unreadDivider = listState.timelineItems[unreadIndex] as ConversationTimelineItem.UnreadDivider
        assertEquals(2, unreadDivider.unreadCount)
        val nextItem = listState.timelineItems[unreadIndex + 1] as ConversationTimelineItem.MessageItem
        assertEquals("m4", nextItem.entry.item.sms.messageId)
        assertTrue(nextItem.entry.isFirstInGroup)
    }

    @Test
    fun conversationScreen_offloadsLargeThreadAndResetsOnThreadSwitch() {
        val largeMessages =
            (1..72).map { index ->
                sampleMessage(
                    id = "large-$index",
                    sender = "+15551000001",
                    body = "Large thread message $index",
                    timestampMs = 1_760_000_000_000L + (index * 1_000L),
                )
            }
        var uiState by mutableStateOf(baseUiState(messages = largeMessages))

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = uiState)
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("Large thread message 72").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Large thread message 72").assertIsDisplayed()

        composeRule.runOnIdle {
            uiState = uiState.copy(firstUnreadMessageId = "large-72", unreadMessageCount = 1)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Large thread message 72").assertIsDisplayed()

        val threadBMessages =
            listOf(
                sampleMessage("thread-b-1", "+15552000002", "Fresh thread B message", 1_760_100_000_000L),
            )
        composeRule.runOnIdle {
            uiState =
                uiState.copy(
                    threadHeader = TraiHeaderParser.parse("+15552000002"),
                    contactDisplayName = "Bob",
                    messages = threadBMessages,
                    firstUnreadMessageId = null,
                    unreadMessageCount = 0,
                )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Fresh thread B message").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Large thread message 72").fetchSemanticsNodes().isEmpty())
    }

    private fun sampleMessage(
        id: String,
        sender: String,
        body: String,
        timestampMs: Long,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = timestampMs,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.95,
                    traiHeader = header,
                    phishingBanner = null,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule_personal",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal sender",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule_personal",
                            winningSignalSummary = "Personal conversation",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }

    private fun threeRowGroupDualSimState(): ConversationMoveUiState {
        val messages =
            listOf(
                sampleMessage("msg-1", "+15551000001", "First visible message", 1_760_000_001_000L),
                sampleMessage("msg-2", "+15551000002", "Second visible message", 1_760_000_002_000L),
                sampleMessage("msg-3", "+15551000003", "Third visible message", 1_760_000_003_000L),
            )
        return baseUiState(messages = messages, isGroupMmsThread = true).copy(
            availableSims = listOf(sim1, sim2),
            senderDisplayNamesByAddress =
                mapOf(
                    "+15551000001" to "Alice",
                    "+15551000002" to "Bob",
                    "+15551000003" to "Cara",
                ),
            messageSubIdByMessageId = mapOf("msg-1" to 1, "msg-2" to 2, "msg-3" to 1),
            messageSimLabelByMessageId = mapOf("msg-1" to "SIM 1", "msg-2" to "SIM 2", "msg-3" to "SIM 1"),
        )
    }

    private fun countFor(
        counts: Map<String, AtomicInteger>,
        messageId: String,
    ): Int = counts[messageId]?.get() ?: 0

    private fun assertRowCounts(
        counts: Map<String, AtomicInteger>,
        expected1: Int,
        expected2: Int,
        expected3: Int,
        reason: String,
    ) {
        assertEquals("msg-1 count mismatch ($reason)", expected1, countFor(counts, "msg-1"))
        assertEquals("msg-2 count mismatch ($reason)", expected2, countFor(counts, "msg-2"))
        assertEquals("msg-3 count mismatch ($reason)", expected3, countFor(counts, "msg-3"))
    }

    private fun baseUiState(
        messages: List<EvaluatedSmsMessage>,
        isGroupMmsThread: Boolean = false,
    ): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+15551000001"),
            contactDisplayName = if (isGroupMmsThread) "Project Group" else "Alice",
            messages = messages,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            isGroupMmsThread = isGroupMmsThread,
        )
}
