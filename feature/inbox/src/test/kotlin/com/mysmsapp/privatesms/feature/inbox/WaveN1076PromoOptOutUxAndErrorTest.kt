package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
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
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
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

                // 1. Local mute storage failure must NOT report success or mark opted out
                failingDao.failUpsert = true
                viewModel.confirmLocalPromoMute()
                assertNull(viewModel.uiState.value.promoOptOutRecord)
                assertNull(viewModel.uiState.value.actionFeedbackMessage)
                assertTrue(viewModel.uiState.value.canRetryReplySend)
                assertNotNull(viewModel.uiState.value.mmsStatusMessage)

                // Retrying persistence via onSendReply() succeeds without sending SMS
                failingDao.failUpsert = false
                viewModel.onSendReply()
                assertEquals(0, sentPayloads.size)
                assertEquals(
                    PromoOptOutMode.LOCAL_PROMO_MUTE,
                    viewModel.uiState.value.promoOptOutRecord
                        ?.mode,
                )
                assertNotNull(store.getOptOut("56161"))
                assertFalse(viewModel.uiState.value.canRetryReplySend)

                // 2. Undo storage failure must preserve existing opt-out record and show retryable error
                failingDao.failDelete = true
                viewModel.undoPromoOptOut()
                assertNotNull(viewModel.uiState.value.promoOptOutRecord)
                assertTrue(viewModel.uiState.value.canRetryReplySend)
                assertTrue(
                    viewModel.uiState.value.mmsStatusMessage
                        .orEmpty()
                        .contains("re-enable", ignoreCase = true),
                )

                // Retrying undo clears the record
                failingDao.failDelete = false
                viewModel.retryPendingPromoOptOutPersistence()
                assertNull(viewModel.uiState.value.promoOptOutRecord)
                assertNull(store.getOptOut("56161"))

                // 3. STOP SMS sent + local save failure shows partial-success warning; retry saves WITHOUT re-sending STOP SMS
                failingDao.failUpsert = true
                viewModel.confirmSendPromoStop()
                assertEquals(1, sentPayloads.size)
                assertNull(viewModel.uiState.value.promoOptOutRecord)
                assertTrue(viewModel.uiState.value.canRetryReplySend)
                assertTrue(
                    viewModel.uiState.value.mmsStatusMessage
                        .orEmpty()
                        .contains("STOP SMS was sent", ignoreCase = true),
                )

                failingDao.failUpsert = false
                viewModel.onSendReply()
                assertEquals("Retry save must not re-send STOP SMS", 1, sentPayloads.size)
                assertEquals(
                    PromoOptOutMode.STOP_SMS_SENT,
                    viewModel.uiState.value.promoOptOutRecord
                        ?.mode,
                )
                assertEquals(PromoOptOutMode.STOP_SMS_SENT, store.getOptOut("56161")?.mode)
            } finally {
                db.close()
            }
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
    ) : SmsRoleController {
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
}
