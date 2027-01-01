package com.mysmsapp.privatesms.feature.inbox

import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class GroupMmsConversationTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository =
            ScopedInboxRepository(
                database = db,
                ioDispatcher = Dispatchers.Unconfined,
            )
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `LiveConversationViewModel hydrates group participants filters self number and routes text-only reply to group MMS`() {
        val mmsCoordinator = RecordingGroupMmsCoordinator()
        val smsGateway = RecordingSmsGateway()
        val vm =
            createGroupTestViewModel(
                mmsCoordinator = mmsCoordinator,
                smsGateway = smsGateway,
                groupMmsEnabled = true,
            )

        vm.bindConversation(senderAddress = "+14155550101", threadId = 55L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.isGroupMmsThread && vm.uiState.value.groupParticipants.size == 3
        }

        val state = vm.uiState.value
        assertTrue(state.isGroupMmsThread)
        assertEquals(
            listOf("+14155550101", "+14155550102", "+14155550103"),
            state.groupParticipants.map { it.address },
        )
        assertEquals(
            listOf("lookup-alex", "lookup-maya", null),
            state.groupParticipants.map { it.contactLookupKey },
        )
        assertEquals("Alex, Maya +2", state.headerDisplayTitle)
        assertEquals("4 people · Group MMS · Tap for details", state.headerDisplaySubtitle)
        assertEquals("Alex Morgan", state.senderDisplayNamesByAddress["+14155550101"])
        assertEquals("Maya Patel", state.senderDisplayNamesByAddress["+14155550102"])

        // Text-only reply in a group thread MUST route to MMS with all non-self recipients, never 1:1 SMS
        vm.onReplyDraftChanged("I can grab drinks on the way!")
        vm.onSendReply()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            mmsCoordinator.sentRequests.size == 1
        }

        assertEquals(0, smsGateway.sentSmsCount)
        val req = mmsCoordinator.sentRequests.single()
        assertEquals(listOf("+14155550101", "+14155550102", "+14155550103"), req.recipients)
        assertEquals("I can grab drinks on the way!", req.textBody)
        assertTrue(req.attachments.isEmpty())
    }

    @Test
    fun `LiveConversationViewModel routes group MMS quick reaction through MMS preserves draft and defers feedback`() {
        val mmsCoordinator = RecordingGroupMmsCoordinator()
        val smsGateway = RecordingSmsGateway()
        val vm =
            createGroupTestViewModel(
                mmsCoordinator = mmsCoordinator,
                smsGateway = smsGateway,
                groupMmsEnabled = true,
            )

        vm.bindConversation(senderAddress = "+14155550101", threadId = 55L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.isGroupMmsThread &&
                vm.uiState.value.messages
                    .isNotEmpty()
        }

        vm.onReplyDraftChanged("Unsent composer draft")
        vm.onAddAttachment(Uri.parse("content://test/photo.jpg"))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 1
        }

        val target =
            vm.uiState.value.messages
                .first()
        vm.sendQuickReaction(targetMessage = target, emoji = "👍")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            mmsCoordinator.sentRequests.size == 1 && !vm.uiState.value.isSendingReply
        }

        assertEquals(0, smsGateway.sentSmsCount)
        val req = mmsCoordinator.sentRequests.single()
        assertEquals(listOf("+14155550101", "+14155550102", "+14155550103"), req.recipients)
        assertEquals(formatFallbackReactionSms("👍", target.sms.body), req.textBody)
        assertTrue(req.attachments.isEmpty())
        assertEquals("Reaction sent", vm.uiState.value.actionFeedbackMessage)
        assertEquals("Unsent composer draft", vm.replyDraftState.value.draft)
        assertEquals(1, vm.uiState.value.pendingAttachments.size)
    }

    @Test
    fun `LiveConversationViewModel group MMS quick reaction failure does not show Reaction sent and keeps canRetry false`() {
        val mmsCoordinator =
            RecordingGroupMmsCoordinator(
                forcedResult = MmsSubmissionResult.Rejected(MmsErrorMapper.groupMmsUnsupported()),
            )
        val smsGateway = RecordingSmsGateway()
        val vm =
            createGroupTestViewModel(
                mmsCoordinator = mmsCoordinator,
                smsGateway = smsGateway,
                groupMmsEnabled = true,
            )

        vm.bindConversation(senderAddress = "+14155550101", threadId = 55L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.isGroupMmsThread &&
                vm.uiState.value.messages
                    .isNotEmpty()
        }

        val target =
            vm.uiState.value.messages
                .first()
        vm.sendQuickReaction(targetMessage = target, emoji = "❤️")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            mmsCoordinator.sentRequests.size == 1 && !vm.uiState.value.isSendingReply
        }

        assertEquals(0, smsGateway.sentSmsCount)
        assertFalse(vm.uiState.value.actionFeedbackMessage == "Reaction sent")
        assertFalse(vm.uiState.value.canRetryReplySend)
        assertTrue(
            !vm.uiState.value.mmsStatusMessage
                .isNullOrBlank(),
        )
    }

    @Test
    fun `LiveConversationViewModel routes attachment group reply with all non-self recipients`() {
        val mmsCoordinator = RecordingGroupMmsCoordinator()
        val smsGateway = RecordingSmsGateway()
        val vm =
            createGroupTestViewModel(
                mmsCoordinator = mmsCoordinator,
                smsGateway = smsGateway,
                groupMmsEnabled = true,
            )

        vm.bindConversation(senderAddress = "+14155550101", threadId = 55L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.isGroupMmsThread
        }

        vm.onAddAttachment(Uri.parse("content://test/photo.jpg"))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.pendingAttachments.size == 1
        }
        vm.onReplyDraftChanged("See map attached")
        vm.onSendReply()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            mmsCoordinator.sentRequests.size == 1
        }

        assertEquals(0, smsGateway.sentSmsCount)
        val req = mmsCoordinator.sentRequests.single()
        assertEquals(listOf("+14155550101", "+14155550102", "+14155550103"), req.recipients)
        assertEquals("See map attached", req.textBody)
        assertEquals(1, req.attachments.size)
    }

    @Test
    fun `LiveConversationViewModel blocks group reply and surfaces carrier error when groupMmsEnabled is false`() {
        val mmsCoordinator = RecordingGroupMmsCoordinator()
        val smsGateway = RecordingSmsGateway()
        val vm =
            createGroupTestViewModel(
                mmsCoordinator = mmsCoordinator,
                smsGateway = smsGateway,
                groupMmsEnabled = false,
            )

        vm.bindConversation(senderAddress = "+14155550101", threadId = 55L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.isGroupMmsThread && !vm.uiState.value.isGroupMmsSupportedByCarrier
        }

        assertEquals(
            MmsErrorMapper.groupMmsUnsupported().userMessage,
            vm.uiState.value.mmsStatusMessage,
        )

        vm.onReplyDraftChanged("Trying to reply without carrier group MMS")
        vm.onSendReply()
        composeRule.waitForIdle()

        assertEquals(0, mmsCoordinator.sentRequests.size)
        assertEquals(0, smsGateway.sentSmsCount)
        assertEquals(
            MmsErrorMapper.groupMmsUnsupported().userMessage,
            vm.uiState.value.mmsStatusMessage,
        )
    }

    @Test
    fun `ConversationMoveRuleScreen renders group header sender attribution reply bar metadata and participants sheet`() {
        val sampleState = buildSampleGroupUiState()

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = sampleState,
                        onReplyDraftChanged = {},
                        onSendReply = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Group header: 2-up avatar badge, summary title, tappable subtitle
        composeRule.onNodeWithTag("conversation_group_avatar_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Alex, Maya +2", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("4 people · Group MMS · Tap for details", useUnmergedTree = true).assertIsDisplayed()

        // Incoming sender labels above bubbles & broken grouping when sender changes
        composeRule.onNodeWithTag("incoming_sender_label_mms:1").assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sender_label_mms:2").assertIsDisplayed()
        composeRule.onNodeWithText("Alex Morgan").assertIsDisplayed()
        composeRule.onNodeWithText("Maya Patel").assertIsDisplayed()

        // Reply bar group metadata & MMS badge on send button
        composeRule.onNodeWithText("Group MMS · 4 people", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_send_mms_badge", useUnmergedTree = true).assertIsDisplayed()

        // Tap group header to open participants modal sheet (works even without external callback)
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_participants_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("group_participants_sheet_title").assertIsDisplayed()
        composeRule.onAllNodesWithText("You").onFirst().assertIsDisplayed()
        composeRule.onNodeWithText("Sam Chen").assertIsDisplayed()
    }

    @Test
    fun `ConversationMoveRuleScreen omits incoming sender attribution labels on 1 to 1 threads`() {
        val evaluated =
            runBlocking {
                scopedInboxRepository.evaluateAndPersistBatch(
                    listOf(
                        IncomingSms(
                            messageId = "sms:10",
                            sender = "+14155550101",
                            body = "Hello in 1:1 thread",
                            timestampEpochMs = 1_730_000_100_000L,
                            formattedTime = "6:45 PM",
                        ),
                    ),
                )
            }
        val oneToOneState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("+14155550101"),
                contactDisplayName = "Alex Morgan",
                dateLabel = "Today",
                messages = evaluated,
                selectedMessageId = "sms:10",
                activeSheetMode = ActiveSheetMode.NONE,
                isGroupMmsThread = false,
                groupParticipants = emptyList(),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = oneToOneState,
                        onReplyDraftChanged = {},
                        onSendReply = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("incoming_sender_label_sms:10").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_group_avatar_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_send_mms_badge").assertDoesNotExist()
    }

    @Test
    fun `Group MMS hides single-sender overflow actions and scopes message sheet block and report to valid sender`() {
        val sampleState = buildSampleGroupUiState()
        val blockedAddresses = mutableListOf<String>()
        val reportedAddresses = mutableListOf<String>()

        // 1. Overflow menu hides Block sender & Report spam (1909) on Group MMS
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state =
                            sampleState.copy(
                                selectedMessageId = "mms:2",
                                activeSheetMode = ActiveSheetMode.MESSAGE_ACTIONS,
                            ),
                        onBlockSenderAddress = { blockedAddresses += it },
                        onReportSpam1909Address = { reportedAddresses += it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Message actions sheet for incoming group message targets that message's sender (+14155550102)
        composeRule.onNodeWithTag("message_action_block_sender").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("+14155550102"), blockedAddresses)

        composeRule.onNodeWithTag("message_action_report_1909").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("+14155550102"), reportedAddresses)

        // Open overflow menu -> Move to trash in primary sheet; Lock to vault (and no Block/Report) in details & privacy sheet
        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_move_to_trash").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_lock_to_vault").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_menu_block_sender").assertDoesNotExist()
        composeRule.onNodeWithTag("conversation_menu_report_1909").assertDoesNotExist()
    }

    @Test
    fun `Group MMS message actions sheet hides block and report for outbound or blank-sender messages`() {
        val sampleState = buildSampleGroupUiState()
        val outboundMsgId =
            sampleState.messages
                .first()
                .sms.messageId
        val outboundState =
            sampleState.copy(
                selectedMessageId = outboundMsgId,
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTIONS,
                outboundMetaByMessageId =
                    mapOf(
                        outboundMsgId to
                            OutboundMessageMeta(
                                providerUri = "content://mms/1",
                                status = OutboundMessageStatus.SENT,
                                simLabel = "SIM 1",
                                subscriptionId = 1,
                            ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(state = outboundState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("message_actions_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("message_action_block_sender").assertDoesNotExist()
        composeRule.onNodeWithTag("message_action_report_1909").assertDoesNotExist()
    }

    @Test
    fun `onMessageParticipant without callback shows clear feedback and delete confirmation supports Undo snackbar`() {
        val sampleState = buildSampleGroupUiState()
        var currentState by mutableStateOf(
            sampleState.copy(
                selectedMessageId = "mms:1",
                activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
            ),
        )
        val deleted = mutableListOf<String>()
        val undone = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = currentState,
                        onDeleteMessage = {
                            deleted += it.sms.messageId
                            currentState = currentState.copy(activeSheetMode = ActiveSheetMode.NONE, selectedMessageId = null)
                        },
                        onUndoDeleteMessage = { undone += it.sms.messageId },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Tapping delete opens confirmation dialog without deleting immediately
        composeRule.onNodeWithTag("message_action_delete").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_message_confirmation_dialog").assertIsDisplayed()
        assertTrue(deleted.isEmpty())

        // Confirm delete -> calls onDeleteMessage and shows Undo snackbar
        composeRule.onNodeWithTag("delete_message_confirm_button").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("mms:1"), deleted)
        composeRule.onNodeWithText("Message moved to Trash").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("mms:1"), undone)

        // Open group participants and tap first participant with null onMessageParticipant -> shows feedback banner
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_message_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_action_feedback_banner").assertIsDisplayed()
    }

    @Test
    fun `Group participant row action menu supports Call View and Add Contact while self row stays non-clickable`() {
        val sampleState = buildSampleGroupUiStateWithLookupKeys()
        val calledNumbers = mutableListOf<String>()
        val openedContacts = mutableListOf<Pair<String, String?>>()

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = sampleState,
                        onCallSender = { calledNumbers += it },
                        onOpenOrAddContact = { number, key -> openedContacts += number to key },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_row_3").assertHasNoClickAction()
        composeRule.onNodeWithTag("group_participant_action_menu_3").assertDoesNotExist()

        // Saved contact row shows Call and View contact
        composeRule.onNodeWithTag("group_participant_row_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_action_menu_0").assertIsDisplayed()
        composeRule.onNodeWithText("View contact").assertIsDisplayed()
        composeRule.onNodeWithTag("group_participant_menu_call_0").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("+14155550101"), calledNumbers)
        composeRule.onNodeWithTag("group_participants_bottom_sheet").assertDoesNotExist()

        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_row_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_menu_contact_0").performClick()
        composeRule.waitForIdle()

        // Unsaved participant row shows Add to contacts
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_row_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Add to contacts").assertIsDisplayed()
        composeRule.onNodeWithTag("group_participant_menu_contact_1").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("+14155550101" to "lookup-alex", "+14155550102" to null), openedContacts)
    }

    @Test
    fun `Group participant action menu supports Copy number and Message while keeping trailing message button`() {
        val sampleState = buildSampleGroupUiStateWithLookupKeys()
        val messagedAddresses = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = sampleState,
                        onMessageParticipant = { messagedAddresses += it.address },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Copy number copies to clipboard and displays feedback banner
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_row_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_menu_copy_0").performClick()
        composeRule.waitForIdle()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            "+14155550101",
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )
        composeRule.onNodeWithText("Phone number copied").assertIsDisplayed()

        // Message action from menu invokes onMessageParticipant
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_row_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_menu_message_0").performClick()
        composeRule.waitForIdle()

        // Trailing 1:1 message shortcut button continues to work directly
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_message_1").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("+14155550101", "+14155550102"), messagedAddresses)
    }

    @Test
    fun `Group participant call routes through safety dialog on spam thread and hides phone actions for non-phone address`() {
        val baseState = buildSampleGroupUiStateWithLookupKeys()
        val spamState =
            baseState.copy(
                isSpamThread = true,
                groupParticipants =
                    baseState.groupParticipants +
                        GroupParticipantUiModel(address = "VK-BANK", displayName = "Bank Alert"),
            )
        val calledNumbers = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = spamState,
                        onCallSender = { calledNumbers += it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Non-phone sender hides Call and View/Add Contact in menu
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_row_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_menu_message_3").assertIsDisplayed()
        composeRule.onNodeWithTag("group_participant_menu_copy_3").assertIsDisplayed()
        composeRule.onNodeWithTag("group_participant_menu_call_3").assertDoesNotExist()
        composeRule.onNodeWithTag("group_participant_menu_contact_3").assertDoesNotExist()

        // Dismiss menu by choosing Copy, then test Call on phone participant in spam thread
        composeRule.onNodeWithTag("group_participant_menu_copy_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_row_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_menu_call_0").performClick()
        composeRule.waitForIdle()
        assertTrue(calledNumbers.isEmpty())
        composeRule.onNodeWithText("Check phone number before dialing").assertIsDisplayed()
        composeRule.onNodeWithText("Open in dialer").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("+14155550101"), calledNumbers)
    }

    @Test
    fun `Group participant row supports keyboard focus disclosure state and menu activation while self row stays non-focusable`() {
        assertGroupParticipantRowKeyboardFlow(composeRule, buildSampleGroupUiStateWithLookupKeys())
    }

    @Test
    fun `Group participant self row is non-focusable and omits button role and disclosure state`() {
        assertGroupParticipantSelfRowNonFocusable(composeRule, buildSampleGroupUiStateWithLookupKeys())
    }

    @Test
    fun `Group participants sheet Add people button meets a11y target dismisses sheet and emits deduplicated non-self addresses`() {
        assertGroupParticipantsSheetAddPeopleFlow(composeRule, buildSampleGroupUiStateWithLookupKeys())
    }

    @Test
    fun `ConversationOptionsSheet shows Add people for group MMS and hides it for one-to-one threads`() {
        assertConversationOptionsSheetAddPeopleFlow(composeRule, buildSampleGroupUiStateWithLookupKeys())
    }

    private fun buildSampleGroupUiStateWithLookupKeys(): ConversationMoveUiState =
        GroupMmsTestFakes.buildSampleGroupUiStateWithLookupKeys(scopedInboxRepository)

    private fun buildSampleGroupUiState(): ConversationMoveUiState = GroupMmsTestFakes.buildSampleGroupUiState(scopedInboxRepository)

    private fun createGroupTestViewModel(
        mmsCoordinator: RecordingGroupMmsCoordinator,
        smsGateway: RecordingSmsGateway,
        groupMmsEnabled: Boolean,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = GroupMmsTestFakes.createThreadRepository(),
            outboundSmsCustodyHandler =
                OutboundSmsCustodyHandler(
                    context,
                    smsGateway,
                    GroupMmsTestFakes.createNoOpNotifications(),
                    GroupMmsTestFakes.createNoOpSorter(),
                ),
            activeSimProvider = GroupMmsTestFakes.createSimProvider(),
            contactsResolver = GroupMmsTestFakes.createContactsResolver(),
            mmsTransportCoordinator = mmsCoordinator,
            mmsAttachmentUriLoader = GroupMmsTestFakes.createAttachmentLoader(),
            mmsCarrierConfigResolver = GroupMmsTestFakes.createCarrierResolver(groupMmsEnabled),
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            ioDispatcher = Dispatchers.Unconfined,
        )
}

