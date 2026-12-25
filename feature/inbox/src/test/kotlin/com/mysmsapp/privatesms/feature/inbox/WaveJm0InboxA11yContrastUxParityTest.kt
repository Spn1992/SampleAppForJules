package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendSheetTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveJm0InboxA11yContrastUxParityTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `ChatNotificationSettingsSheet exposes single toggleable mute switch and alert-style heading`() {
        var mutedState = false
        composeRule.setContent {
            MySmsTheme {
                ChatNotificationSettingsSheet(
                    isMuted = mutedState,
                    isSnoozed = false,
                    notificationMode = ChatNotificationMode.DEFAULT,
                    onToggleMute = { mutedState = it },
                    onSelectNotificationMode = {},
                    onOpenSnoozeSheet = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("chat_notif_mute_row")
            .assertIsDisplayed()
            .assertIsToggleable()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

        // Child Switch must not create a duplicate focusable/toggleable stop in the merged tree.
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag("chat_notif_mute_switch", useUnmergedTree = false)
                .fetchSemanticsNodes()
                .size,
        )

        composeRule.onNodeWithTag("chat_notif_mute_row").performClick()
        composeRule.waitForIdle()
        assertTrue(mutedState)

        // Alert-style section header must carry heading semantics.
        val alertStyleTitle = context.getString(R.string.inbox_notif_alert_style_heading)
        composeRule
            .onNodeWithText(alertStyleTitle)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `AllMessagesScreen selection mode exposes single toggleable checkbox per card`() {
        val spamMessages =
            listOf(
                PassbookSmsRecord(
                    smsId = "spam-1",
                    senderAddress = "AD-PROMO",
                    body = "Claim your prize now",
                    timestampEpochMillis = 1_710_000_000_000L,
                    category = "SPAM",
                ),
                PassbookSmsRecord(
                    smsId = "spam-2",
                    senderAddress = "AD-DEAL",
                    body = "Limited time offer",
                    timestampEpochMillis = 1_710_000_100_000L,
                    category = "SPAM",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                AllMessagesScreen(
                    messages = spamMessages,
                    highlightedSmsId = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("spam_cleanup_select_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("all_messages_card_spam-1")
            .assertIsDisplayed()
            .assertIsToggleable()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))

        // Child Checkbox must not create a duplicate focus stop in the merged tree.
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag("all_messages_checkbox_spam-1", useUnmergedTree = false)
                .fetchSemanticsNodes()
                .size,
        )

        composeRule.onNodeWithTag("all_messages_card_spam-1").performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("all_messages_card_spam-1")
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun `InboxScheduleExactAlarmNotice exposes polite live region semantics`() {
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                showScheduleSheet = true,
                canScheduleExactAlarms = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        val noticeNode =
            composeRule
                .onNodeWithTag(ScheduleSendSheetTestTags.Default.exactAlarmNotice)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            LiveRegionMode.Polite,
            noticeNode.config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    @Test
    fun `ConversationMoveRuleScreen renders jump-to-latest button in long thread and scrolls to bottom`() {
        val now = 1_710_000_000_000L
        val messages =
            (1..25).map { idx ->
                sampleEvaluatedMessage(
                    id = "msg-$idx",
                    body = "Long conversation message number $idx with enough text to fill multiple lines cleanly.",
                    timestampEpochMs = now + idx * 60_000L,
                )
            }
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = messages,
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(state = state)
            }
        }
        composeRule.waitForIdle()

        // Thread opens anchored at the newest message at the bottom.
        composeRule
            .onNodeWithText("Long conversation message number 25 with enough text to fill multiple lines cleanly.")
            .assertIsDisplayed()

        // Scroll away from the bottom toward older messages so jump-to-latest appears.
        composeRule
            .onNodeWithTag("conversation_message_list")
            .performScrollToIndex(20)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_jump_to_latest_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(context.getString(R.string.inbox_jump_to_latest_cd))
            .performClick()

        composeRule.waitForIdle()

        // Latest message is now visible at the bottom of the thread.
        composeRule
            .onNodeWithText("Long conversation message number 25 with enough text to fill multiple lines cleanly.")
            .assertIsDisplayed()
    }

    @Test
    fun `ConversationMoveRuleScreen renders inline unread divider before first unread message`() {
        val now = 1_710_000_000_000L
        val messages =
            listOf(
                sampleEvaluatedMessage(id = "msg-1", body = "Already read message", timestampEpochMs = now),
                sampleEvaluatedMessage(id = "msg-2", body = "First unread message", timestampEpochMs = now + 60_000L),
                sampleEvaluatedMessage(id = "msg-3", body = "Second unread message", timestampEpochMs = now + 120_000L),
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
        composeRule.onNodeWithText("2 unread messages").assertIsDisplayed()
    }

    @Test
    fun `LiveConversationViewModel captures initial unread boundary before marking thread as read`() {
        val threadId = 99L
        val sender = "+919820144120"
        val now = 1_710_000_000_000L
        val fakeRecords =
            listOf(
                ThreadSmsRecord(
                    providerId = 1L,
                    threadId = threadId,
                    address = sender,
                    body = "Earlier read",
                    timestampEpochMs = now,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    isRead = true,
                    subId = 1,
                ),
                ThreadSmsRecord(
                    providerId = 2L,
                    threadId = threadId,
                    address = sender,
                    body = "Unread one",
                    timestampEpochMs = now + 60_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    isRead = false,
                    subId = 1,
                ),
                ThreadSmsRecord(
                    providerId = 3L,
                    threadId = threadId,
                    address = sender,
                    body = "Unread two",
                    timestampEpochMs = now + 120_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    isRead = false,
                    subId = 1,
                ),
            )

        val fakeRepo =
            object : TelephonyThreadRepository {
                override suspend fun resolveThreadId(address: String): Long = threadId

                override suspend fun loadMessagesForThread(
                    threadId: Long,
                    fallbackAddress: String?,
                ): List<ThreadSmsRecord> = fakeRecords

                override suspend fun markThreadAsRead(
                    threadId: Long,
                    fallbackAddress: String?,
                ): Int = 2

                override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
            }

        val viewModel =
            createTestLiveConversationViewModel(
                context = context,
                repository = scopedRepository,
                telephonyThreadRepository = fakeRepo,
            )
        viewModel.bindConversation(
            senderAddress = sender,
            threadId = threadId,
            allowMarkAsRead = true,
        )
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            viewModel.uiState.value.messages.size == 3
        }

        val uiState = viewModel.uiState.value
        assertEquals(fakeRecords[1].stableMessageId, uiState.firstUnreadMessageId)
        assertEquals(2, uiState.unreadMessageCount)
    }

    @Test
    fun `ConversationMultiSelectTopBar supports batch Copy and Forward in chronological order`() {
        val partUri = Uri.parse("content://mms/part/77")
        val state = sampleMultiSelectStateWithMms(partUri)
        var copiedText: String? = null
        var forwardedMessage: EvaluatedSmsMessage? = null
        var forwardedUris: List<String> = emptyList()
        var clearedCount = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onClearMessageSelection = { clearedCount++ },
                    onCopyMessage = { copiedText = it },
                    onForwardMessageWithAttachments = { msg, uris ->
                        forwardedMessage = msg
                        forwardedUris = uris
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("multiselect_copy_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals("First selected\n\nSecond selected", copiedText)
        assertEquals(1, clearedCount)

        composeRule
            .onNodeWithTag("multiselect_forward_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals("First selected\n\nSecond selected", forwardedMessage?.sms?.body)
        assertEquals(listOf(partUri.toString()), forwardedUris)
        assertEquals(2, clearedCount)
    }

    private fun sampleMultiSelectStateWithMms(partUri: Uri): ConversationMoveUiState {
        val now = 1_710_000_000_000L
        val msg1 = sampleEvaluatedMessage(id = "m-1", body = "First selected", timestampEpochMs = now)
        val msg2 = sampleEvaluatedMessage(id = "m-2", body = "Unselected middle", timestampEpochMs = now + 60_000L)
        val msg3 = sampleEvaluatedMessage(id = "m-3", body = "Second selected", timestampEpochMs = now + 120_000L)
        val part = ThreadMmsPart(partId = 77L, contentType = "image/jpeg", partUri = partUri, filename = "receipt.jpg")
        return ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919820144120"),
            messages = listOf(msg1, msg2, msg3),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            selectedMessageIds = setOf("m-3", "m-1"),
            mmsMetaByMessageId = mapOf("m-3" to MmsMessageMeta(mmsId = 10L, parts = listOf(part))),
        )
    }

    @Test
    fun `formatMessagesForBatchCopyOrForward preserves single body and joins multiple chronologically`() {
        val m1 = sampleEvaluatedMessage(id = "a", body = "Hello", timestampEpochMs = 1000L)
        val m2 = sampleEvaluatedMessage(id = "b", body = "World", timestampEpochMs = 2000L)

        assertEquals("Hello", formatMessagesForBatchCopyOrForward(listOf(m1)))
        assertEquals("Hello\n\nWorld", formatMessagesForBatchCopyOrForward(listOf(m1, m2)))
    }

    @Test
    fun `ConversationMoveRuleScreen overflow menu shows Export chat only when callback is provided`() {
        var exportClicked = false
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+919820144120"),
                messages = emptyList(),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onExportChat = { exportClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_export_chat").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertTrue(exportClicked)
        assertNull(state.firstUnreadMessageId)
    }

    private fun sampleEvaluatedMessage(
        id: String,
        body: String,
        timestampEpochMs: Long,
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "+919820144120",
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
                    confidence = 1.0,
                    traiHeader = TraiHeaderParser.parse("+919820144120"),
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "test-rule",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiHeaderParser.parse("+919820144120").suffix,
                            traiSignalSummary = "Personal chat",
                            traiPriorWeight = 0.0,
                            winningRuleId = "test-rule",
                            winningSignalSummary = "Personal chat",
                            compactCardSummary = "Personal chat",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
}
