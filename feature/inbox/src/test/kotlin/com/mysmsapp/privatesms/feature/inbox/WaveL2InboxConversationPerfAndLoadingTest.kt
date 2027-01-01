package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.provider.Telephony
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.component.JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveL2InboxConversationPerfAndLoadingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `ConversationMoveRuleScreen renders loading skeleton and suppresses Today pill while isInitialLoading`() {
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                dateLabel = "Today",
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isInitialLoading = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_loading_skeleton").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_empty_state").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_date_separator").assertDoesNotExist()
    }

    @Test
    fun `ConversationMoveRuleScreen renders centered empty state and suppresses Today pill when thread is empty`() {
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                dateLabel = "Today",
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isInitialLoading = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_empty_state")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_conversation_empty_title), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText(context.getString(R.string.inbox_conversation_empty_body), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_date_separator").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_loading_skeleton").assertDoesNotExist()
    }

    @Test
    fun `ConversationMoveRuleScreen opens at newest message, pins new arrivals, and triggers pagination near top`() {
        val now = 1_710_000_000_000L
        val initialMessages =
            (1..25).map { idx ->
                sampleEvaluated(
                    id = "msg-$idx",
                    body = "Conversation line number $idx with enough content to fill vertical space.",
                    timestampEpochMs = now + idx * 60_000L,
                )
            }
        var loadOlderCount = 0
        var uiState by mutableStateOf(
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = initialMessages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                hasMoreOlderMessages = true,
                isInitialLoading = false,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = uiState,
                    onLoadOlderMessages = { loadOlderCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        // Opens directly at the newest message (bottom) with no jump-to-latest button visible.
        composeRule
            .onNodeWithText("Conversation line number 25 with enough content to fill vertical space.")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertDoesNotExist()
        assertEquals(0, loadOlderCount)

        // New message arrives while pinned at the bottom: newest message remains displayed.
        val newest =
            sampleEvaluated(
                id = "msg-26",
                body = "Fresh arrival message 26 at bottom.",
                timestampEpochMs = now + 26 * 60_000L,
            )
        uiState = uiState.copy(messages = initialMessages + newest)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Fresh arrival message 26 at bottom.").assertIsDisplayed()

        // Scroll toward older messages (high index in reversed layout) and swipe down to trigger load-older.
        composeRule.onNodeWithTag("conversation_message_list").performScrollToIndex(22)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_message_list").performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertTrue("Expected onLoadOlderMessages to trigger near high-index top end", loadOlderCount >= 1)

        // Clicking jump-to-latest returns to index 0 (newest message).
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Fresh arrival message 26 at bottom.").assertIsDisplayed()
    }

    @Test
    fun `ConversationMoveRuleScreen anchors to ConversationUnreadDivider when firstUnreadMessageId is set`() {
        val now = 1_710_000_000_000L
        val messages =
            (1..25).map { idx ->
                sampleEvaluated(
                    id = "msg-$idx",
                    body = "Unread anchor test message #$idx with realistic body text.",
                    timestampEpochMs = now + idx * 60_000L,
                )
            }
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                firstUnreadMessageId = "msg-4",
                unreadMessageCount = 22,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_unread_divider").assertIsDisplayed()
        composeRule.onNodeWithText("22 unread messages").assertIsDisplayed()
        composeRule
            .onNodeWithText("Unread anchor test message #4 with realistic body text.")
            .assertIsDisplayed()
        val dividerBounds = composeRule.onNodeWithTag("conversation_unread_divider").getUnclippedBoundsInRoot()
        val firstUnreadBounds =
            composeRule
                .onNodeWithText("Unread anchor test message #4 with realistic body text.")
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Expected unread divider (${dividerBounds.top}) above first unread message (${firstUnreadBounds.top})",
            dividerBounds.bottom <= firstUnreadBounds.top,
        )
    }

    @Test
    fun `ConversationMoveRuleScreen keeps short unread thread anchored at bottom with divider visible above`() {
        val now = 1_710_000_000_000L
        val messages =
            listOf(
                sampleEvaluated(id = "msg-1", body = "Older read message", timestampEpochMs = now),
                sampleEvaluated(id = "msg-2", body = "First short unread message", timestampEpochMs = now + 60_000L),
                sampleEvaluated(id = "msg-3", body = "Second short unread message", timestampEpochMs = now + 120_000L),
            )
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                firstUnreadMessageId = "msg-2",
                unreadMessageCount = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_unread_divider").assertIsDisplayed()
        composeRule.onNodeWithText("First short unread message").assertIsDisplayed()
        composeRule.onNodeWithText("Second short unread message").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertDoesNotExist()
    }

    @Test
    fun `ConversationMoveRuleScreen hides jump-to-latest under two-item threshold and shows past threshold`() {
        val now = 1_710_000_000_000L
        val messages =
            (1..25).map { idx ->
                sampleEvaluated(
                    id = "msg-$idx",
                    body = "Threshold scroll test message #$idx with enough text to occupy vertical space.",
                    timestampEpochMs = now + idx * 60_000L,
                )
            }
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isInitialLoading = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        // Scrolling upward by less than two items with zero unread below must not mount the jump button.
        composeRule.onNodeWithTag("conversation_message_list").performScrollToIndex(1)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertDoesNotExist()

        // Scrolling past the 2-item threshold mounts the jump button, and clicking returns to index 0.
        composeRule.onNodeWithTag("conversation_message_list").performScrollToIndex(4)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertDoesNotExist()
    }

    @Test
    fun `ConversationMoveRuleScreen jump-to-latest badge tracks inbound arrivals, excludes scheduled, and resets on click`() {
        val now = 1_710_000_000_000L
        val initialMessages =
            (1..25).map { idx ->
                sampleEvaluated(
                    id = "msg-$idx",
                    body = "Badge test message number $idx with enough text to fill vertical space.",
                    timestampEpochMs = now + idx * 60_000L,
                )
            }
        var uiState by mutableStateOf(
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = initialMessages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                isInitialLoading = false,
            ),
        )
        composeRule.setContent { MySmsTheme { ConversationMoveRuleScreen(state = uiState) } }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_message_list").performScrollToIndex(20)
        composeRule.waitForIdle()
        assertJumpToLatestBadgeState(expectedCount = 0)

        val inbound1 = sampleEvaluated("msg-26", "Newly arrived inbound 26 while scrolled up.", now + 26 * 60_000L)
        uiState = uiState.copy(messages = initialMessages + inbound1)
        composeRule.waitForIdle()
        assertJumpToLatestBadgeState(expectedCount = 1, expectedBadgeLabel = "1")

        val inbound2 = sampleEvaluated("msg-27", "Newly arrived inbound 27 while scrolled up.", now + 27 * 60_000L)
        val pendingScheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "sched-exclude-1",
                bodyText = "Scheduled outbound message",
                scheduledForEpochMillis = now + 3_600_000L,
            )
        uiState =
            uiState.copy(
                messages = initialMessages + inbound1 + inbound2,
                pendingScheduledMessages = listOf(pendingScheduled),
            )
        composeRule.mainClock.advanceTimeBy(JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS)
        composeRule.waitForIdle()
        assertJumpToLatestBadgeState(expectedCount = 2, expectedBadgeLabel = "2")

        composeRule.onNodeWithTag("conversation_jump_to_latest_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertDoesNotExist()

        composeRule.onNodeWithTag("conversation_message_list").performScrollToIndex(20)
        composeRule.waitForIdle()
        assertJumpToLatestBadgeState(expectedCount = 0)
    }

    private fun assertJumpToLatestBadgeState(
        expectedCount: Int,
        expectedBadgeLabel: String? = null,
    ) {
        val expectedCd =
            if (expectedCount > 0) {
                context.resources.getQuantityString(R.plurals.inbox_jump_to_latest_unread_cd, expectedCount, expectedCount)
            } else {
                context.getString(R.string.inbox_jump_to_latest_cd)
            }
        composeRule
            .onNodeWithTag("conversation_jump_to_latest_button")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertContentDescriptionEquals(expectedCd)
        if (expectedCount > 0) {
            val expectedAnnouncement =
                context.resources.getQuantityString(
                    DesignSystemR.plurals.jump_to_latest_unread_announcement,
                    expectedCount,
                    expectedCount,
                )
            composeRule
                .onNode(
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                        hasContentDescription(expectedAnnouncement),
                ).assertExists()
                .assertHasNoClickAction()
            composeRule.onNodeWithTag("conversation_jump_to_latest_badge").assertIsDisplayed()
            val label = expectedBadgeLabel ?: expectedCount.toString()
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithText(label, useUnmergedTree = false).assertDoesNotExist()
        } else {
            composeRule.onNodeWithTag("conversation_jump_to_latest_badge").assertDoesNotExist()
        }
    }

    @Test
    fun `ConversationMoveRuleScreen jump-to-latest badge caps display at 999+ and resets on click`() {
        val now = 1_710_000_000_000L
        val messages =
            (1..1_040).map { idx ->
                sampleEvaluated(
                    id = "msg-$idx",
                    body = "Unread cap test message #$idx",
                    timestampEpochMs = now + idx * 1_000L,
                )
            }
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                firstUnreadMessageId = "msg-20",
                unreadMessageCount = 1_021,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("conversation_jump_to_latest_button").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("conversation_unread_divider").assertIsDisplayed()
        composeRule.onNodeWithText("Unread cap test message #20").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_jump_to_latest_badge").assertIsDisplayed()
        composeRule.onNodeWithText("999+", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("999+", useUnmergedTree = false).assertDoesNotExist()

        composeRule.onNodeWithTag("conversation_jump_to_latest_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_jump_to_latest_button").assertDoesNotExist()
    }

    @Test
    fun `LiveConversationViewModel toggles isInitialLoading across bind lifecycle for non-empty and empty threads`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            val recordsByThread =
                mapOf(
                    10L to
                        listOf(
                            ThreadSmsRecord(
                                providerId = 1L,
                                threadId = 10L,
                                address = "+919820144120",
                                body = "Hello there",
                                timestampEpochMs = 1_710_000_000_000L,
                                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                                isRead = true,
                                subId = 1,
                            ),
                        ),
                    11L to emptyList(),
                )
            val repo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> {
                        if (threadId == 10L) gate.await()
                        return recordsByThread[threadId].orEmpty()
                    }

                    override suspend fun resolveThreadId(address: String): Long = 10L

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0

                    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                }
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    ioDispatcher = Dispatchers.Default,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = 10L)
            assertTrue("Expected isInitialLoading=true while initial thread load is in flight", vm.uiState.value.isInitialLoading)

            gate.complete(Unit)
            waitUntil { !vm.uiState.value.isInitialLoading && vm.uiState.value.messages.size == 1 }
            assertFalse(vm.uiState.value.isInitialLoading)

            vm.bindConversation(senderAddress = "+919820144121", threadId = 11L)
            waitUntil {
                !vm.uiState.value.isInitialLoading &&
                    vm.uiState.value.messages
                        .isEmpty()
            }
            assertFalse(vm.uiState.value.isInitialLoading)
            assertTrue(
                vm.uiState.value.messages
                    .isEmpty(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `observePendingScheduledMessages uses parts-free conversation query for resolved thread and deduplicates emissions`() =
        runBlocking {
            val now = 1_710_000_000_000L
            val matchingFallback =
                sampleScheduledEntity("sched-match-1", -1L, "+91 98201-44120", "See you tomorrow!", now + 3_600_000L)
            val unrelatedOtherThread =
                sampleScheduledEntity(
                    "sched-other-1",
                    999L,
                    "+919999999999",
                    "Unrelated thread message",
                    now + 7_200_000L,
                )
            val flow = MutableStateFlow(listOf(matchingFallback))
            val spy =
                createSpyScheduledDao(
                    flow = flow,
                    expectedConversationId = 42L,
                    expectedNormalizedRecipient = "+919820144120",
                )
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(42L), 42L),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    ioDispatcher = Dispatchers.Default,
                    draftSaveDebounceMs = 0L,
                    scheduledMessageLedgerDao = spy.dao,
                )

            val pendingEmissions = CopyOnWriteArrayList<List<InlineScheduledMessageUiModel>>()
            val collectorJob =
                launch(Dispatchers.Unconfined) {
                    var lastList: List<InlineScheduledMessageUiModel>? = null
                    vm.uiState.collect { state ->
                        if (state.pendingScheduledMessages !== lastList) {
                            lastList = state.pendingScheduledMessages
                            pendingEmissions += state.pendingScheduledMessages
                        }
                    }
                }

            try {
                vm.bindConversation(senderAddress = "+919820144120", threadId = 42L)
                waitUntil { vm.uiState.value.pendingScheduledMessages.size == 1 }
                assertEquals(0, spy.withPartsCalls.get())
                assertEquals(1, spy.conversationQueryCalls.get())
                assertEquals(0, spy.recipientQueryCalls.get())
                assertEquals(0, spy.stateQueryCalls.get())
                assertEquals(
                    "sched-match-1",
                    vm.uiState.value.pendingScheduledMessages
                        .single()
                        .scheduleUuid,
                )

                val emissionsBeforeUnrelated = pendingEmissions.size
                flow.value = listOf(matchingFallback.copy(updatedAtEpochMillis = now + 500L), unrelatedOtherThread)
                delay(80L)
                assertEquals(
                    "Unrelated scheduled table writes should not trigger redundant pendingScheduledMessages emissions",
                    emissionsBeforeUnrelated,
                    pendingEmissions.size,
                )
            } finally {
                collectorJob.cancel()
                vm.viewModelScope.cancel()
                waitUntil { vm.viewModelScope.coroutineContext[Job]?.isCompleted != false }
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `observePendingScheduledMessages excludes vaulted formatted addresses and group MMS via Room SQL`() =
        runBlocking {
            val now = 1_710_000_000_000L
            val db =
                com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
                    .buildInMemoryForTest(context)
            try {
                db.vaultTrashDao().upsertVaultedThread(
                    com.mysmsapp.privatesms.core.database.VaultedThreadEntity(
                        threadId = 42L,
                        normalizedAddressKey = "+15550100123",
                        lockedAtMillis = now,
                    ),
                )
                val dao = db.scheduledMessageLedgerDao()
                dao.upsertMessage(
                    sampleScheduledEntity("vaulted-formatted", 0L, "+1 (555) 010-0123", "Secret formatted", now + 60_000L),
                )
                dao.upsertMessage(
                    sampleScheduledEntity("vaulted-group", 77L, "+15550199999", "Secret group", now + 60_000L).copy(
                        isMms = true,
                        groupRecipientsJson =
                            com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
                                .encode(listOf("+15550199999", "+1 (555) 010-0123")),
                    ),
                )
                dao.upsertMessage(
                    sampleScheduledEntity("public-control", 77L, "+15550199999", "Public control", now + 120_000L),
                )

                val vm =
                    LiveConversationViewModel(
                        scopedInboxRepository = scopedRepository,
                        telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(77L), 77L),
                        outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                        ioDispatcher = Dispatchers.Default,
                        draftSaveDebounceMs = 0L,
                        scheduledMessageLedgerDao = dao,
                    )

                val unresolvedVaultedVm =
                    LiveConversationViewModel(
                        scopedInboxRepository = scopedRepository,
                        telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(emptyList(), -1L),
                        outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                        ioDispatcher = Dispatchers.Default,
                        draftSaveDebounceMs = 0L,
                        scheduledMessageLedgerDao = dao,
                    )

                try {
                    vm.bindConversation(senderAddress = "+15550199999", threadId = 77L)
                    waitUntil { vm.uiState.value.pendingScheduledMessages.size == 1 }
                    assertEquals(
                        listOf("public-control"),
                        vm.uiState.value.pendingScheduledMessages
                            .map { it.scheduleUuid },
                    )

                    unresolvedVaultedVm.bindConversation(senderAddress = "+1 (555) 010-0123", threadId = -1L)
                    delay(150L)
                    assertTrue(
                        "Vaulted formatted recipient must never surface in LiveConversationViewModel",
                        unresolvedVaultedVm.uiState.value.pendingScheduledMessages
                            .isEmpty(),
                    )
                } finally {
                    vm.viewModelScope.cancel()
                    unresolvedVaultedVm.viewModelScope.cancel()
                    waitUntil {
                        vm.viewModelScope.coroutineContext[Job]?.isCompleted != false &&
                            unresolvedVaultedVm.viewModelScope.coroutineContext[Job]?.isCompleted != false
                    }
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun `observePendingScheduledMessages uses parts-free state query for unresolved thread with recipient fallback`() =
        runBlocking {
            val now = 1_710_000_000_000L
            val matchingFallback =
                sampleScheduledEntity("sched-unresolved-1", -1L, "+91 98201-44120", "Draft for new chat", now + 3_600_000L)
            val otherRecipient =
                sampleScheduledEntity("sched-other-2", -1L, "+919999999999", "Someone else", now + 7_200_000L)
            val flow = MutableStateFlow(listOf(matchingFallback, otherRecipient))
            val spy =
                createSpyScheduledDao(
                    flow = flow,
                    expectedNormalizedRecipient = "+919820144120",
                )
            val unresolvedRepo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = emptyList()

                    override suspend fun resolveThreadId(address: String): Long = -1L

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0

                    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                }
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = unresolvedRepo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    ioDispatcher = Dispatchers.Default,
                    draftSaveDebounceMs = 0L,
                    scheduledMessageLedgerDao = spy.dao,
                )

            vm.bindConversation(senderAddress = "+919820144120", threadId = -1L)
            waitUntil { vm.uiState.value.pendingScheduledMessages.size == 1 }
            assertEquals(0, spy.withPartsCalls.get())
            assertEquals(0, spy.conversationQueryCalls.get())
            assertEquals(1, spy.recipientQueryCalls.get())
            assertEquals(0, spy.stateQueryCalls.get())
            assertEquals(
                "sched-unresolved-1",
                vm.uiState.value.pendingScheduledMessages
                    .single()
                    .scheduleUuid,
            )

            // Unresolved thread with empty sender must return emptyList without querying the DAO
            vm.bindConversation(senderAddress = "", threadId = -1L)
            waitUntil {
                vm.uiState.value.pendingScheduledMessages
                    .isEmpty()
            }
            assertEquals(0, spy.conversationQueryCalls.get())
            assertEquals(1, spy.recipientQueryCalls.get())
            assertEquals(0, spy.stateQueryCalls.get())
        }

    private data class SpyScheduledDao(
        val dao: ScheduledMessageLedgerDao,
        val withPartsCalls: AtomicInteger,
        val conversationQueryCalls: AtomicInteger,
        val recipientQueryCalls: AtomicInteger,
        val stateQueryCalls: AtomicInteger,
    )

    private fun createSpyScheduledDao(
        flow: Flow<List<ScheduledMessageEntity>>,
        expectedConversationId: Long? = null,
        expectedNormalizedRecipient: String? = null,
    ): SpyScheduledDao {
        val withPartsCalls = AtomicInteger(0)
        val conversationQueryCalls = AtomicInteger(0)
        val recipientQueryCalls = AtomicInteger(0)
        val stateQueryCalls = AtomicInteger(0)
        val dao =
            object : ScheduledMessageLedgerDao by db.scheduledMessageLedgerDao() {
                override fun observeWithPartsByStates(states: List<String>): Flow<List<ScheduledMessageWithParts>> {
                    withPartsCalls.incrementAndGet()
                    error("observeWithPartsByStates must not be called by LiveConversationViewModel")
                }

                override fun observeScheduledMessagesForConversation(
                    state: String,
                    conversationId: Long,
                    normalizedRecipientAddress: String,
                ): Flow<List<ScheduledMessageEntity>> {
                    conversationQueryCalls.incrementAndGet()
                    assertEquals(ScheduledMessageState.SCHEDULED.name, state)
                    expectedConversationId?.let { assertEquals(it, conversationId) }
                    expectedNormalizedRecipient?.let { assertEquals(it, normalizedRecipientAddress) }
                    return flow
                }

                override fun observeScheduledMessagesForRecipient(
                    state: String,
                    normalizedRecipientAddress: String,
                ): Flow<List<ScheduledMessageEntity>> {
                    recipientQueryCalls.incrementAndGet()
                    assertEquals(ScheduledMessageState.SCHEDULED.name, state)
                    expectedNormalizedRecipient?.let { assertEquals(it, normalizedRecipientAddress) }
                    return flow
                }

                override fun observeScheduledMessagesByState(state: String): Flow<List<ScheduledMessageEntity>> {
                    stateQueryCalls.incrementAndGet()
                    assertEquals(ScheduledMessageState.SCHEDULED.name, state)
                    return flow
                }
            }
        return SpyScheduledDao(dao, withPartsCalls, conversationQueryCalls, recipientQueryCalls, stateQueryCalls)
    }

    private fun sampleScheduledEntity(
        scheduleUuid: String,
        conversationId: Long,
        recipientAddress: String,
        bodyText: String,
        scheduledForEpochMillis: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = scheduleUuid,
            conversationId = conversationId,
            recipientAddress = recipientAddress,
            recipientDisplayName = "Contact",
            bodyText = bodyText,
            subId = 1,
            simLabel = "SIM 1",
            scheduledForEpochMillis = scheduledForEpochMillis,
            state = ScheduledMessageState.SCHEDULED.name,
            exactAlarmGranted = true,
            attemptCount = 0,
            createdAtEpochMillis = scheduledForEpochMillis - 3_600_000L,
            updatedAtEpochMillis = scheduledForEpochMillis - 3_600_000L,
        )

    private fun sampleInboxSmsRecord(
        providerId: Long,
        threadId: Long,
        address: String,
        body: String,
        timestampEpochMs: Long,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = threadId,
            address = address,
            body = body,
            timestampEpochMs = timestampEpochMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            isRead = true,
            subId = 1,
        )

    @Test
    fun `narrowed evaluationMutex allows fast thread B switch while thread A is blocked in contacts IPC`() =
        runBlocking {
            val threadAContactsStarted = CompletableDeferred<Unit>()
            val releaseThreadAContacts = CompletableDeferred<Unit>()
            val contactsResolver =
                object : ContactsResolver by EmptyContactsResolver {
                    override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                        if (addresses.any { it.contains("1111111111") }) {
                            threadAContactsStarted.complete(Unit)
                            runBlocking { releaseThreadAContacts.await() }
                        }
                        return addresses.associateWith { false }
                    }
                }
            val recordsByThread =
                mapOf(
                    100L to listOf(sampleInboxSmsRecord(1L, 100L, "+911111111111", "Thread A message", 1_710_000_000_000L)),
                    200L to listOf(sampleInboxSmsRecord(2L, 200L, "+912222222222", "Thread B message", 1_710_000_060_000L)),
                )
            val repo =
                object : TelephonyThreadRepository {
                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = recordsByThread[threadId].orEmpty()

                    override suspend fun resolveThreadId(address: String): Long = if (address.contains("1111111111")) 100L else 200L

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0

                    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                }
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = repo,
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    contactsResolver = contactsResolver,
                    ioDispatcher = Dispatchers.Default,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = "+911111111111", threadId = 100L)
            waitUntil { threadAContactsStarted.isCompleted }

            // Switch to thread B while thread A is suspended in ContactsProvider IPC.
            vm.bindConversation(senderAddress = "+912222222222", threadId = 200L)
            waitUntil {
                !vm.uiState.value.isInitialLoading &&
                    vm.uiState.value.messages
                        .singleOrNull()
                        ?.sms
                        ?.body == "Thread B message"
            }

            // Unblock thread A; its stale generation must not overwrite thread B.
            releaseThreadAContacts.complete(Unit)
            delay(80L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "Thread B message",
                vm.uiState.value.messages
                    .single()
                    .sms.body,
            )
        }

    @Test
    fun `TapbackTimelineFolder preserves exact semantics for duplicates, blanks, folded tapbacks, short prefixes, and attachments`() {
        val messages =
            listOf(
                sampleEvaluated("dup1", "Same text", 1_000L),
                sampleEvaluated("blank", "   ", 2_000L),
                sampleEvaluated("dup2", "Same   text", 3_000L),
                sampleEvaluated("r-dup", "Liked \"Same text\"", 4_000L),
                sampleEvaluated("r-folded", "Loved \"Liked \\\"Same text\\\"\"", 5_000L),
                sampleEvaluated("amb1", "Hi there", 6_000L),
                sampleEvaluated("amb2", "Hi friend", 7_000L),
                sampleEvaluated("r-amb", "Liked \"Hi…\"", 8_000L),
                sampleEvaluated("ok1", "Yo buddy", 9_000L),
                sampleEvaluated("ok2", "Yo  buddy", 10_000L),
                sampleEvaluated("r-ok", "Loved \"Yo…\"", 11_000L),
                sampleEvaluated("img1", "", 12_000L),
                sampleEvaluated("img2", "", 13_000L),
                sampleEvaluated("afterImg", "Check this out", 14_000L),
                sampleEvaluated("r-img", "Laughed at an image", 15_000L),
            )
        val mmsMeta =
            mapOf(
                "img1" to sampleMmsImageMeta(mmsId = 1L, filename = "a.jpg"),
                "img2" to sampleMmsImageMeta(mmsId = 2L, filename = "b.jpg"),
            )

        val folded =
            foldSmsTapbackReactions(
                messages = messages,
                outboundMetaByMessageId = emptyMap(),
                mmsMetaByMessageId = mmsMeta,
                enabled = true,
            )

        assertNull(folded.reactionsByMessageId["dup1"])
        assertEquals("👍", folded.reactionsByMessageId["dup2"]?.single()?.emoji)
        assertTrue("Ambiguous short prefix tapback must remain visible", folded.visibleMessages.any { it.sms.messageId == "r-amb" })
        assertNull(folded.reactionsByMessageId["ok1"])
        assertEquals("❤️", folded.reactionsByMessageId["ok2"]?.single()?.emoji)
        assertNull(folded.reactionsByMessageId["img1"])
        assertEquals("😂", folded.reactionsByMessageId["img2"]?.single()?.emoji)
    }

    @Test
    fun `TapbackTimelineFolder folds 1000 messages and 100 exact tapbacks efficiently`() {
        val largeMessages =
            buildList {
                for (i in 1..1_000) {
                    add(sampleEvaluated("m-$i", "Message body number $i", i * 1_000L))
                }
                for (i in 1..100) {
                    add(sampleEvaluated("t-$i", "Liked \"Message body number ${i * 10}\"", 2_000_000L + i))
                }
            }
        val largeFolded =
            foldSmsTapbackReactions(
                messages = largeMessages,
                outboundMetaByMessageId = emptyMap(),
                enabled = true,
            )
        assertEquals(1_000, largeFolded.visibleMessages.size)
        assertEquals(100, largeFolded.reactionsByMessageId.size)
    }

    @Test
    fun `TapbackTimelineFolder lazy prefix index matches truncated quotes and preserves short-prefix ambiguity`() {
        val messages =
            listOf(
                sampleEvaluated("m-long-1", "Project launch checklist item one", 1_000L),
                sampleEvaluated("m-long-2", "Project launch checklist item two", 2_000L),
                sampleEvaluated("m-case", "project launch checklist lowercase", 3_000L),
                sampleEvaluated("t-long", "Liked \"Project launch checklist...\"", 4_000L),
                sampleEvaluated("m-short-a", "Ok sure", 5_000L),
                sampleEvaluated("m-short-b", "Ok thanks", 6_000L),
                sampleEvaluated("t-short-amb", "Loved \"Ok…\"", 7_000L),
                sampleEvaluated("m-short-c1", "Yep!", 8_000L),
                sampleEvaluated("m-short-c2", "Yep!", 9_000L),
                sampleEvaluated("t-short-ok", "Emphasized \"Yep…\"", 10_000L),
            )

        val folded =
            foldSmsTapbackReactions(
                messages = messages,
                outboundMetaByMessageId = emptyMap(),
                enabled = true,
            )

        assertNull("Older matching long body must not receive reaction", folded.reactionsByMessageId["m-long-1"])
        assertEquals("👍", folded.reactionsByMessageId["m-long-2"]?.single()?.emoji)
        assertNull("Case-mismatched body must not match", folded.reactionsByMessageId["m-case"])
        assertTrue(
            "Ambiguous <4-char truncated prefix must stay visible",
            folded.visibleMessages.any { it.sms.messageId == "t-short-amb" },
        )
        assertNull(folded.reactionsByMessageId["m-short-c1"])
        assertEquals("‼️", folded.reactionsByMessageId["m-short-c2"]?.single()?.emoji)
    }

    @Test
    fun `buildConversationMessageEntries microbenchmark on 500 and 2000 messages with 50 truncated tapbacks`() {
        val oneDayMs = 86_400_000L
        val baseTs = 1_760_000_000_000L
        for (messageCount in listOf(500, 2_000)) {
            val messages =
                buildList(messageCount + 50) {
                    for (i in 1..messageCount) {
                        val dayOffset = (i / 100) * oneDayMs
                        add(
                            sampleEvaluated(
                                id = "bench-$messageCount-$i",
                                body = "Unique message prefix $i with extra body text for truncation testing",
                                timestampEpochMs = baseTs + dayOffset + (i * 1_000L),
                            ),
                        )
                    }
                    val step = messageCount / 50
                    for (t in 1..50) {
                        val targetIndex = t * step
                        add(
                            sampleEvaluated(
                                id = "tap-$messageCount-$t",
                                body = "Liked \"Unique message prefix $targetIndex with extra…\"",
                                timestampEpochMs = baseTs + (6 * oneDayMs) + (t * 1_000L),
                            ),
                        )
                    }
                }
            val uiState =
                ConversationMoveUiState(
                    threadHeader = TraiHeaderParser.parse("+919820144120"),
                    messages = messages,
                    selectedMessageId = null,
                    activeSheetMode = ActiveSheetMode.NONE,
                    showIphoneReactionsAsEmoji = true,
                )

            val startNs = System.nanoTime()
            val result = buildConversationMessageEntries(uiState)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            val messageItems = result.timelineItems.filterIsInstance<ConversationTimelineItem.MessageItem>()
            assertEquals(messageCount, messageItems.size)
            assertEquals(50, result.reactionRecordsByMessageId.size)
            assertTrue(result.usePerDaySeparators)
            assertTrue(
                "Expected buildConversationMessageEntries($messageCount msgs + 50 truncated tapbacks) < 5000ms, took ${elapsedMs}ms",
                elapsedMs < 5_000L,
            )
        }
    }

    private fun sampleMmsImageMeta(
        mmsId: Long,
        filename: String,
    ): MmsMessageMeta =
        MmsMessageMeta(
            mmsId = mmsId,
            parts =
                listOf(
                    ThreadMmsPart(
                        partId = mmsId,
                        contentType = "image/jpeg",
                        partUri = Uri.parse("content://mms/part/$mmsId"),
                        filename = filename,
                    ),
                ),
        )

    @Test
    fun `loadRestoredChatSettings batches triage flags via getByThreadKeys and queries deduplicated metadata concurrently`() =
        runBlocking {
            val threadId = 77L
            val sender = "+919820144120"
            val now = System.currentTimeMillis()
            val futureSnooze = now + 3_600_000L

            val singleTriageCalls = AtomicInteger(0)
            val batchTriageCalls = AtomicInteger(0)
            val realTriageDao = db.threadTriageStateDao()
            val triageDao =
                object : ThreadTriageStateDao by realTriageDao {
                    override suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity? {
                        singleTriageCalls.incrementAndGet()
                        return realTriageDao.getByThreadKey(threadKey)
                    }

                    override suspend fun getByThreadKeys(threadKeys: List<String>): List<ThreadTriageStateEntity> {
                        batchTriageCalls.incrementAndGet()
                        return listOf(
                            ThreadTriageStateEntity(
                                threadKey = "thread:$threadId",
                                isPinned = false,
                                isArchived = true,
                                isMuted = true,
                                updatedAtMillis = now,
                            ),
                        )
                    }
                }

            val snoozeKeys = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadId, sender)
            val canonicalKey = PerThreadNotificationChannelManager.canonicalThreadKey(threadId, sender) ?: "thread:$threadId"
            val metadataValues =
                mapOf(
                    snoozeKeys.first() to futureSnooze.toString(),
                    "chat_theme_color:$canonicalKey" to ChatThemeColor.OCEAN.name,
                    PREF_SHOW_IPHONE_REACTIONS_AS_EMOJI to "false",
                    buildGroupCustomNameMetadataKey(canonicalKey) to "Weekend Crew",
                )

            val inFlight = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            val queriedKeys = CopyOnWriteArrayList<String>()
            val singleKeyCalls = AtomicInteger(0)
            val batchKeyCalls = AtomicInteger(0)
            val metadataDao =
                object : AppMetadataDao by db.appMetadataDao() {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        singleKeyCalls.incrementAndGet()
                        queriedKeys += key
                        val value = metadataValues[key] ?: return null
                        return AppMetadataEntity(
                            metadataKey = key,
                            metadataValue = value,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        )
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                        batchKeyCalls.incrementAndGet()
                        queriedKeys.addAll(keys)
                        val current = inFlight.incrementAndGet()
                        maxConcurrent.accumulateAndGet(current, ::maxOf)
                        try {
                            delay(25L)
                            return keys.distinct().mapNotNull { key ->
                                val value = metadataValues[key] ?: return@mapNotNull null
                                AppMetadataEntity(
                                    metadataKey = key,
                                    metadataValue = value,
                                    createdAtEpochMillis = now,
                                    updatedAtEpochMillis = now,
                                )
                            }
                        } finally {
                            inFlight.decrementAndGet()
                        }
                    }
                }

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords(threadId), threadId),
                    outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                    appMetadataDao = metadataDao,
                    threadTriageStateDao = triageDao,
                    ioDispatcher = Dispatchers.Default,
                    draftSaveDebounceMs = 0L,
                )

            vm.bindConversation(senderAddress = sender, threadId = threadId)
            waitUntil {
                vm.uiState.value.chatThemeColor == ChatThemeColor.OCEAN &&
                    vm.uiState.value.customGroupName == "Weekend Crew" &&
                    !vm.uiState.value.showIphoneReactionsAsEmoji &&
                    vm.uiState.value.snoozedUntilEpochMillis == futureSnooze
            }

            assertEquals("loadTriageFlags must use batch getByThreadKeys instead of per-key getByThreadKey", 0, singleTriageCalls.get())
            assertTrue("Expected batch getByThreadKeys to be invoked", batchTriageCalls.get() >= 1)
            assertTrue(
                "Expected concurrent AppMetadataDao lookups (maxConcurrent=${maxConcurrent.get()})",
                maxConcurrent.get() > 1,
            )
            assertTrue(vm.uiState.value.isChatMuted)
            assertEquals(ChatThemeColor.OCEAN, vm.uiState.value.chatThemeColor)
            assertEquals("Weekend Crew", vm.uiState.value.customGroupName)
            assertFalse(vm.uiState.value.showIphoneReactionsAsEmoji)
            assertEquals(futureSnooze, vm.uiState.value.snoozedUntilEpochMillis)
        }

    private suspend fun waitUntil(
        timeoutMs: Long = 5_000L,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun sampleEvaluated(
        id: String,
        body: String,
        timestampEpochMs: Long,
        sender: String = "+919820144120",
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = timestampEpochMs,
                    formattedTime = "10:00 AM",
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.99,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "personal_default",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiSuffix.NONE,
                            traiSignalSummary = "Personal",
                            traiPriorWeight = 0.0,
                            winningRuleId = "personal_default",
                            winningSignalSummary = "Personal",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