@OptIn(ExperimentalTestApi::class)
private fun assertGroupParticipantRowKeyboardFlow(
    composeRule: ComposeContentTestRule,
    baseState: ConversationMoveUiState,
) {
    val sampleState = baseState.copy(activeSheetMode = ActiveSheetMode.GROUP_PARTICIPANTS)
    val messagedAddresses = mutableListOf<String>()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.setInTouchMode(false)
    try {
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = sampleState,
                        onMessageParticipant = { messagedAddresses += it.address },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val participantRow = composeRule.onNodeWithTag("group_participant_row_0")
        participantRow
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .requestFocus()
        composeRule.waitForIdle()
        participantRow.assertIsFocused()

        participantRow.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_action_menu_0").assertIsDisplayed()
        participantRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        composeRule
            .onNodeWithTag("group_participant_menu_message_0")
            .assertIsDisplayed()
            .requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_menu_message_0").performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_participant_action_menu_0").assertDoesNotExist()
        participantRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
    } finally {
        instrumentation.setInTouchMode(true)
    }

    composeRule.onNodeWithTag("group_participant_message_0").performClick()
    composeRule.waitForIdle()
    assertEquals(listOf("+14155550101"), messagedAddresses)
}

private fun assertGroupParticipantSelfRowNonFocusable(
    composeRule: ComposeContentTestRule,
    sampleState: ConversationMoveUiState,
) {
    composeRule.setContent {
        MySmsTheme(darkTheme = false) {
            Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                ConversationMoveRuleScreen(state = sampleState)
            }
        }
    }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("conversation_group_avatar_badge").performClick()
    composeRule.waitForIdle()

    val selfRow = composeRule.onNodeWithTag("group_participant_row_3")
    selfRow
        .assertIsDisplayed()
        .assertHasNoClickAction()
        .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
    val selfConfig = selfRow.fetchSemanticsNode().config
    assertFalse(SemanticsProperties.Role in selfConfig)
    assertFalse(SemanticsProperties.StateDescription in selfConfig)
}

