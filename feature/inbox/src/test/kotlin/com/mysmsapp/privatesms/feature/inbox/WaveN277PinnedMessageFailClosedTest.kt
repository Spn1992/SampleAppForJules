package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN277PinnedMessageFailClosedTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
                    object : SmsTransportGateway {
                        override fun sendTextSms(
                            subId: Int,
                            destinationAddress: String,
                            body: String,
                            sentIntent: PendingIntent?,
                        ) = Unit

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
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `vaulted pinned message on multi-page thread fails closed and clears stale pinned_messages row`() =
        runBlocking {
            val threadId = 10L
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(
                    threadId = threadId,
                    providerId = 101L,
                    state = MessageStorageState.VAULT_OWNED,
                ),
            )
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:101",
                    previewText = "LEAKED VAULT PLAINTEXT",
                    messageTimestampEpochMillis = 1_766_000_000_000L,
                    pinnedAtEpochMillis = 1_766_000_000_100L,
                ),
            )

            val vm = createViewModel(multiPageRepo(threadId = threadId, newerIds = listOf(201L, 202L), hasMoreOlder = true))
            vm.bindConversation(senderAddress = "+919820144120", threadId = threadId)

            assertNull(vm.uiState.value.pinnedMessage)
            assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
        }

    @Test
    fun `trashed and suppressed pinned messages fail closed on multi-page thread and delete stale rows`() =
        runBlocking {
            val threadId = 11L
            val metaId =
                db.vaultTrashDao().insertMessageMeta(
                    sampleMeta(
                        threadId = threadId,
                        providerId = 102L,
                        state = MessageStorageState.TRASH_OWNED,
                    ),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 102L,
                    suppressedProviderUri = "content://sms/102",
                    envelopeFingerprint = "fp-102",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = 1_766_000_000_000L,
                ),
            )
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:102",
                    previewText = "LEAKED TRASH PLAINTEXT",
                    messageTimestampEpochMillis = 1_766_000_000_000L,
                    pinnedAtEpochMillis = 1_766_000_000_100L,
                ),
            )

            val vm = createViewModel(multiPageRepo(threadId = threadId, newerIds = listOf(203L), hasMoreOlder = true))
            vm.bindConversation(senderAddress = "+919820144120", threadId = threadId)

            assertNull(vm.uiState.value.pinnedMessage)
            assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
        }

    @Test
    fun `orphaned pinned message on empty thread or missing meta fails closed and clears stale row`() =
        runBlocking {
            val threadId = 12L
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:999",
                    previewText = "ORPHANED PREVIEW",
                    messageTimestampEpochMillis = 1_766_000_000_000L,
                    pinnedAtEpochMillis = 1_766_000_000_100L,
                ),
            )

            // Empty thread even with hasMoreOlder = true
            val vm = createViewModel(multiPageRepo(threadId = threadId, newerIds = emptyList(), hasMoreOlder = true))
            vm.bindConversation(senderAddress = "+919820144120", threadId = threadId)

            assertNull(vm.uiState.value.pinnedMessage)
            assertNull(db.pinnedMessageDao().getPinnedMessage(threadId))
        }

    @Test
    fun `provider-backed unsuppressed older pinned message remains visible and verified on multi-page thread`() =
        runBlocking {
            val threadId = 13L
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(
                    threadId = threadId,
                    providerId = 105L,
                    state = MessageStorageState.PROVIDER_BACKED,
                ),
            )
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:105",
                    previewText = "Valid older pin",
                    messageTimestampEpochMillis = 1_766_000_000_000L,
                    pinnedAtEpochMillis = 1_766_000_000_100L,
                ),
            )

            val vm = createViewModel(multiPageRepo(threadId = threadId, newerIds = listOf(205L, 206L), hasMoreOlder = true))
            vm.bindConversation(senderAddress = "+919820144120", threadId = threadId)

            val pinned = vm.uiState.value.pinnedMessage
            assertEquals("sms:105", pinned?.messageId)
            assertTrue(pinned?.isVerifiedProviderBacked == true)
        }

    private fun createViewModel(repo: TelephonyThreadRepository): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            ioDispatcher = Dispatchers.Unconfined,
            pinnedMessageDao = db.pinnedMessageDao(),
            vaultTrashDao = db.vaultTrashDao(),
        )

    private fun sampleMeta(
        threadId: Long,
        providerId: Long,
        state: MessageStorageState,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = "+919820144120",
            protocol = MessageProtocol.SMS,
            providerMessageId = providerId,
            storageState = state,
            timestampMillis = 1_766_000_000_000L,
            isRead = true,
            displayTitle = "+919820144120",
            previewSummary = "Preview $providerId",
            createdAtMillis = 1_766_000_000_000L,
            updatedAtMillis = 1_766_000_000_000L,
        )

    private fun multiPageRepo(
        threadId: Long,
        newerIds: List<Long>,
        hasMoreOlder: Boolean,
    ): TelephonyThreadRepository =
        object : TelephonyThreadRepository {
            private val records =
                newerIds.mapIndexed { idx, id ->
                    ThreadSmsRecord(
                        providerId = id,
                        threadId = threadId,
                        address = "+919820144120",
                        body = "Body $id",
                        timestampEpochMs = 1_766_000_100_000L + idx * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }

            override suspend fun loadMessagesForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): List<ThreadSmsRecord> = records

            override suspend fun loadMessagesPageForThread(
                threadId: Long,
                fallbackAddress: String?,
                beforeTimestampEpochMs: Long?,
                pageSize: Int,
                beforeCursor: ThreadMessageCursor?,
            ): ThreadMessagePage =
                if (beforeTimestampEpochMs == null && beforeCursor == null) {
                    ThreadMessagePage(records = records, hasMoreOlder = hasMoreOlder)
                } else {
                    ThreadMessagePage(records = emptyList(), hasMoreOlder = false)
                }

            override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

            override suspend fun readThreadSignature(
                threadId: Long,
                fallbackAddress: String?,
            ): ThreadChangeSignature =
                ThreadChangeSignature(
                    smsCount = records.size,
                    maxSmsId = records.maxOfOrNull { it.providerId } ?: 0L,
                    mmsCount = 0,
                    maxMmsId = 0L,
                    latestSmsStatusHash = 0,
                    latestMmsStatusHash = 0,
                )

            override suspend fun resolveThreadId(address: String): Long = threadId

            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = 0

            override suspend fun loadDraftForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): String? = null

            override suspend fun saveDraft(
                threadId: Long,
                address: String,
                body: String,
            ): Boolean = true

            override suspend fun clearDraft(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = 0

            override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
        }
}
