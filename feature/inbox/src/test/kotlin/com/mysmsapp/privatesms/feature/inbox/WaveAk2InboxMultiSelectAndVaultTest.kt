package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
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
import org.junit.Assert.assertNotNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAk2InboxMultiSelectAndVaultTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun evaluateMessages(vararg messages: IncomingSms): List<EvaluatedSmsMessage> =
        runBlocking { repository.evaluateAndPersistBatch(messages.toList()) }

    @Test
    fun overflowSelectMessages_entersLocalMultiSelectAndDelegatesBatchDeleteAndUndo() {
        val evaluated =
            evaluateMessages(
                IncomingSms("m1", "+919876543210", "First message", 1_764_920_000_000L, "10:00 AM"),
                IncomingSms("m2", "+919876543210", "Second message", 1_764_920_060_000L, "10:01 AM"),
            )
        val deleted = mutableListOf<String>()
        val restored = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            messages = evaluated,
                            selectedMessageId = "m1",
                            activeSheetMode = ActiveSheetMode.NONE,
                        ),
                    onDeleteMessage = { deleted += it.sms.messageId },
                    onUndoDeleteMessage = { restored += it.sms.messageId },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_select_messages").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("conversation_multiselect_top_bar").assertIsDisplayed()

        composeRule.onNodeWithTag("multiselect_delete_btn").performClick()
        composeRule.onNodeWithTag("batch_delete_confirm_btn").performClick()

        assertEquals(listOf("m2"), deleted)
        composeRule.onNodeWithTag("conversation_undo_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_undo_btn").performClick()
        assertEquals(listOf("m2"), restored)
    }

    @Test
    fun vaultLockConfirmDialog_cancelDoesNotLockAndFailedConfirmSurfacesError() {
        val evaluated =
            evaluateMessages(
                IncomingSms("m1", "+919876543210", "Private message", 1_764_920_000_000L, "10:00 AM"),
            )
        var lockAttempts = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            messages = evaluated,
                            selectedMessageId = "m1",
                            activeSheetMode = ActiveSheetMode.NONE,
                        ),
                    onLockConversationToVaultResult = {
                        lockAttempts++
                        Result.failure(IllegalStateException("Vault key unavailable"))
                    },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_lock_to_vault").performClick()
        composeRule.onNodeWithTag("conversation_vault_lock_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_lock_cancel_btn").performClick()
        assertEquals(0, lockAttempts)

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_lock_to_vault").performClick()
        composeRule.onNodeWithTag("vault_lock_confirm_btn").performClick()
        assertEquals(1, lockAttempts)
        val expectedFallback =
            ApplicationProvider.getApplicationContext<Context>().getString(R.string.inbox_vault_lock_error_fallback)
        composeRule.onNodeWithText(expectedFallback).assertIsDisplayed()
        composeRule.onNodeWithText("Vault key unavailable").assertDoesNotExist()
    }

    @Test
    fun vaultLockConfirmDialog_syncCallbackExceptionSurfacesLocalizedFallbackInsteadOfRawMessage() {
        val evaluated =
            evaluateMessages(
                IncomingSms("m1", "+919876543210", "Private message", 1_764_920_000_000L, "10:00 AM"),
            )
        var lockAttempts = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            messages = evaluated,
                            selectedMessageId = "m1",
                            activeSheetMode = ActiveSheetMode.NONE,
                        ),
                    onLockConversationToVault = {
                        lockAttempts++
                        throw IllegalStateException("Keystore AEADTagMismatch")
                    },
                )
            }
        }

        composeRule.onNodeWithTag("conversation_overflow_menu_button").performClick()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").performClick()
        composeRule.onNodeWithTag("conversation_menu_lock_to_vault").performClick()
        composeRule.onNodeWithTag("vault_lock_confirm_btn").performClick()
        assertEquals(1, lockAttempts)
        val expectedFallback =
            ApplicationProvider.getApplicationContext<Context>().getString(R.string.inbox_vault_lock_error_fallback)
        composeRule.onNodeWithText(expectedFallback).assertIsDisplayed()
        composeRule.onNodeWithText("Keystore AEADTagMismatch").assertDoesNotExist()
    }

    @Test
    fun forwardAction_passesMmsAttachmentUrisToCallback() {
        val evaluated =
            evaluateMessages(
                IncomingSms("m1", "+919876543210", "Check photo", 1_764_920_000_000L, "10:00 AM"),
            )
        val mmsMeta =
            mapOf(
                "m1" to
                    MmsMessageMeta(
                        mmsId = 10L,
                        parts =
                            listOf(
                                ThreadMmsPart(
                                    partId = 1L,
                                    contentType = "image/jpeg",
                                    partUri = Uri.parse("content://media/external/images/media/55"),
                                    filename = "photo.jpg",
                                ),
                            ),
                    ),
            )
        var forwardedUris: List<String> = emptyList()

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state =
                        ConversationMoveUiState(
                            threadHeader = TraiHeaderParser.parse("+919876543210"),
                            messages = evaluated,
                            selectedMessageId = "m1",
                            activeSheetMode = ActiveSheetMode.MESSAGE_ACTION_BAR,
                            mmsMetaByMessageId = mmsMeta,
                        ),
                    onForwardMessageWithAttachments = { _, uris -> forwardedUris = uris },
                )
            }
        }

        composeRule.onNodeWithTag("message_action_forward").assertIsDisplayed().performClick()
        assertEquals(listOf("content://media/external/images/media/55"), forwardedUris)
    }

    @Test
    fun liveConversationViewModel_multiSelectDeleteUndoCallbacksAndMmsFailurePreservesDraft() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val throwingCoordinator =
            object : MmsTransportCoordinator {
                override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
                    throw IllegalStateException("Simulated MMS transport crash")

                override fun handleInboundWapPush(
                    rawPduBytes: ByteArray,
                    subscriptionId: Int,
                    autoDownload: Boolean,
                ): InboundWapPushOutcome = error("Not used")

                override fun retryDownloadNotification(
                    notificationMmsId: Long,
                    contentLocation: String,
                    transactionId: String,
                    subscriptionId: Int,
                ): MmsSubmissionResult = error("Not used")

                override fun retryFailedOutboundMms(
                    mmsId: Long,
                    subscriptionIdOverride: Int?,
                ): MmsSubmissionResult = error("Not used")

                override fun onPendingIntentResult(
                    transferId: String,
                    resultCode: Int,
                    responseData: ByteArray?,
                    httpStatusCode: Int,
                ) = Unit
            }
        val attachmentLoader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "photo.jpg",
                        sizeBytes = 10_000L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                        filename = "photo.jpg",
                    )
            }
        val telephonyRepo = FakeInMemoryTelephonyThreadRepository(sampleMoveRuleThreadRecords())
        val viewModel =
            LiveConversationViewModel(
                scopedInboxRepository = repository,
                telephonyThreadRepository = telephonyRepo,
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                mmsTransportCoordinator = throwingCoordinator,
                mmsAttachmentUriLoader = attachmentLoader,
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
            )

        viewModel.bindConversation(senderAddress = "AX-HDFCBK-S", threadId = 1L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            viewModel.uiState.value.messages
                .isNotEmpty()
        }

        // 1. enterSelectionMode + deleteSelectedMessages/undoLastAction persistence callbacks
        viewModel.enterSelectionMode()
        assertEquals(1, viewModel.uiState.value.selectedMessageIds.size)
        val persistedDeleted = mutableListOf<EvaluatedSmsMessage>()
        val persistedRestored = mutableListOf<EvaluatedSmsMessage>()
        viewModel.deleteSelectedMessages { persistedDeleted += it }
        assertEquals(1, persistedDeleted.size)
        viewModel.undoLastAction { persistedRestored += it }
        assertEquals(1, persistedRestored.size)

        // 2. MMS send exception preserves draft and attachments
        viewModel.onReplyDraftChanged("Important caption")
        viewModel.onAddAttachment(Uri.parse("content://media/external/images/media/88"))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            viewModel.uiState.value.pendingAttachments.size == 1
        }

        viewModel.onSendReply()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            !viewModel.uiState.value.isSendingReply && viewModel.uiState.value.mmsStatusMessage != null
        }

        assertFalse(viewModel.uiState.value.isSendingReply)
        assertEquals("Important caption", viewModel.replyDraftState.value.draft)
        assertEquals(1, viewModel.uiState.value.pendingAttachments.size)
        assertNotNull(viewModel.uiState.value.mmsStatusMessage)
        assertTrue(
            viewModel.uiState.value.mmsStatusMessage!!
                .isNotBlank(),
        )
        assertTrue(viewModel.uiState.value.canRetryReplySend)
    }
}