private object GroupMmsTestFakes {
    fun buildSampleGroupUiStateWithLookupKeys(scopedInboxRepository: ScopedInboxRepository): ConversationMoveUiState =
        buildSampleGroupUiState(scopedInboxRepository).copy(
            groupParticipants =
                listOf(
                    GroupParticipantUiModel(
                        address = "+14155550101",
                        displayName = "Alex Morgan",
                        contactLookupKey = "lookup-alex",
                    ),
                    GroupParticipantUiModel(
                        address = "+14155550102",
                        displayName = "Maya Patel",
                        contactLookupKey = null,
                    ),
                    GroupParticipantUiModel(
                        address = "+14155550103",
                        displayName = "Sam Chen",
                        contactLookupKey = null,
                    ),
                ),
        )

    private fun buildSampleGroupMessages(scopedInboxRepository: ScopedInboxRepository) =
        runBlocking {
            scopedInboxRepository.evaluateAndPersistBatch(
                listOf(
                    IncomingSms(
                        messageId = "mms:1",
                        sender = "+14155550101",
                        body = "Are we still on for dinner at 7?",
                        timestampEpochMs = 1_730_000_100_000L,
                        formattedTime = "6:45 PM",
                    ),
                    IncomingSms(
                        messageId = "mms:2",
                        sender = "+14155550102",
                        body = "Yes! I booked a table near the patio.",
                        timestampEpochMs = 1_730_000_160_000L,
                        formattedTime = "6:46 PM",
                    ),
                    IncomingSms(
                        messageId = "mms:3",
                        sender = "+14155550101",
                        body = "Sounds great, on my way!",
                        timestampEpochMs = 1_730_000_220_000L,
                        formattedTime = "6:47 PM",
                    ),
                ),
            )
        }

