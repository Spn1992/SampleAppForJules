package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveConversationAttachmentDraftPersistenceTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var outboundSmsCustodyHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        outboundSmsCustodyHandler = createOutboundHandler(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `persists staged attachments across thread rebind and deletes metadata when removed`() =
        runBlocking {
            val photoUri = "content://media/external/images/media/42".toUri()
            val loader = fakeAttachmentLoader(readableUris = setOf(photoUri.toString()))
            val vm1 = createViewModel(attachmentLoader = loader)
            vm1.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            vm1.onAddAttachments(listOf(photoUri))

            val key = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(42L, "+919820144120")!!
            assertNotNull(db.appMetadataDao().getByKey(key))

            val vm2 = createViewModel(attachmentLoader = loader)
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 42L)
            assertEquals(
                listOf(photoUri.toString()),
                vm2.uiState.value.pendingAttachments
                    .map { it.uri },
            )
            assertTrue(vm2.uiState.value.isDraftSaved)
            assertNotNull(vm2.uiState.value.mmsBudget)

            vm2.onRemoveAttachment(photoUri.toString())
            assertTrue(
                vm2.uiState.value.pendingAttachments
                    .isEmpty(),
            )
            assertNull(db.appMetadataDao().getByKey(key))
        }

    @Test
    fun `clears persisted attachment draft when MMS reply is sent`() =
        runBlocking {
            val photoUri = "content://media/external/images/media/55".toUri()
            val loader = fakeAttachmentLoader(readableUris = setOf(photoUri.toString()))
            val vm =
                createViewModel(
                    attachmentLoader = loader,
                    mmsTransportCoordinator = fakeMmsTransportCoordinator(),
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 55L)
            vm.onAddAttachments(listOf(photoUri))

            val key = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(55L, "+919820144120")!!
            assertNotNull(db.appMetadataDao().getByKey(key))

            vm.onSendReply()
            assertTrue(
                vm.uiState.value.pendingAttachments
                    .isEmpty(),
            )
            assertNull(db.appMetadataDao().getByKey(key))
        }

    @Test
    fun `clears persisted attachment draft when reply is scheduled`() =
        runBlocking {
            val photoUri = "content://media/external/images/media/66".toUri()
            val loader = fakeAttachmentLoader(readableUris = setOf(photoUri.toString()))
            val dispatcher = mockk<ScheduledSmsRadioDispatcher>(relaxed = true)
            val vm =
                createViewModel(
                    attachmentLoader = loader,
                    scheduledSmsRadioDispatcher = dispatcher,
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 66L)
            vm.onAddAttachments(listOf(photoUri))

            val key = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(66L, "+919820144120")!!
            assertNotNull(db.appMetadataDao().getByKey(key))

            vm.onOpenScheduleSheet(nowEpochMillis = 1_700_000_000_000L)
            vm.onConfirmScheduleReply(nowEpochMillis = 1_700_000_000_000L)
            assertTrue(
                vm.uiState.value.pendingAttachments
                    .isEmpty(),
            )
            assertNull(db.appMetadataDao().getByKey(key))
        }

    @Test
    fun `filters invalid and unreadable URIs on restore and deletes stale metadata when all are dropped`() =
        runBlocking {
            val validUri = "content://media/external/images/media/71"
            val expiredUri = "content://media/external/images/media/72"
            val unsafeUri = "file:///data/data/secret.jpg"
            val mixedKey = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(71L, "+919820144120")!!
            db.appMetadataDao().upsertValue(
                key = mixedKey,
                value =
                    MmsDraftAttachmentCodec.encodeAttachments(
                        listOf(
                            DraftMmsAttachment(validUri, "image/jpeg", "ok.jpg", 1_024L),
                            DraftMmsAttachment(expiredUri, "image/jpeg", "expired.jpg", 1_024L),
                            DraftMmsAttachment(unsafeUri, "image/jpeg", "secret.jpg", 1_024L),
                        ),
                    ),
                nowMillis = 1_000L,
            )

            val loader = fakeAttachmentLoader(readableUris = setOf(validUri))
            val vmMixed = createViewModel(attachmentLoader = loader)
            vmMixed.bindConversation(senderAddress = "+919820144120", threadId = 71L)
            assertEquals(
                listOf(validUri),
                vmMixed.uiState.value.pendingAttachments
                    .map { it.uri },
            )

            val staleKey = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(72L, "+919820144121")!!
            db.appMetadataDao().upsertValue(
                key = staleKey,
                value =
                    MmsDraftAttachmentCodec.encodeAttachments(
                        listOf(
                            DraftMmsAttachment(expiredUri, "image/jpeg", "expired.jpg", 1_024L),
                            DraftMmsAttachment(unsafeUri, "image/jpeg", "secret.jpg", 1_024L),
                        ),
                    ),
                nowMillis = 1_000L,
            )

            val vmStale = createViewModel(attachmentLoader = loader)
            vmStale.bindConversation(senderAddress = "+919820144121", threadId = 72L)
            assertTrue(
                vmStale.uiState.value.pendingAttachments
                    .isEmpty(),
            )
            assertNull(db.appMetadataDao().getByKey(staleKey))
        }

    @Test
    fun `late attachment draft restore from previous thread does not overwrite switched thread`() =
        runBlocking {
            val threadAUri = "content://media/external/images/media/81"
            val threadBUri = "content://media/external/images/media/82"
            val keyA = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(81L, "+919820144181")!!
            val keyB = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(82L, "+919820144182")!!
            db.appMetadataDao().upsertValue(
                key = keyA,
                value = MmsDraftAttachmentCodec.encodeAttachments(listOf(DraftMmsAttachment(threadAUri, "image/jpeg", "a.jpg", 512L))),
                nowMillis = 1_000L,
            )
            db.appMetadataDao().upsertValue(
                key = keyB,
                value = MmsDraftAttachmentCodec.encodeAttachments(listOf(DraftMmsAttachment(threadBUri, "image/jpeg", "b.jpg", 512L))),
                nowMillis = 1_000L,
            )

            val releaseThreadAGate = CompletableDeferred<Unit>()
            val gatedDao = GatedAppMetadataDao(delegate = db.appMetadataDao(), gatedKey = keyA, gate = releaseThreadAGate)
            val vm =
                createViewModel(
                    attachmentLoader = fakeAttachmentLoader(readableUris = setOf(threadAUri, threadBUri)),
                    metadataDao = gatedDao,
                )

            vm.bindConversation(senderAddress = "+919820144181", threadId = 81L)
            vm.bindConversation(senderAddress = "+919820144182", threadId = 82L)
            assertEquals(
                listOf(threadBUri),
                vm.uiState.value.pendingAttachments
                    .map { it.uri },
            )

            releaseThreadAGate.complete(Unit)
            assertEquals(
                listOf(threadBUri),
                vm.uiState.value.pendingAttachments
                    .map { it.uri },
            )
        }

    @Test
    fun `stages encrypted tink draft that survives URI revocation and deletes on send`() =
        runBlocking {
            val draftStore = DraftMmsAttachmentStore.createForTest(context.filesDir)
            val sourceUri = "content://media/external/images/media/901".toUri()
            val readableSet = mutableSetOf(sourceUri.toString())
            val loader = stagedAwareAttachmentLoader(readableSet, draftStore)
            val sentRequests = mutableListOf<OutboundMmsRequest>()
            val coordinator = fakeMmsTransportCoordinator(onSend = { sentRequests += it })

            val vm1 =
                createViewModel(attachmentLoader = loader, mmsTransportCoordinator = coordinator, draftMmsAttachmentStore = draftStore)
            vm1.bindConversation(senderAddress = "+919820144120", threadId = 901L)
            vm1.onAddAttachments(listOf(sourceUri))

            val stagedUri =
                vm1.uiState.value.pendingAttachments
                    .single()
                    .uri
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(stagedUri))
            assertNotNull(draftStore.inspectStagedToken(stagedUri))

            // Simulate reboot / picker URI permission expiration
            readableSet.clear()

            val vm2 =
                createViewModel(attachmentLoader = loader, mmsTransportCoordinator = coordinator, draftMmsAttachmentStore = draftStore)
            vm2.bindConversation(senderAddress = "+919820144120", threadId = 901L)
            assertEquals(
                listOf(stagedUri),
                vm2.uiState.value.pendingAttachments
                    .map { it.uri },
            )

            vm2.onSendReply()
            assertEquals(1, sentRequests.size)
            assertEquals(1, sentRequests.single().attachments.size)
            assertNull(draftStore.inspectStagedToken(stagedUri))
            draftStore.clearAllStagedAttachments()
            Unit
        }

    @Test
    fun `deletes encrypted draft tink files on remove schedule and thread vault or trash`() =
        runBlocking {
            val draftStore = DraftMmsAttachmentStore.createForTest(context.filesDir)
            val uriA = "content://media/external/images/media/902".toUri()
            val uriB = "content://media/external/images/media/903".toUri()
            val loader = stagedAwareAttachmentLoader(mutableSetOf(uriA.toString(), uriB.toString()), draftStore)
            val dispatcher = mockk<ScheduledSmsRadioDispatcher>(relaxed = true)
            val vm =
                createViewModel(
                    attachmentLoader = loader,
                    scheduledSmsRadioDispatcher = dispatcher,
                    draftMmsAttachmentStore = draftStore,
                )
            vm.bindConversation(senderAddress = "+919820144120", threadId = 902L)
            vm.onAddAttachments(listOf(uriA, uriB))

            val (tokenA, tokenB) =
                vm.uiState.value.pendingAttachments
                    .map { it.uri }
            vm.onRemoveAttachment(tokenA)
            assertNull(draftStore.inspectStagedToken(tokenA))
            assertNotNull(draftStore.inspectStagedToken(tokenB))

            vm.onThreadMovedToVaultOrTrash()
            assertNull(draftStore.inspectStagedToken(tokenB))

            vm.onAddAttachments(listOf(uriA))
            val tokenScheduled =
                vm.uiState.value.pendingAttachments
                    .single()
                    .uri
            vm.onOpenScheduleSheet(nowEpochMillis = 1_700_000_000_000L)
            vm.onConfirmScheduleReply(nowEpochMillis = 1_700_000_000_000L)
            assertNull(draftStore.inspectStagedToken(tokenScheduled))
            draftStore.clearAllStagedAttachments()
            Unit
        }

    @Test
    fun `restore uses lightweight readability probes with zero full-payload reads`() =
        runBlocking {
            val draftStore = spyk(DraftMmsAttachmentStore.createForTest(context.filesDir))
            val stagedVideo = draftStore.stageAttachmentInput(MmsAttachmentInput("video/mp4", byteArrayOf(1, 2, 3), "clip.mp4"))!!
            val externalUri = "content://media/external/audio/media/950"
            val expiredUri = "content://media/external/audio/media/951"
            val key = LiveConversationViewModel.replyAttachmentsDraftMetadataKey(950L, "+919820144950")!!
            db.appMetadataDao().upsertValue(
                key = key,
                value =
                    MmsDraftAttachmentCodec.encodeAttachments(
                        listOf(
                            stagedVideo,
                            DraftMmsAttachment(externalUri, "audio/mp4", "voice.m4a", 1_024L),
                            DraftMmsAttachment(expiredUri, "audio/mp4", "gone.m4a", 1_024L),
                        ),
                    ),
                nowMillis = 1_000L,
            )

            var readCalls = 0
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment =
                        DraftMmsAttachment(uri.toString(), "audio/mp4", "voice.m4a", 1_024L)

                    override fun isAttachmentReadable(uri: Uri): Boolean = uri.toString() == externalUri

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                        readCalls += 1
                        return null
                    }
                }

            val vm = createViewModel(attachmentLoader = loader, draftMmsAttachmentStore = draftStore)
            vm.bindConversation(senderAddress = "+919820144950", threadId = 950L)

            assertEquals(
                listOf(stagedVideo.uri, externalUri),
                vm.uiState.value.pendingAttachments
                    .map { it.uri },
            )
            assertEquals(0, readCalls)
            verify(exactly = 0) { draftStore.readStagedAttachmentInput(any()) }
            draftStore.clearAllStagedAttachments()
            Unit
        }

    private fun createViewModel(
        attachmentLoader: MmsAttachmentUriLoader,
        mmsTransportCoordinator: MmsTransportCoordinator? = null,
        scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher? = null,
        metadataDao: AppMetadataDao = db.appMetadataDao(),
        draftMmsAttachmentStore: DraftMmsAttachmentStore? = null,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = fakeTelephonyRepository(),
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            smsRoleController = fakeSmsRoleController(),
            mmsTransportCoordinator = mmsTransportCoordinator,
            mmsAttachmentUriLoader = attachmentLoader,
            appMetadataDao = metadataDao,
            starredMessageDao = db.starredMessageDao(),
            scheduledSmsRadioDispatcher = scheduledSmsRadioDispatcher,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
            draftMmsAttachmentStore = draftMmsAttachmentStore,
        )

    private class GatedAppMetadataDao(
        private val delegate: AppMetadataDao,
        private val gatedKey: String,
        private val gate: CompletableDeferred<Unit>,
    ) : AppMetadataDao by delegate {
        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
            if (gatedKey in keys) {
                gate.await()
            }
            return delegate.getByKeys(keys)
        }
    }
}

