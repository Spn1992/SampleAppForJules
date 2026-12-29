package com.mysmsapp.privatesms.feature.inbox

import android.app.Application
import android.net.Uri
import android.provider.Telephony
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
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
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OfflineEmojiPickerAndReactionToggleViewModelTest {
    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository =
            ScopedInboxRepository(
                database = database,
                ioDispatcher = Dispatchers.Unconfined,
            )
        offlinePassbookRepository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `1 to 1 sendQuickReaction toggles add then remove SMS and persists recent emoji`() {
        val metadataDao = FakeAppMetadataDao()
        val smsGateway = CapturingSmsGateway()
        val repo = MutableThreadRepo(isGroup = false)
        val vm = createViewModel(repo = repo, smsGateway = smsGateway, metadataDao = metadataDao)

        vm.bindConversation(senderAddress = "+14155550101", threadId = 10L)
        composeRule.waitUntil(timeoutMillis = 3_000L) { vm.uiState.value.messages.size == 1 }

        val target =
            vm.uiState.value.messages
                .first()
        vm.sendQuickReaction(targetMessage = target, emoji = "🔥")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            smsGateway.sentBodies.size == 1 && !vm.uiState.value.isSendingReply
        }
        assertEquals("Reacted 🔥 to \u201CDinner at 7?\u201D", smsGateway.sentBodies[0])
        assertEquals("Reaction sent", vm.uiState.value.actionFeedbackMessage)
        assertEquals(listOf("🔥"), vm.uiState.value.recentReactionEmojis)
        assertEquals(listOf("🔥"), runBlocking { RecentReactionEmojiStore.load(metadataDao) })

        // Simulate the sent reaction appearing in TelephonyProvider, then toggle it off.
        repo.appendOutboundSms(body = smsGateway.sentBodies[0], providerId = 2L, ts = 1_730_000_200_000L)
        vm.bindConversation(senderAddress = "+14155550101", threadId = 10L)
        composeRule.waitUntil(timeoutMillis = 3_000L) { vm.uiState.value.messages.size == 2 }

        vm.sendQuickReaction(targetMessage = target, emoji = "🔥")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            smsGateway.sentBodies.size == 2 && !vm.uiState.value.isSendingReply
        }
        assertEquals("Removed 🔥 from \u201CDinner at 7?\u201D", smsGateway.sentBodies[1])
        assertEquals("Reaction removed", vm.uiState.value.actionFeedbackMessage)
    }

    @Test
    fun `double-tap heart reaction toggles off existing self heart reaction instead of duplicating`() {
        val smsGateway = CapturingSmsGateway()
        val repo = MutableThreadRepo(isGroup = false)
        repo.appendOutboundSms(body = "Loved \u201CDinner at 7?\u201D", providerId = 2L, ts = 1_730_000_200_000L)
        val vm = createViewModel(repo = repo, smsGateway = smsGateway)

        vm.bindConversation(senderAddress = "+14155550101", threadId = 10L)
        composeRule.waitUntil(timeoutMillis = 3_000L) { vm.uiState.value.messages.size == 2 }

        val target =
            vm.uiState.value.messages
                .first()
        val heartEmoji = DEFAULT_QUICK_REACTION_EMOJIS[1]
        vm.sendQuickReaction(targetMessage = target, emoji = heartEmoji)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            smsGateway.sentBodies.size == 1 && !vm.uiState.value.isSendingReply
        }

        assertEquals("Removed a heart from \u201CDinner at 7?\u201D", smsGateway.sentBodies.single())
        assertEquals(TapbackAction.REMOVE, SmsTapbackParser.parse(smsGateway.sentBodies.single())?.action)
        assertEquals("Reaction removed", vm.uiState.value.actionFeedbackMessage)
    }

    @Test
    fun `group MMS sendQuickReaction toggles add then remove across all group recipients`() {
        val mmsCoordinator = CapturingMmsCoordinator()
        val smsGateway = CapturingSmsGateway()
        val repo = MutableThreadRepo(isGroup = true)
        val vm = createViewModel(repo = repo, smsGateway = smsGateway, mmsCoordinator = mmsCoordinator)

        vm.bindConversation(senderAddress = "+14155550101", threadId = 55L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.isGroupMmsThread && vm.uiState.value.messages.size == 1
        }

        val target =
            vm.uiState.value.messages
                .first()
        vm.sendQuickReaction(targetMessage = target, emoji = "👍")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            mmsCoordinator.sentRequests.size == 1 && !vm.uiState.value.isSendingReply
        }
        assertEquals("Liked \u201CDinner at 7?\u201D", mmsCoordinator.sentRequests[0].textBody)

        repo.appendOutboundGroupMms(body = mmsCoordinator.sentRequests[0].textBody.orEmpty(), providerId = 2L, ts = 1_730_000_200_000L)
        vm.bindConversation(senderAddress = "+14155550101", threadId = 55L)
        composeRule.waitUntil(timeoutMillis = 3_000L) { vm.uiState.value.messages.size == 2 }

        vm.sendQuickReaction(targetMessage = target, emoji = "👍")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            mmsCoordinator.sentRequests.size == 2 && !vm.uiState.value.isSendingReply
        }
        assertTrue(smsGateway.sentBodies.isEmpty())
        assertEquals("Removed a like from \u201CDinner at 7?\u201D", mmsCoordinator.sentRequests[1].textBody)
        assertEquals(listOf("+14155550101", "+14155550102"), mmsCoordinator.sentRequests[1].recipients)
        assertEquals("Reaction removed", vm.uiState.value.actionFeedbackMessage)
    }

    private fun createViewModel(
        repo: MutableThreadRepo,
        smsGateway: CapturingSmsGateway,
        mmsCoordinator: CapturingMmsCoordinator = CapturingMmsCoordinator(),
        metadataDao: FakeAppMetadataDao = FakeAppMetadataDao(),
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, smsGateway, NoOpNotifications, NoOpSorter),
            activeSimProvider = FakeSimProvider,
            contactsResolver = FakeContactsResolver,
            mmsTransportCoordinator = mmsCoordinator,
            mmsAttachmentUriLoader = FakeAttachmentLoader,
            mmsCarrierConfigResolver = FakeCarrierConfigResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            appMetadataDao = metadataDao,
            ioDispatcher = Dispatchers.Unconfined,
        )

    private class MutableThreadRepo(
        private val isGroup: Boolean,
    ) : TelephonyThreadRepository {
        private val participants =
            if (isGroup) listOf("+14155550101", "+14155550102", "+14155550199") else listOf("+14155550101")
        private val records =
            mutableListOf(
                ThreadSmsRecord(
                    providerId = 1L,
                    threadId = if (isGroup) 55L else 10L,
                    address = "+14155550101",
                    body = "Dinner at 7?",
                    timestampEpochMs = 1_730_000_100_000L,
                    smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                    subId = 1,
                    isRead = true,
                    isMms = isGroup,
                    mmsDownloadState = MmsDownloadState.DOWNLOADED,
                    participantAddresses = participants,
                ),
            )

        fun appendOutboundSms(
            body: String,
            providerId: Long,
            ts: Long,
        ) {
            records +=
                ThreadSmsRecord(
                    providerId = providerId,
                    threadId = 10L,
                    address = "+14155550101",
                    body = body,
                    timestampEpochMs = ts,
                    smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    subId = 1,
                    isRead = true,
                )
        }

        fun appendOutboundGroupMms(
            body: String,
            providerId: Long,
            ts: Long,
        ) {
            records +=
                ThreadSmsRecord(
                    providerId = providerId,
                    threadId = 55L,
                    address = "+14155550101",
                    body = body,
                    timestampEpochMs = ts,
                    smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
                    subId = 1,
                    isRead = true,
                    isMms = true,
                    mmsDownloadState = MmsDownloadState.DOWNLOADED,
                    participantAddresses = participants,
                )
        }

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = records.toList()

        override suspend fun loadThreadParticipants(threadId: Long): List<String> = participants

        override suspend fun resolveThreadId(address: String): Long = if (isGroup) 55L else 10L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0
    }

    private class CapturingSmsGateway : SmsTransportGateway {
        val sentBodies = mutableListOf<String>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: android.app.PendingIntent?,
        ) {
            sentBodies += body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: android.app.PendingIntent?,
        ) = Unit
    }

    private class CapturingMmsCoordinator : MmsTransportCoordinator {
        val sentRequests = mutableListOf<OutboundMmsRequest>()
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            sentRequests += request
            return MmsSubmissionResult.InFlight(
                transferId = "tx-${sentRequests.size}",
                mmsId = 900L + sentRequests.size,
                stagedContentUri = Uri.parse("content://mms/staged/${sentRequests.size}"),
                slotId = "slot-${sentRequests.size}",
            )
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("Unused")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("Unused")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("Unused")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }

    private object FakeSimProvider : ActiveSimProvider {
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

    private object FakeContactsResolver : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = true

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private object FakeCarrierConfigResolver : MmsCarrierConfigResolver {
        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
            MmsCarrierConfig(
                subscriptionId = subscriptionId,
                groupMmsEnabled = true,
                maxMessageSizeBytes = 307_200,
            )
    }

    private object FakeAttachmentLoader : MmsAttachmentUriLoader {
        override fun inspectUri(uri: Uri): DraftMmsAttachment =
            DraftMmsAttachment(
                uri = uri.toString(),
                contentType = "image/jpeg",
                displayName = "photo.jpg",
                sizeBytes = 1024L,
            )

        override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
            MmsAttachmentInput(
                contentType = "image/jpeg",
                bytes = ByteArray(16) { 1 },
                filename = "photo.jpg",
            )
    }

    private object NoOpNotifications : SmsNotificationDispatcher {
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

    private object NoOpSorter : BackgroundInboxSorter {
        override val sortingState = MutableStateFlow<InboxSortingState>(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }
}