    fun buildSampleGroupUiState(scopedInboxRepository: ScopedInboxRepository): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+14155550101"),
            dateLabel = "Today",
            messages = buildSampleGroupMessages(scopedInboxRepository),
            selectedMessageId = "mms:1",
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId =
                mapOf(
                    "mms:3" to
                        OutboundMessageMeta(
                            status = OutboundMessageStatus.SENT,
                            providerUri = "content://mms/3",
                            subscriptionId = 1,
                            simLabel = "SIM 1",
                        ),
                ),
            isGroupMmsThread = true,
            groupParticipants =
                listOf(
                    GroupParticipantUiModel(address = "+14155550101", displayName = "Alex Morgan"),
                    GroupParticipantUiModel(address = "+14155550102", displayName = "Maya Patel"),
                    GroupParticipantUiModel(address = "+14155550103", displayName = "Sam Chen"),
                ),
            senderDisplayNamesByAddress =
                mapOf(
                    "+14155550101" to "Alex Morgan",
                    "+14155550102" to "Maya Patel",
                    "+14155550103" to "Sam Chen",
                ),
            replyDraft = "See you all soon!",
            availableSims =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        displayName = "SIM 1",
                        carrierName = "Carrier",
                        isDefaultSms = true,
                        phoneNumber = "+14155550199",
                    ),
                ),
            selectedSubscriptionId = 1,
            hasReadPhoneStatePermission = true,
        )

    fun createThreadRepository(): TelephonyThreadRepository =
        object : TelephonyThreadRepository {
            override suspend fun loadMessagesForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): List<ThreadSmsRecord> =
                listOf(
                    ThreadSmsRecord(
                        providerId = 1L,
                        threadId = 55L,
                        address = "+14155550101",
                        body = "Dinner at 7?",
                        timestampEpochMs = 1_730_000_100_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                        isMms = true,
                        mmsDownloadState = MmsDownloadState.DOWNLOADED,
                        participantAddresses =
                            listOf("+14155550101", "+14155550102", "+14155550103", "+14155550199"),
                    ),
                )

            override suspend fun loadThreadParticipants(threadId: Long): List<String> =
                listOf("+14155550101", "+14155550102", "+14155550103", "+14155550199")

            override suspend fun resolveThreadId(address: String): Long = 55L

            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = 0
        }

    fun createSimProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        displayName = "SIM 1",
                        carrierName = "Carrier",
                        isDefaultSms = true,
                        phoneNumber = "+14155550199",
                    ),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    fun createContactsResolver(): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? =
                when (ActiveSimProvider.normalizePhoneKey(address)) {
                    "4155550101" ->
                        ContactSummary(
                            displayName = "Alex Morgan",
                            phoneNumber = "+14155550101",
                            lookupKey = "lookup-alex",
                        )
                    "4155550102" ->
                        ContactSummary(
                            displayName = "Maya Patel",
                            phoneNumber = "+14155550102",
                            lookupKey = "lookup-maya",
                        )
                    "4155550103" -> ContactSummary(displayName = "Sam Chen", phoneNumber = "+14155550103")
                    else -> null
                }

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    fun createCarrierResolver(groupMmsEnabled: Boolean): MmsCarrierConfigResolver =
        object : MmsCarrierConfigResolver {
            override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                MmsCarrierConfig(
                    subscriptionId = subscriptionId,
                    groupMmsEnabled = groupMmsEnabled,
                    maxMessageSizeBytes = 307_200,
                )
        }

    fun createAttachmentLoader(): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment =
                DraftMmsAttachment(
                    uri = uri.toString(),
                    contentType = "image/jpeg",
                    displayName = "photo.jpg",
                    sizeBytes = 12_000L,
                )

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                MmsAttachmentInput(
                    contentType = "image/jpeg",
                    bytes = ByteArray(1024) { 1 },
                    filename = "photo.jpg",
                )
        }

    fun createNoOpNotifications(): com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher =
        object : com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher {
            override fun ensureChannelsRegistered() = Unit

            override fun notifyIncomingSms(
                messageUri: Uri?,
                sender: String,
                body: String,
                subId: Int,
                threadId: Long?,
            ) = Unit

            override fun notifyIncomingMms(
                mmsUri: Uri?,
                sender: String?,
                subject: String?,
                retryableDownloadPending: Boolean,
                subId: Int,
                threadId: Long?,
            ) = Unit

            override fun notifyFailedMessage(
                messageUri: Uri?,
                recipient: String,
            ) = Unit
        }

    fun createNoOpSorter(): com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter =
        object : com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter {
            override val sortingState: kotlinx.coroutines.flow.StateFlow<com.mysmsapp.privatesms.core.model.InboxSortingState> =
                MutableStateFlow(
                    com.mysmsapp.privatesms.core.model.InboxSortingState
                        .UpToDate(0),
                )

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }
}