private fun fakeAttachmentLoader(readableUris: Set<String>): MmsAttachmentUriLoader =
    object : MmsAttachmentUriLoader {
        override fun inspectUri(uri: Uri): DraftMmsAttachment =
            DraftMmsAttachment(
                uri = uri.toString(),
                contentType = "image/jpeg",
                displayName = "photo.jpg",
                sizeBytes = 2_048L,
            )

        override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? =
            if (uri.toString() in readableUris) {
                MmsAttachmentInput(
                    contentType = "image/jpeg",
                    bytes = byteArrayOf(1, 2, 3, 4),
                    filename = "photo.jpg",
                )
            } else {
                null
            }
    }

private fun fakeSmsRoleController(): SmsRoleController =
    object : SmsRoleController {
        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()

        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34
    }

private fun fakeTelephonyRepository(): TelephonyThreadRepository =
    object : TelephonyThreadRepository {
        override suspend fun resolveThreadId(address: String): Long = 42L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = emptyList()

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

private fun stagedAwareAttachmentLoader(
    readableUris: Set<String>,
    draftStore: DraftMmsAttachmentStore,
): MmsAttachmentUriLoader =
    object : MmsAttachmentUriLoader {
        override fun inspectUri(uri: Uri): DraftMmsAttachment {
            val raw = uri.toString()
            if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                return draftStore.inspectStagedToken(raw)
                    ?: DraftMmsAttachment(raw, "application/octet-stream", "missing", 0L)
            }
            return DraftMmsAttachment(raw, "image/jpeg", "photo.jpg", 2_048L)
        }

        override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
            val raw = uri.toString()
            if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                return draftStore.readStagedAttachmentInput(raw)
            }
            return if (raw in readableUris) {
                MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3, 4), "photo.jpg")
            } else {
                null
            }
        }
    }

private fun fakeMmsTransportCoordinator(onSend: (OutboundMmsRequest) -> Unit = {}): MmsTransportCoordinator =
    object : MmsTransportCoordinator {
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            onSend(request)
            return MmsSubmissionResult.InFlight(
                transferId = "tx-1",
                mmsId = 501L,
                stagedContentUri = "content://mms/staged/1".toUri(),
                slotId = "slot-1",
            )
        }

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

private fun createOutboundHandler(context: Context): OutboundSmsCustodyHandler =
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
