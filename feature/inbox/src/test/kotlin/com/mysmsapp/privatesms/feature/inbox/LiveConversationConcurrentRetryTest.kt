package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LiveConversationConcurrentRetryTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var smsProvider: GatedTestSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(GatedTestSmsProvider::class.java, "sms")
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedInboxRepository = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `double-tapping SMS retry dispatches once, marks bubble SENDING immediately, and releases URI on completion`() {
        val smsId = smsProvider.seedFailedRow(id = 10L, address = "+919876543210", body = "Failed SMS", subId = 1)
        val smsUri = "content://sms/$smsId"
        val smsGate = CompletableDeferred<Unit>()
        val smsTransport = RecordingSmsTransportGateway()
        val smsHandler = buildGatedSmsHandler(smsGate, smsTransport)
        val coordinator = GatedMmsCoordinator()

        val vm =
            buildViewModel(
                records = listOf(failedSmsRecord(smsId, "Failed SMS")),
                smsHandler = smsHandler,
                coordinator = coordinator,
            )
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        assertEquals(
            OutboundMessageStatus.FAILED,
            vm.uiState.value.outboundMetaByMessageId["sms:$smsId"]
                ?.status,
        )

        // Rapid double-tap across both single-message entry points
        vm.onRetryFailedMessage(smsUri)
        assertEquals(
            "Failed SMS bubble must transition to SENDING immediately before dispatch completes",
            OutboundMessageStatus.SENDING,
            vm.uiState.value.outboundMetaByMessageId["sms:$smsId"]
                ?.status,
        )
        vm.onRetryFailedMessage(smsUri)
        vm.onRetryFailedMessageWithSim(smsUri, subscriptionId = 1)
        ShadowLooper.idleMainLooper()

        // Release in-flight SMS retry
        smsGate.complete(Unit)
        ShadowLooper.idleMainLooper()
        assertEquals("Rapid taps must dispatch SMS only once", 1, smsTransport.dispatchCount.get())

        // Re-fail the row and verify URI was released in finally so a subsequent retry succeeds
        smsProvider.setRowType(smsId, Telephony.Sms.MESSAGE_TYPE_FAILED)
        vm.onRetryFailedMessage(smsUri)
        ShadowLooper.idleMainLooper()
        assertEquals("Subsequent retry after completion must be allowed", 2, smsTransport.dispatchCount.get())
    }

    @Test
    fun `double-tapping MMS retry dispatches once and releases URI after rejection or cancellation`() {
        val mmsGate = CompletableDeferred<MmsSubmissionResult>()
        val coordinator =
            GatedMmsCoordinator(
                retryHandler = { _, _ -> mmsGate.await() },
            )
        val vm =
            buildViewModel(
                records = listOf(failedMmsRecord(42L, "Failed MMS")),
                smsHandler = createNoOpOutboundSmsCustodyHandler(context),
                coordinator = coordinator,
            )
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        vm.onRetryFailedMessage("content://mms/42")
        vm.onRetryFailedMessage("content://mms/42")
        vm.onRetryFailedMessageWithSim("content://mms/42", subscriptionId = 1)
        ShadowLooper.idleMainLooper()

        assertEquals("Only one MMS retry coroutine should dispatch while in flight", 1, coordinator.retryCalls.size)

        mmsGate.completeExceptionally(CancellationException("cancelled"))
        ShadowLooper.idleMainLooper()

        // After cancellation, URI must be released in finally so a later retry dispatches
        val rejectedError = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_DATA_DISABLED)
        coordinator.retryHandler = { _, _ -> MmsSubmissionResult.Rejected(rejectedError) }
        vm.onRetryFailedMessage("content://mms/42")
        ShadowLooper.idleMainLooper()
        assertEquals("Retry after cancellation must not be wedged", 2, coordinator.retryCalls.size)
        assertEquals(
            OutboundMessageStatus.FAILED,
            vm.uiState.value.outboundMetaByMessageId["mms:42"]
                ?.status,
        )
    }

    @Test
    fun `retryAllFailedMessages skips URI already in flight from single-bubble retry`() {
        val mms42Gate = CompletableDeferred<MmsSubmissionResult>()
        val coordinator =
            GatedMmsCoordinator(
                retryHandler = { mmsId, _ ->
                    if (mmsId == 42L) {
                        mms42Gate.await()
                    } else {
                        inFlightMms(mmsId)
                    }
                },
            )
        val vm =
            buildViewModel(
                records =
                    listOf(
                        failedMmsRecord(42L, "Failed MMS 1", timestamp = 1_764_920_040_000L),
                        failedMmsRecord(43L, "Failed MMS 2", timestamp = 1_764_920_050_000L),
                    ),
                smsHandler = createNoOpOutboundSmsCustodyHandler(context),
                coordinator = coordinator,
            )
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        // Start single-bubble retry for MMS 42 (stays suspended at mms42Gate)
        vm.onRetryFailedMessage("content://mms/42")
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(42L), coordinator.retryCalls.map { it.first })

        // Trigger batch retry while MMS 42 is in flight -> must skip 42 and only dispatch 43
        vm.retryAllFailedMessages()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(42L, 43L), coordinator.retryCalls.map { it.first })

        mms42Gate.complete(inFlightMms(42L))
        ShadowLooper.idleMainLooper()
        assertEquals("Each failed message must dispatch at most once", listOf(42L, 43L), coordinator.retryCalls.map { it.first })
    }

    @Test
    fun `single-bubble retry is ignored while retryAllFailedMessages is in flight and rebind releases claimed URIs`() {
        val mms42Gate = CompletableDeferred<MmsSubmissionResult>()
        val coordinator =
            GatedMmsCoordinator(
                retryHandler = { mmsId, _ ->
                    if (mmsId == 42L) {
                        mms42Gate.await()
                    } else {
                        inFlightMms(mmsId)
                    }
                },
            )
        val vm =
            buildViewModel(
                records =
                    listOf(
                        failedMmsRecord(42L, "Failed MMS 1", timestamp = 1_764_920_040_000L),
                        failedMmsRecord(43L, "Failed MMS 2", timestamp = 1_764_920_050_000L),
                    ),
                smsHandler = createNoOpOutboundSmsCustodyHandler(context),
                coordinator = coordinator,
            )
        vm.bindConversation(senderAddress = "+919876543210", threadId = 10L)
        ShadowLooper.idleMainLooper()

        // Batch retry starts (oldest-first: 42L suspends at mms42Gate, 43L is also claimed by batch)
        vm.retryAllFailedMessages()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(42L), coordinator.retryCalls.map { it.first })

        // Single taps on both 42L and 43L while batch is active must be ignored
        vm.onRetryFailedMessage("content://mms/42")
        vm.onRetryFailedMessageWithSim("content://mms/43", subscriptionId = 1)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(42L), coordinator.retryCalls.map { it.first })

        // Complete batch -> 43L dispatches once
        mms42Gate.complete(inFlightMms(42L))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(42L, 43L), coordinator.retryCalls.map { it.first })

        // Verify URIs were released after batch completion so a fresh retry dispatches cleanly
        coordinator.retryHandler = { mmsId, _ -> inFlightMms(mmsId) }
        vm.onRetryFailedMessage("content://mms/43")
        ShadowLooper.idleMainLooper()
        assertTrue(coordinator.retryCalls.count { it.first == 43L } == 2)
    }

    private fun buildGatedSmsHandler(
        gate: CompletableDeferred<Unit>,
        transport: RecordingSmsTransportGateway,
    ): OutboundSmsCustodyHandler {
        val dao =
            object : AppMetadataDao {
                override suspend fun getByKey(key: String): AppMetadataEntity {
                    gate.await()
                    return AppMetadataEntity(
                        metadataKey = key,
                        metadataValue = "false",
                        createdAtEpochMillis = 0L,
                        updatedAtEpochMillis = 0L,
                    )
                }

                override fun observeByKey(key: String): Flow<AppMetadataEntity?> = emptyFlow()

                override suspend fun upsert(entity: AppMetadataEntity) = Unit

                override suspend fun deleteByKey(key: String) = Unit
            }
        return OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = transport,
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
            providerStore =
                TelephonySmsProviderStore(
                    context = context,
                    backgroundInboxSorter =
                        object : BackgroundInboxSorter {
                            override val sortingState: StateFlow<InboxSortingState> =
                                MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

                            override fun syncAuthorizationState() = Unit

                            override fun startInitialSortIfAuthorized() = Unit
                        },
                ),
            preferenceReader = TelephonyMetadataPreferenceReader(context, dao),
            activeSimProvider = testSimProvider(),
        )
    }

    private fun buildViewModel(
        records: List<ThreadSmsRecord>,
        smsHandler: OutboundSmsCustodyHandler,
        coordinator: MmsTransportCoordinator,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedInboxRepository,
            offlinePassbookRepository = offlinePassbookRepository,
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(initialRecords = records, resolvedThreadId = 10L),
            outboundSmsCustodyHandler = smsHandler,
            activeSimProvider = testSimProvider(),
            mmsTransportCoordinator = coordinator,
            mmsAttachmentUriLoader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment =
                        DraftMmsAttachment(
                            uri = uri.toString(),
                            contentType = "image/jpeg",
                            displayName = "photo.jpg",
                            sizeBytes = 128L,
                        )

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = byteArrayOf(1, 2, 3),
                            filename = "photo.jpg",
                        )
                },
            mmsCarrierConfigResolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                        MmsCarrierConfig(subscriptionId = subscriptionId, maxMessageSizeBytes = 307_200)
                },
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )

    private fun failedSmsRecord(
        id: Long,
        body: String,
        timestamp: Long = 1_764_920_040_000L,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = 10L,
            address = "+919876543210",
            body = body,
            timestampEpochMs = timestamp,
            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
            subId = 1,
            isRead = true,
            isMms = false,
        )

    private fun failedMmsRecord(
        id: Long,
        body: String,
        timestamp: Long = 1_764_920_040_000L,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = 10L,
            address = "+919876543210",
            body = body,
            timestampEpochMs = timestamp,
            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
            subId = 1,
            isRead = true,
            isMms = true,
        )

    private fun inFlightMms(mmsId: Long): MmsSubmissionResult.InFlight =
        MmsSubmissionResult.InFlight(
            transferId = "tx-$mmsId",
            mmsId = mmsId,
            stagedContentUri = Uri.parse("content://mms/staged/$mmsId"),
            slotId = "slot-$mmsId",
        )

    private fun testSimProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "SIM 1", "Carrier", isDefaultSms = true))

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        val dispatchCount = AtomicInteger(0)

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            dispatchCount.incrementAndGet()
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            dispatchCount.incrementAndGet()
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class GatedMmsCoordinator(
        var retryHandler: suspend (Long, Int?) -> MmsSubmissionResult = { mmsId, _ ->
            MmsSubmissionResult.InFlight(
                transferId = "tx-$mmsId",
                mmsId = mmsId,
                stagedContentUri = Uri.parse("content://mms/staged/$mmsId"),
                slotId = "slot-$mmsId",
            )
        },
    ) : MmsTransportCoordinator {
        override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())
        val retryCalls = CopyOnWriteArrayList<Pair<Long, Int?>>()

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
            throw AssertionError("Unexpected sendMultimediaMessage")

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = throw AssertionError("Unexpected handleInboundWapPush")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = throw AssertionError("Unexpected retryDownloadNotification")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = throw AssertionError("Blocking retryFailedOutboundMms must not be called")

        override suspend fun retryFailedOutboundMmsSuspend(
            mmsId: Long,
            subscriptionIdOverride: Int?,
            onBeforeRadioDispatch: suspend (transferId: String, mmsId: Long) -> Unit,
        ): MmsSubmissionResult {
            retryCalls.add(mmsId to subscriptionIdOverride)
            val result = retryHandler(mmsId, subscriptionIdOverride)
            if (result is MmsSubmissionResult.InFlight) {
                onBeforeRadioDispatch(result.transferId, result.mmsId)
            }
            return result
        }

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }

    class GatedTestSmsProvider : ContentProvider() {
        private val rows = mutableMapOf<Long, ContentValues>()

        fun seedFailedRow(
            id: Long,
            address: String,
            body: String,
            subId: Int,
        ): Long {
            rows[id] =
                ContentValues().apply {
                    put(BaseColumns._ID, id)
                    put(Telephony.Sms.ADDRESS, address)
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.SUBSCRIPTION_ID, subId)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
                }
            return id
        }

        fun setRowType(
            id: Long,
            type: Int,
        ) {
            rows[id]?.put(Telephony.Sms.TYPE, type)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                projection
                    ?: arrayOf(
                        BaseColumns._ID,
                        Telephony.Sms.ADDRESS,
                        Telephony.Sms.BODY,
                        Telephony.Sms.SUBSCRIPTION_ID,
                        Telephony.Sms.TYPE,
                    )
            val cursor = MatrixCursor(cols)
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            val row = id?.let { rows[it] }
            if (row != null) {
                cursor.addRow(Array<Any?>(cols.size) { index -> row.get(cols[index]) })
            }
            return cursor
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            val existing = rows[id] ?: return 0
            if (selection != null && selection.contains(Telephony.Sms.TYPE)) {
                val expected = selectionArgs?.firstOrNull()?.toIntOrNull()
                if (existing.getAsInteger(Telephony.Sms.TYPE) != expected) return 0
            }
            if (values != null) {
                existing.putAll(values)
            }
            return 1
        }

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String = "vnd.android-dir/mms-sms"
    }
}