private class RecordingSmsGateway : SmsTransportGateway {
    var sentSmsCount: Int = 0

    override fun sendTextSms(
        subId: Int,
        destinationAddress: String,
        body: String,
        sentIntent: android.app.PendingIntent?,
    ) {
        sentSmsCount += 1
    }

    override fun downloadMultimediaMessage(
        subId: Int,
        contentLocation: String,
        destinationContentUri: Uri,
        downloadedIntent: android.app.PendingIntent?,
    ) = Unit
}

private class RecordingGroupMmsCoordinator(
    private val forcedResult: MmsSubmissionResult? = null,
) : MmsTransportCoordinator {
    val sentRequests = mutableListOf<OutboundMmsRequest>()
    override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

    override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
        sentRequests += request
        return forcedResult
            ?: MmsSubmissionResult.InFlight(
                transferId = "tx-group-${sentRequests.size}",
                mmsId = 900L + sentRequests.size,
                stagedContentUri = Uri.parse("content://mms/staged/${sentRequests.size}"),
                slotId = "slot-${sentRequests.size}",
            )
    }

    override fun handleInboundWapPush(
        rawPduBytes: ByteArray,
        subscriptionId: Int,
        autoDownload: Boolean,
    ): InboundWapPushOutcome = error("Not used in test")

    override fun retryDownloadNotification(
        notificationMmsId: Long,
        contentLocation: String,
        transactionId: String,
        subscriptionId: Int,
    ): MmsSubmissionResult =
        MmsSubmissionResult.InFlight(
            transferId = "tx-dl-$notificationMmsId",
            mmsId = notificationMmsId,
            stagedContentUri = Uri.parse("content://mms/staged/dl"),
            slotId = "slot-dl",
        )

    override fun retryFailedOutboundMms(
        mmsId: Long,
        subscriptionIdOverride: Int?,
    ): MmsSubmissionResult =
        MmsSubmissionResult.InFlight(
            transferId = "tx-retry-$mmsId",
            mmsId = mmsId,
            stagedContentUri = Uri.parse("content://mms/staged/retry"),
            slotId = "slot-retry",
        )

    override fun onPendingIntentResult(
        transferId: String,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
    ) = Unit
}

