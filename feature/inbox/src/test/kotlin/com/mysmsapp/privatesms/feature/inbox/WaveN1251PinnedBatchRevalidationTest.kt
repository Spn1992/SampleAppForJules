package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageDao
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1251PinnedBatchRevalidationTest {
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
                smsTransportGateway = NoOpTransportGateway,
                notificationDispatcher = NoOpNotificationDispatcher,
                backgroundInboxSorter = NoOpInboxSorter,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Suppress("LongMethod")
    @Test
    fun `ten pinned messages deduplicate unchanged emissions and batch revalidation queries on changes`() =
        runBlocking {
            val threadId = 77L
            val sender = "+15550100077"
            val baseTs = 1_800_000_000_000L

            // Seed 10 pinned messages (8 SMS + 2 MMS) with matching PROVIDER_BACKED metadata.
            val pins =
                (1..10).map { index ->
                    val isMms = index > 8
                    val protocol = if (isMms) MessageProtocol.MMS else MessageProtocol.SMS
                    val providerId = 1_000L + index
                    val messageId = if (isMms) "mms:$providerId" else "sms:$providerId"
                    db.vaultTrashDao().insertMessageMeta(
                        sampleMeta(
                            threadId = threadId,
                            address = sender,
                            protocol = protocol,
                            providerId = providerId,
                            ts = baseTs + index * 1_000L,
                        ),
                    )
                    PinnedMessageEntity(
                        threadId = threadId,
                        messageId = messageId,
                        previewText = "Pin #$index",
                        messageTimestampEpochMillis = baseTs + index * 1_000L,
                        pinnedAtEpochMillis = baseTs + index * 10_000L,
                    )
                }
            db.pinnedMessageDao().pinMessages(pins)

            val countingTrashDao = CountingVaultTrashDao(db.vaultTrashDao())
            val countingPinnedDao = CountingPinnedMessageDao(db.pinnedMessageDao())
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = FakeThreadRepo(threadId, sender, loadedSmsIds = listOf(1_001L)),
                    outboundSmsCustodyHandler = outboundHandler,
                    ioDispatcher = Dispatchers.Unconfined,
                    pinnedMessageDao = countingPinnedDao,
                    vaultTrashDao = countingTrashDao,
                    appMetadataDao = db.appMetadataDao(),
                )

            vm.bindConversation(senderAddress = sender, threadId = threadId)

            val expectedInitialOrder = pins.sortedWith(PIN_ORDER).map { it.messageId }
            assertEquals(
                expectedInitialOrder,
                vm.uiState.value.pinnedMessages
                    .map { it.messageId },
            )
            assertEquals(0, countingTrashDao.perPinFindByProviderMessageCalls.get())
            assertEquals(0, countingTrashDao.perPinFindTombstoneCalls.get())
            assertEquals(0, countingTrashDao.perPinVaultCheckCalls.get())
            assertEquals(1, countingTrashDao.getAllVaultedThreadsCalls.get())
            assertEquals(2, countingTrashDao.batchFindByProviderMessagesCalls.get())
            assertEquals(2, countingTrashDao.batchFindTombstonesCalls.get())

            // Unrelated message_meta write triggers Room invalidation on observePinnedMessages,
            // but unchanged emissions must be deduplicated with 0 revalidation queries.
            countingTrashDao.reset()
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(
                    threadId = threadId,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerId = 9_999L,
                    ts = baseTs + 999_000L,
                ),
            )
            assertEquals(0, countingTrashDao.totalRevalidationCalls())
            assertEquals(
                expectedInitialOrder,
                vm.uiState.value.pinnedMessages
                    .map { it.messageId },
            )

            // Adding an 11th pin changes the stream and triggers bounded batch revalidation.
            countingTrashDao.reset()
            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(
                    threadId = threadId,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerId = 1_011L,
                    ts = baseTs + 11_000L,
                ),
            )
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:1011",
                    previewText = "Pin #11",
                    messageTimestampEpochMillis = baseTs + 11_000L,
                    pinnedAtEpochMillis = baseTs + 110_000L,
                ),
            )
            assertEquals(11, vm.uiState.value.pinnedMessages.size)
            assertEquals(
                "sms:1011",
                vm.uiState.value.pinnedMessages
                    .first()
                    .messageId,
            )
            assertEquals(0, countingTrashDao.perPinFindByProviderMessageCalls.get())
            assertEquals(0, countingTrashDao.perPinFindTombstoneCalls.get())
            assertEquals(1, countingTrashDao.getAllVaultedThreadsCalls.get())
            assertEquals(2, countingTrashDao.batchFindByProviderMessagesCalls.get())
            assertEquals(2, countingTrashDao.batchFindTombstonesCalls.get())

            // Pre-registered vault metadata update must bypass deduplication and clear displayed pins.
            countingTrashDao.reset()
            VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact(
                rawAddress = sender,
                displayName = "Vaulted Contact",
                nowMillis = baseTs + 200_000L,
            )
            assertTrue(
                vm.uiState.value.pinnedMessages
                    .isEmpty(),
            )
            assertEquals(1, countingTrashDao.getAllVaultedThreadsCalls.get())
            assertEquals(0, countingTrashDao.batchFindByProviderMessagesCalls.get())
        }

    @Test
    fun `malformed pre-registered vault JSON fails closed and clears displayed pins`() =
        runBlocking {
            val threadId = 78L
            val sender = "+15550100078"
            val baseTs = 1_800_000_000_000L

            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(
                    threadId = threadId,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerId = 2_001L,
                    ts = baseTs,
                ),
            )
            db.pinnedMessageDao().pinMessage(
                PinnedMessageEntity(
                    threadId = threadId,
                    messageId = "sms:2001",
                    previewText = "Secret pin",
                    messageTimestampEpochMillis = baseTs,
                    pinnedAtEpochMillis = baseTs,
                ),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupt-json",
                    createdAtEpochMillis = baseTs,
                    updatedAtEpochMillis = baseTs,
                ),
            )

            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository = FakeThreadRepo(threadId, sender, loadedSmsIds = listOf(2_001L)),
                    outboundSmsCustodyHandler = outboundHandler,
                    ioDispatcher = Dispatchers.Unconfined,
                    pinnedMessageDao = db.pinnedMessageDao(),
                    vaultTrashDao = db.vaultTrashDao(),
                    appMetadataDao = db.appMetadataDao(),
                )

            vm.bindConversation(senderAddress = sender, threadId = threadId)
            assertTrue(
                vm.uiState.value.pinnedMessages
                    .isEmpty(),
            )
        }

    @Test
    fun `multiple stale pins are removed in a single batched unpinByMessageIds call`() =
        runBlocking {
            val threadId = 79L
            val sender = "+15550100079"
            val baseTs = 1_800_000_000_000L

            db.vaultTrashDao().insertMessageMeta(
                sampleMeta(
                    threadId = threadId,
                    address = sender,
                    protocol = MessageProtocol.SMS,
                    providerId = 3_001L,
                    ts = baseTs,
                ),
            )
            db.pinnedMessageDao().pinMessages(
                listOf(
                    PinnedMessageEntity(threadId, "sms:3001", "Valid pin", baseTs, baseTs + 1_000L),
                    PinnedMessageEntity(threadId, "sms:3002", "Stale pin 1", baseTs, baseTs + 2_000L),
                    PinnedMessageEntity(threadId, "sms:3003", "Stale pin 2", baseTs, baseTs + 3_000L),
                ),
            )

            val countingPinnedDao = CountingPinnedMessageDao(db.pinnedMessageDao())
            val vm =
                LiveConversationViewModel(
                    scopedInboxRepository = scopedRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    telephonyThreadRepository =
                        FakeThreadRepo(
                            threadId = threadId,
                            sender = sender,
                            loadedSmsIds = listOf(3_001L),
                            hasMoreOlder = false,
                        ),
                    outboundSmsCustodyHandler = outboundHandler,
                    ioDispatcher = Dispatchers.Unconfined,
                    pinnedMessageDao = countingPinnedDao,
                    vaultTrashDao = db.vaultTrashDao(),
                    appMetadataDao = db.appMetadataDao(),
                )

            vm.bindConversation(senderAddress = sender, threadId = threadId)

            assertEquals(
                listOf("sms:3001"),
                vm.uiState.value.pinnedMessages
                    .map { it.messageId },
            )
            assertEquals(0, countingPinnedDao.unpinIfMatchesCalls.get())
            assertEquals(1, countingPinnedDao.unpinByMessageIdsCalls.get())
            assertEquals(listOf("sms:3001"), db.pinnedMessageDao().getPinnedMessages(threadId).map { it.messageId })
        }

    private fun sampleMeta(
        threadId: Long,
        address: String,
        protocol: MessageProtocol,
        providerId: Long,
        ts: Long,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = protocol,
            providerMessageId = providerId,
            storageState = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = ts,
            isRead = true,
            displayTitle = address,
            previewSummary = "Preview $providerId",
            createdAtMillis = ts,
            updatedAtMillis = ts,
        )

    private class CountingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val getAllVaultedThreadsCalls = AtomicInteger(0)
        val perPinVaultCheckCalls = AtomicInteger(0)
        val perPinFindByProviderMessageCalls = AtomicInteger(0)
        val perPinFindTombstoneCalls = AtomicInteger(0)
        val batchFindByProviderMessagesCalls = AtomicInteger(0)
        val batchFindTombstonesCalls = AtomicInteger(0)

        fun reset() {
            getAllVaultedThreadsCalls.set(0)
            perPinVaultCheckCalls.set(0)
            perPinFindByProviderMessageCalls.set(0)
            perPinFindTombstoneCalls.set(0)
            batchFindByProviderMessagesCalls.set(0)
            batchFindTombstonesCalls.set(0)
        }

        fun totalRevalidationCalls(): Int =
            getAllVaultedThreadsCalls.get() +
                perPinVaultCheckCalls.get() +
                perPinFindByProviderMessageCalls.get() +
                perPinFindTombstoneCalls.get() +
                batchFindByProviderMessagesCalls.get() +
                batchFindTombstonesCalls.get()

        override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
            getAllVaultedThreadsCalls.incrementAndGet()
            return delegate.getAllVaultedThreads()
        }

        override suspend fun isThreadOrNormalizedAddressesVaulted(
            threadId: Long?,
            normalizedAddressKeys: Collection<String>,
        ): Boolean {
            perPinVaultCheckCalls.incrementAndGet()
            return delegate.isThreadOrNormalizedAddressesVaulted(threadId, normalizedAddressKeys)
        }

        override suspend fun findByProviderMessage(
            protocol: MessageProtocol,
            providerMessageId: Long,
        ): MessageMetaEntity? {
            perPinFindByProviderMessageCalls.incrementAndGet()
            return delegate.findByProviderMessage(protocol, providerMessageId)
        }

        override suspend fun findTombstoneByProviderId(
            protocol: MessageProtocol,
            providerId: Long,
        ): SuppressionTombstoneEntity? {
            perPinFindTombstoneCalls.incrementAndGet()
            return delegate.findTombstoneByProviderId(protocol, providerId)
        }

        override suspend fun findByProviderMessages(
            protocol: MessageProtocol,
            providerMessageIds: List<Long>,
        ): List<MessageMetaEntity> {
            batchFindByProviderMessagesCalls.incrementAndGet()
            return delegate.findByProviderMessages(protocol, providerMessageIds)
        }

        override suspend fun findTombstonesByProviderIds(
            protocol: MessageProtocol,
            providerIds: List<Long>,
        ): List<SuppressionTombstoneEntity> {
            batchFindTombstonesCalls.incrementAndGet()
            return delegate.findTombstonesByProviderIds(protocol, providerIds)
        }
    }

    private class CountingPinnedMessageDao(
        private val delegate: PinnedMessageDao,
    ) : PinnedMessageDao by delegate {
        val unpinIfMatchesCalls = AtomicInteger(0)
        val unpinByMessageIdsCalls = AtomicInteger(0)

        override suspend fun unpinIfMatches(
            threadId: Long,
            messageId: String,
        ) {
            unpinIfMatchesCalls.incrementAndGet()
            delegate.unpinIfMatches(threadId, messageId)
        }

        override suspend fun unpinByMessageIds(messageIds: List<String>) {
            unpinByMessageIdsCalls.incrementAndGet()
            delegate.unpinByMessageIds(messageIds)
        }
    }

    private class FakeThreadRepo(
        private val threadId: Long,
        sender: String,
        loadedSmsIds: List<Long>,
        private val hasMoreOlder: Boolean = true,
    ) : TelephonyThreadRepository {
        private val records =
            loadedSmsIds.mapIndexed { idx, id ->
                ThreadSmsRecord(
                    providerId = id,
                    threadId = threadId,
                    address = sender,
                    body = "Body $id",
                    timestampEpochMs = 1_800_000_000_000L + idx * 1_000L,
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

    private companion object {
        val PIN_ORDER =
            compareByDescending<PinnedMessageEntity> { it.pinnedAtEpochMillis }
                .thenBy { it.messageId }

        val NoOpTransportGateway =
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
            }

        val NoOpNotificationDispatcher =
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
            }

        val NoOpInboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
    }
}
