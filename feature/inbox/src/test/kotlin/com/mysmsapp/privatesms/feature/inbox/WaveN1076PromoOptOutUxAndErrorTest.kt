package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.component.PromoReenableDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class WaveN1076PromoOptOutUxAndErrorTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun conversationOptionsSheet_optedOutSender_showsReenableLabelAndRequiresConfirmationDialog() {
        var undoInvocations = 0
        val undoAction =
            PromoOptOutUndoAction(
                senderAddress = "56161",
                mode = PromoOptOutMode.STOP_SMS_SENT,
                action = { undoInvocations += 1 },
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationOptionsSheet(
                    isGroupMmsThread = false,
                    canSelectMessages = false,
                    triageActions =
                        ConversationTopBarTriageActions(
                            showPromoUnsubscribe = true,
                            isPromoOptedOut = true,
                            onUndoPromoOptOut = undoAction,
                        ),
                    onDismiss = {},
                    onOpenThreadGallery = {},
                    onRenameGroup = {},
                    onSelectMessages = {},
                    onOpenDetailsAndPrivacy = {},
                    onMoveConversationToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_menu_unsubscribe")
            .assertIsDisplayed()
            .assertTextContains("Re-enable promotional alerts", substring = true)
            .assertTextContains("Opted Out", substring = true)
            .performClick()
        composeRule.waitForIdle()

        // Confirmation dialog appears; undo NOT invoked yet
        assertEquals(0, undoInvocations)
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.BODY)
            .assertTextContains("STOP SMS", substring = true)
            .assertTextContains("56161", substring = true)
        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.CANCEL_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(0, undoInvocations)

        // Re-open and confirm
        composeRule.onNodeWithTag("conversation_menu_unsubscribe").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, undoInvocations)
    }

    @Test
    fun detailsAndPrivacySheet_localMuteOptedOutSender_showsLocalMuteConfirmationCopy() {
        var undoInvocations = 0
        val undoAction =
            PromoOptOutUndoAction(
                senderAddress = "VM-SWIGGY-P",
                mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                action = { undoInvocations += 1 },
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationDetailsAndPrivacySheet(
                    isGroupMmsThread = false,
                    triageActions =
                        ConversationTopBarTriageActions(
                            showPromoUnsubscribe = true,
                            isPromoOptedOut = true,
                            onUndoPromoOptOut = undoAction,
                        ),
                    onDismiss = {},
                    onLockConversationToVault = {},
                    onBlockSender = {},
                    onReportSpam1909 = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_details_menu_unsubscribe")
            .assertIsDisplayed()
            .assertTextContains("Re-enable promotional alerts", substring = true)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(0, undoInvocations)
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.BODY)
            .assertTextContains("muted locally", substring = true)
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, undoInvocations)
        assertEquals(0, composeRule.onAllNodesWithTag(PromoReenableDialogTestTags.DIALOG).fetchSemanticsNodes().size)
    }

    @Test
    fun conversationOptionsSheet_busyOptOutAndNullMetadata_usesGenericLocalMuteCopyAndDisablesActions() {
        var undoInvocations = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationOptionsSheet(
                    isGroupMmsThread = false,
                    canSelectMessages = false,
                    triageActions =
                        ConversationTopBarTriageActions(
                            showPromoUnsubscribe = true,
                            isPromoOptedOut = true,
                            isPromoOptOutBusy = true,
                            onUndoPromoOptOut = { undoInvocations += 1 },
                        ),
                    onDismiss = {},
                    onOpenThreadGallery = {},
                    onRenameGroup = {},
                    onSelectMessages = {},
                    onOpenDetailsAndPrivacy = {},
                    onMoveConversationToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_menu_unsubscribe").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PromoReenableDialogTestTags.DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PromoReenableDialogTestTags.BODY)
            .assertTextContains("muted locally", substring = true)
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CANCEL_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(PromoReenableDialogTestTags.CONFIRM_BUTTON).assertIsNotEnabled()
        assertEquals(0, undoInvocations)
    }

    @Test
    @Suppress("LongMethod")
    fun liveConversationViewModel_storageFailures_reportErrorsInsteadOfFalseSuccessAndSupportRetry() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val sentPayloads = mutableListOf<Pair<String, String>>()
            try {
                val failingDao = FailingAppMetadataDao(db.appMetadataDao())
                val store = PromoOptOutStore(failingDao)
                val custodyHandler = createCustodyHandler(context, sentPayloads)
                val initialRecord =
                    ThreadSmsRecord(
                        providerId = 901L,
                        threadId = 42L,
                        address = "56161",
                        body = "Mega sale! Reply STOP to unsubscribe.",
                        timestampEpochMs = 1_766_000_000_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                val viewModel =
                    LiveConversationViewModel(
                        scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
                        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
                        telephonyThreadRepository =
                            FakeInMemoryTelephonyThreadRepository(listOf(initialRecord), resolvedThreadId = 42L),
                        outboundSmsCustodyHandler = custodyHandler,
                        smsRoleController = FakeSmsRoleController(context.packageName),
                        appMetadataDao = failingDao,
                        starredMessageDao = db.starredMessageDao(),
                        ioDispatcher = Dispatchers.Unconfined,
                    )

                viewModel.bindConversation(senderAddress = "56161", threadId = 42L)

                // 1. Local mute storage failure writes dedicated promoOptOutErrorMessage (never mmsStatusMessage/canRetryReplySend)
                failingDao.failUpsert = true
                viewModel.confirmLocalPromoMute()
                assertNull(viewModel.uiState.value.promoOptOutRecord)
                assertNull(viewModel.uiState.value.actionFeedbackMessage)
                assertFalse(viewModel.uiState.value.canRetryReplySend)
                assertNull(viewModel.uiState.value.mmsStatusMessage)
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)

                // Retrying persistence via dedicated retry callback succeeds without sending SMS
                failingDao.failUpsert = false
                assertTrue(viewModel.retryPendingPromoOptOutPersistence())
                assertEquals(0, sentPayloads.size)
                assertEquals(
                    PromoOptOutMode.LOCAL_PROMO_MUTE,
                    viewModel.uiState.value.promoOptOutRecord
                        ?.mode,
                )
                assertNotNull(store.getOptOut("56161"))
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)

                // 2. Undo storage failure preserves existing opt-out record and shows dedicated retryable error
                failingDao.failDelete = true
                viewModel.undoPromoOptOut()
                assertNotNull(viewModel.uiState.value.promoOptOutRecord)
                assertFalse(viewModel.uiState.value.canRetryReplySend)
                assertNull(viewModel.uiState.value.mmsStatusMessage)
                assertTrue(
                    viewModel.uiState.value.promoOptOutErrorMessage
                        .orEmpty()
                        .contains("re-enable", ignoreCase = true),
                )

                // Retrying undo clears the record
                failingDao.failDelete = false
                assertTrue(viewModel.retryPendingPromoOptOutPersistence())
                assertNull(viewModel.uiState.value.promoOptOutRecord)
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertNull(store.getOptOut("56161"))

                // 3. STOP SMS sent + local save failure shows partial-success warning; retry saves WITHOUT re-sending STOP SMS
                failingDao.failUpsert = true
                viewModel.confirmSendPromoStop()
                assertEquals(1, sentPayloads.size)
                assertNull(viewModel.uiState.value.promoOptOutRecord)
                assertFalse(viewModel.uiState.value.canRetryReplySend)
                assertNull(viewModel.uiState.value.mmsStatusMessage)
                assertTrue(
                    viewModel.uiState.value.promoOptOutErrorMessage
                        .orEmpty()
                        .contains("STOP SMS was sent", ignoreCase = true),
                )

                failingDao.failUpsert = false
                assertTrue(viewModel.retryPendingPromoOptOutPersistence())
                assertEquals("Retry save must not re-send STOP SMS", 1, sentPayloads.size)
                assertEquals(
                    PromoOptOutMode.STOP_SMS_SENT,
                    viewModel.uiState.value.promoOptOutRecord
                        ?.mode,
                )
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertEquals(PromoOptOutMode.STOP_SMS_SENT, store.getOptOut("56161")?.mode)
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun promoOptOutRetry_withDraftAttachmentSubjectAndNoSmsRole_retriesOnlyLocalPersistenceAndPreservesComposer() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val sentPayloads = mutableListOf<Pair<String, String>>()
            try {
                val failingDao = FailingAppMetadataDao(db.appMetadataDao())
                val store = PromoOptOutStore(failingDao)
                val roleController = FakeSmsRoleController(context.packageName, roleHeld = false)
                val viewModel =
                    createPromoTestViewModel(
                        context = context,
                        db = db,
                        failingDao = failingDao,
                        sentPayloads = sentPayloads,
                        roleController = roleController,
                    )
                viewModel.bindConversation(senderAddress = "56161", threadId = 42L)
                viewModel.onReplyDraftChanged("Unsent private draft")
                viewModel.onReplySubjectChanged("Private subject")
                viewModel.onAddAttachments(listOf(Uri.parse("content://test/attachment.jpg")))

                // Fail local mute while draft, attachment, subject exist and SMS role is NOT held
                failingDao.failUpsert = true
                viewModel.confirmLocalPromoMute()
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertNull(viewModel.uiState.value.mmsStatusMessage)

                // Triggering a role error via onSendReply must NOT overwrite promoOptOutErrorMessage or retry opt-out
                viewModel.onSendReply()
                assertEquals(0, sentPayloads.size)
                assertNotNull(viewModel.uiState.value.mmsStatusMessage)
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)

                // Retrying opt-out via dedicated bridge callback succeeds even without SMS role and preserves composer
                failingDao.failUpsert = false
                viewModel.uiState.value.actionBridge
                    ?.onRetryPromoOptOutPersistence
                    ?.invoke()
                assertEquals(0, sentPayloads.size)
                assertEquals(PromoOptOutMode.LOCAL_PROMO_MUTE, store.getOptOut("56161")?.mode)
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertEquals("Unsent private draft", viewModel.replyDraftState.value.draft)
                assertEquals("Private subject", viewModel.replyDraftState.value.subject)
                assertEquals(1, viewModel.uiState.value.pendingAttachments.size)

                // Undo failure without SMS role also retries cleanly without touching draft
                failingDao.failDelete = true
                viewModel.undoPromoOptOut()
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)
                failingDao.failDelete = false
                viewModel.uiState.value.actionBridge
                    ?.onRetryPromoOptOutPersistence
                    ?.invoke()
                assertNull(store.getOptOut("56161"))
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertEquals("Unsent private draft", viewModel.replyDraftState.value.draft)
            } finally {
                db.close()
            }
        }

    @Test
    fun promoOptOutError_onSendReplyDispatchesDraftOnlyAndDismissOrSwitchClearsPendingRetry() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val sentPayloads = mutableListOf<Pair<String, String>>()
            try {
                val failingDao = FailingAppMetadataDao(db.appMetadataDao())
                val store = PromoOptOutStore(failingDao)
                val viewModel =
                    createPromoTestViewModel(
                        context = context,
                        db = db,
                        failingDao = failingDao,
                        sentPayloads = sentPayloads,
                        roleController = FakeSmsRoleController(context.packageName, roleHeld = true),
                    )
                viewModel.bindConversation(senderAddress = "56161", threadId = 42L)
                failingDao.failUpsert = true
                viewModel.confirmLocalPromoMute()
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)

                // Composer Send dispatches draft and does NOT trigger opt-out persistence retry
                failingDao.failUpsert = false
                viewModel.onReplyDraftChanged("Hello promo")
                viewModel.onSendReply()
                assertEquals(listOf("56161" to "Hello promo"), sentPayloads)
                assertNull(store.getOptOut("56161"))
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)

                // Dismissing opt-out error clears retry state and banner without modifying new draft
                viewModel.onReplyDraftChanged("Keep this draft")
                viewModel.onDismissPromoOptOutError()
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertFalse(viewModel.retryPendingPromoOptOutPersistence())
                assertEquals("Keep this draft", viewModel.replyDraftState.value.draft)

                // Switching conversations clears pending retry and error banner
                failingDao.failUpsert = true
                viewModel.confirmLocalPromoMute()
                assertNotNull(viewModel.uiState.value.promoOptOutErrorMessage)
                viewModel.bindConversation(senderAddress = "56162", threadId = 43L)
                assertNull(viewModel.uiState.value.promoOptOutErrorMessage)
                assertFalse(viewModel.retryPendingPromoOptOutPersistence())
            } finally {
                db.close()
            }
        }

    @Test
    fun conversationMoveRuleScreen_promoOptOutErrorBanner_rendersDedicatedRetryAndDismissButtons() {
        var retryClicks = 0
        var dismissClicks = 0
        var sendReplyClicks = 0
        val state =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("56161"),
                messages = emptyList(),
                selectedMessageId = null,
                promoOptOutErrorMessage = "Couldn't save local promotional mute. Tap Retry to try again.",
                actionBridge =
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
                        onRetryPromoOptOutPersistence = { retryClicks += 1 },
                        onDismissPromoOptOutError = { dismissClicks += 1 },
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationMoveRuleScreen(
                    state = state,
                    onSendReply = { sendReplyClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_promo_opt_out_error_banner").assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_promo_opt_out_retry_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("conversation_promo_opt_out_dismiss_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, retryClicks)
        assertEquals(1, dismissClicks)
        assertEquals(0, sendReplyClicks)
    }

    private fun createPromoTestViewModel(
        context: Context,
        db: PrivateSmsDatabase,
        failingDao: FailingAppMetadataDao,
        sentPayloads: MutableList<Pair<String, String>>,
        roleController: FakeSmsRoleController,
    ): LiveConversationViewModel {
        val initialRecord =
            ThreadSmsRecord(
                providerId = 901L,
                threadId = 42L,
                address = "56161",
                body = "Mega sale! Reply STOP to unsubscribe.",
                timestampEpochMs = 1_766_000_000_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            )
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
            offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(listOf(initialRecord), resolvedThreadId = 42L),
            outboundSmsCustodyHandler = createCustodyHandler(context, sentPayloads),
            smsRoleController = roleController,
            mmsAttachmentUriLoader = FakeAttachmentUriLoader(),
            appMetadataDao = failingDao,
            starredMessageDao = db.starredMessageDao(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private class FakeAttachmentUriLoader : MmsAttachmentUriLoader {
        override fun inspectUri(uri: Uri): DraftMmsAttachment =
            DraftMmsAttachment(
                uri = uri.toString(),
                contentType = "image/jpeg",
                displayName = "attachment.jpg",
                sizeBytes = 1024L,
            )

        override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
            MmsAttachmentInput(
                contentType = "image/jpeg",
                filename = "attachment.jpg",
                bytes = byteArrayOf(1, 2, 3),
            )
    }

    private fun createCustodyHandler(
        context: Context,
        sentPayloads: MutableList<Pair<String, String>>,
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: PendingIntent?,
                    ) {
                        sentPayloads.add(destinationAddress to body)
                    }

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: PendingIntent?,
                    ) = Unit
                },
            notificationDispatcher =
                object : SmsNotificationDispatcher {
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
                },
            backgroundInboxSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit
                },
        )

    private class FailingAppMetadataDao(
        private val delegate: AppMetadataDao,
    ) : AppMetadataDao by delegate {
        var failUpsert: Boolean = false
        var failDelete: Boolean = false

        override suspend fun upsertValue(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            if (failUpsert) throw IllegalStateException("Simulated SQLCipher upsert failure")
            delegate.upsertValue(key, value, nowMillis)
        }

        override suspend fun deleteByKey(key: String) {
            if (failDelete) throw IllegalStateException("Simulated SQLCipher delete failure")
            delegate.deleteByKey(key)
        }
    }

    private class FakeSmsRoleController(
        override val packageName: String,
        private val roleHeld: Boolean = true,
    ) : SmsRoleController {
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
}