private fun assertGroupParticipantsSheetAddPeopleFlow(
    composeRule: ComposeContentTestRule,
    baseState: ConversationMoveUiState,
) {
    val messyParticipants =
        listOf(
            GroupParticipantUiModel(address = " +14155550101 ", displayName = "Alex Morgan"),
            GroupParticipantUiModel(address = "+14155550102", displayName = "Maya Patel"),
            GroupParticipantUiModel(address = "+14155550101", displayName = "Alex Duplicate"),
            GroupParticipantUiModel(address = "   ", displayName = "Blank"),
            GroupParticipantUiModel(address = "+14155550199", displayName = "You", isSelf = true),
        )
    var currentState by mutableStateOf(
        baseState.copy(
            groupParticipants = messyParticipants,
            activeSheetMode = ActiveSheetMode.GROUP_PARTICIPANTS,
        ),
    )
    val emittedRecipientLists = mutableListOf<List<String>>()

    composeRule.setContent {
        MySmsTheme(darkTheme = false) {
            Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                ConversationMoveRuleScreen(
                    state = currentState,
                    onDismissSheet = {
                        currentState = currentState.copy(activeSheetMode = ActiveSheetMode.NONE)
                    },
                    onAddPeopleToGroup = { addresses -> emittedRecipientLists += addresses },
                )
            }
        }
    }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("group_participants_bottom_sheet").assertIsDisplayed()
    composeRule
        .onNodeWithTag("group_participants_add_people_button")
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .assertContentDescriptionEquals("Add people to group")
        .performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("group_participants_bottom_sheet").assertDoesNotExist()
    assertEquals(listOf(listOf("+14155550101", "+14155550102")), emittedRecipientLists)
}

private fun assertConversationOptionsSheetAddPeopleFlow(
    composeRule: ComposeContentTestRule,
    baseState: ConversationMoveUiState,
) {
    val messyParticipants =
        listOf(
            GroupParticipantUiModel(address = " +14155550101 ", displayName = "Alex Morgan"),
            GroupParticipantUiModel(address = "+14155550101", displayName = "Alex Duplicate"),
            GroupParticipantUiModel(address = "", displayName = "Blank"),
            GroupParticipantUiModel(address = "+14155550199", displayName = "You", isSelf = true),
            GroupParticipantUiModel(address = "+14155550103", displayName = "Sam Lee"),
        )
    var currentState by mutableStateOf(baseState.copy(groupParticipants = messyParticipants))
    val emittedRecipientLists = mutableListOf<List<String>>()

    composeRule.setContent {
        MySmsTheme(darkTheme = false) {
            Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                ConversationMoveRuleScreen(
                    state = currentState,
                    onAddPeopleToGroup = { addresses -> emittedRecipientLists += addresses },
                )
            }
        }
    }
    composeRule.waitForIdle()

    // Group MMS thread shows Add people in ConversationOptionsSheet
    composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("conversation_options_sheet").assertIsDisplayed()
    composeRule
        .onNodeWithTag("conversation_menu_add_people")
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .assertContentDescriptionEquals("Add people to group")
        .performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("conversation_options_sheet").assertDoesNotExist()
    assertEquals(listOf(listOf("+14155550101", "+14155550103")), emittedRecipientLists)

    // 1:1 thread must NOT show Add people in ConversationOptionsSheet
    currentState = currentState.copy(isGroupMmsThread = false)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("conversation_options_sheet").assertIsDisplayed()
    composeRule.onNodeWithTag("conversation_menu_add_people").assertDoesNotExist()
}
