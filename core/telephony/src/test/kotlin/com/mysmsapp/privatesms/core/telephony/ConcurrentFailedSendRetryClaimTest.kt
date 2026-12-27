package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConcurrentFailedSendRetryClaimTest {
    private lateinit var context: Context
    private lateinit var smsProvider: AtomicSelectionSmsProvider
    private lateinit var mmsProvider: AtomicSelectionMmsProvider
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var accessGuard: TelephonyAccessGuard

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(AtomicSelectionSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(AtomicSelectionMmsProvider::class.java, "mms")
        mmsProvider.reset(context.cacheDir)

        val providerInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(context)
                exported = false
                grantUriPermissions = true
            }
        Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)

        accessGuard = TelephonyAccessGuard(CompletedOnboardingStore(), HeldRoleController())
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = { 1_797_000_000_000L },
            )
    }

    @After
    fun tearDown() {
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
        mmsProvider.reset(context.cacheDir)
    }

    @Test
    fun `concurrent SMS retries on the same failed row claim once and dispatch once`() =
        runBlocking {
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val failedUri =
                store.insertFailedRow(
                    recipient = "+15550001111",
                    body = "Concurrent SMS retry",
                    subId = 1,
                    timestampEpochMs = 1_797_000_000_000L,
                )!!

            val bothReachedBarrier = CountDownLatch(2)
            val releaseGate = CompletableDeferred<Unit>()
            val barrierDao =
                BarrierAppMetadataDao(
                    onRead = {
                        bothReachedBarrier.countDown()
                        if (bothReachedBarrier.await(5, TimeUnit.SECONDS)) {
                            releaseGate.complete(Unit)
                        }
                        releaseGate.await()
                    },
                )
            val transport = CountingSmsTransportGateway()
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = transport,
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    providerStore = store,
                    preferenceReader = TelephonyMetadataPreferenceReader(context, barrierDao),
                    activeSimProvider = SingleActiveSimProvider(subId = 1),
                    smsRoleController = HeldRoleController(),
                )

            val results =
                listOf(
                    async(Dispatchers.IO) { handler.retryFailedSmsSuspend(failedUri) },
                    async(Dispatchers.IO) { handler.retryFailedSmsSuspend(failedUri) },
                ).awaitAll()

            val sentCount = results.count { it is OutboundSmsResult.Sent }
            val failedCount = results.count { it is OutboundSmsResult.Failed }
            assertEquals("Exactly one concurrent SMS retry must claim and send", 1, sentCount)
            assertEquals("Losing concurrent SMS retry must abort cleanly", 1, failedCount)
            assertEquals("SmsManager must be invoked exactly once", 1, transport.dispatchCount.get())
            assertEquals(
                Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                smsProvider.rowType(ContentUris.parseId(failedUri)),
            )
        }

    @Test
    fun `retrying SMS row already in outbox or sent fails safely without radio dispatch`() =
        runBlocking {
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val outboxUri =
                store.insertOutboxRow(
                    recipient = "+15550002222",
                    body = "Already sending",
                    subId = 1,
                )!!
            val sentUri =
                store.insertOutboxRow(
                    recipient = "+15550003333",
                    body = "Already sent",
                    subId = 1,
                )!!
            store.markRowSent(sentUri)

            val transport = CountingSmsTransportGateway()
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = transport,
                    notificationDispatcher = NoOpNotificationDispatcher(),
                    providerStore = store,
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsDeliveryReportsEnabled = false),
                    activeSimProvider = SingleActiveSimProvider(subId = 1),
                    smsRoleController = HeldRoleController(),
                )

            assertNull("readSmsRowForRetry must reject outbox rows", store.readSmsRowForRetry(outboxUri))
            assertNull("readSmsRowForRetry must reject sent rows", store.readSmsRowForRetry(sentUri))

            val outboxRetry = handler.retryFailedSmsSuspend(outboxUri)
            val sentRetry = handler.retryFailedSmsSuspend(sentUri)
            assertTrue(outboxRetry is OutboundSmsResult.Failed)
            assertTrue(sentRetry is OutboundSmsResult.Failed)
            assertEquals("Non-failed rows must never invoke SmsManager", 0, transport.dispatchCount.get())
        }

    @Test
    fun `resetRowToOutbox without requireFailedType preserves scheduled non-failed row reset`() {
        val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
        val outboxUri =
            store.insertOutboxRow(
                recipient = "+15550004444",
                body = "Scheduled row",
                subId = 1,
            )!!
        val smsId = ContentUris.parseId(outboxUri)
        smsProvider.setRowType(smsId, Telephony.Sms.MESSAGE_TYPE_QUEUED)

        val failedClaim = store.resetRowToOutbox(outboxUri, subId = 1, requireFailedType = true)
        assertEquals("Failed-only claim must not match non-failed row", 0, failedClaim)

        val scheduledReset = store.resetRowToOutbox(outboxUri, subId = 1, requireFailedType = false)
        assertEquals("Scheduled reset must still update non-failed row", 1, scheduledReset)
        assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, smsProvider.rowType(smsId))
    }

    @Test
    fun `concurrent MMS retries on the same failed row claim once and dispatch once`() =
        runBlocking {
            val persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
            val mmsGateway = CountingMmsSmsManagerGateway()
            val coordinator = createMmsCoordinator(persistenceAdapter, mmsGateway)

            val initial =
                coordinator.sendMultimediaMessageSuspend(
                    OutboundMmsRequest(
                        recipients = listOf("+15550005555"),
                        textBody = "Concurrent MMS retry",
                        subscriptionId = 1,
                    ),
                ) as MmsSubmissionResult.InFlight
            assertTrue(persistenceAdapter.markOutboundFailed(initial.mmsId, MmsResponseStatus.ERR_TRANSIENT_FAILURE))
            mmsGateway.sentCalls.clear()

            val bothReachedUpdate = CountDownLatch(2)
            mmsProvider.beforeUpdateHook = {
                bothReachedUpdate.countDown()
                bothReachedUpdate.await(5, TimeUnit.SECONDS)
            }

            val results =
                listOf(
                    async(Dispatchers.IO) { coordinator.retryFailedOutboundMmsSuspend(initial.mmsId) },
                    async(Dispatchers.IO) { coordinator.retryFailedOutboundMmsSuspend(initial.mmsId) },
                ).awaitAll()

            val inFlightCount = results.count { it is MmsSubmissionResult.InFlight }
            val rejectedCount = results.count { it is MmsSubmissionResult.Rejected }
            assertEquals("Exactly one concurrent MMS retry must claim and dispatch", 1, inFlightCount)
            assertEquals("Losing concurrent MMS retry must be rejected", 1, rejectedCount)
            assertEquals("SmsManager.sendMultimediaMessage must be invoked once", 1, mmsGateway.sentCalls.size)
            assertEquals(
                Telephony.Mms.MESSAGE_BOX_OUTBOX,
                persistenceAdapter.readPersistedMessage(initial.mmsId)?.messageBox,
            )
        }

    @Test
    fun `retrying MMS row already in outbox or sent is rejected without radio dispatch`() =
        runBlocking {
            val persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
            val mmsGateway = CountingMmsSmsManagerGateway()
            val coordinator = createMmsCoordinator(persistenceAdapter, mmsGateway)

            val outboxMms =
                coordinator.sendMultimediaMessageSuspend(
                    OutboundMmsRequest(
                        recipients = listOf("+15550006666"),
                        textBody = "Already outbox",
                        subscriptionId = 1,
                    ),
                ) as MmsSubmissionResult.InFlight
            val sentMms =
                coordinator.sendMultimediaMessageSuspend(
                    OutboundMmsRequest(
                        recipients = listOf("+15550007777"),
                        textBody = "Already sent",
                        subscriptionId = 1,
                    ),
                ) as MmsSubmissionResult.InFlight
            persistenceAdapter.markOutboundSent(
                mmsId = sentMms.mmsId,
                serverMessageId = "srv-1",
                responseStatus = MmsResponseStatus.OK,
                sentAt = EpochMillis(1_797_000_001_000L),
            )
            mmsGateway.sentCalls.clear()

            val outboxRetry = coordinator.retryFailedOutboundMmsSuspend(outboxMms.mmsId)
            val sentRetry = coordinator.retryFailedOutboundMmsSuspend(sentMms.mmsId)
            assertTrue("Outbox MMS retry must be rejected", outboxRetry is MmsSubmissionResult.Rejected)
            assertTrue("Sent MMS retry must be rejected", sentRetry is MmsSubmissionResult.Rejected)
            assertEquals("Non-failed MMS rows must never dispatch", 0, mmsGateway.sentCalls.size)
        }

    private fun createMmsCoordinator(
        persistenceAdapter: AndroidMmsProviderPersistenceAdapter,
        mmsGateway: CountingMmsSmsManagerGateway,
    ): DefaultMmsTransportCoordinator =
        DefaultMmsTransportCoordinator(
            context = context,
            accessGuard = accessGuard,
            carrierConfigResolver = AndroidMmsCarrierConfigResolver(mmsGateway),
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler = NoOpPruneScheduler(),
            persistenceAdapter = persistenceAdapter,
            smsManagerGateway = mmsGateway,
            logger = NoOpAppLogger(),
            clockEpochMs = { 1_797_000_000_000L },
            preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsDeliveryReportsEnabled = false),
            activeSimProvider = SingleActiveSimProvider(subId = 1),
        )

    private class BarrierAppMetadataDao(
        private val onRead: suspend () -> Unit,
    ) : AppMetadataDao {
        override suspend fun getByKey(key: String): AppMetadataEntity {
            onRead()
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

    private class CountingSmsTransportGateway : SmsTransportGateway {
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

    private class CountingMmsSmsManagerGateway : MmsSmsManagerGateway {
        val sentCalls = CopyOnWriteArrayList<Uri>()

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            sentCalls.add(contentUri)
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle = Bundle()
    }

    private class SingleActiveSimProvider(
        private val subId: Int,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(subId, 0, "SIM 1", "Carrier", isDefaultSms = true))

        override fun getDefaultSmsSubscriptionId(): Int = subId
    }

    private class HeldRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    private class CompletedOnboardingStore : OnboardingStateStore {
        override val completionState: StateFlow<OnboardingCompletionState> =
            MutableStateFlow(OnboardingCompletionState.Completed)

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class NoOpNotificationDispatcher : SmsNotificationDispatcher {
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

    private class NoOpPruneScheduler : MmsStagedFilePruneScheduler {
        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) = Unit
    }

    private class NoOpAppLogger : AppLogger {
        override fun info(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) = Unit

        override fun warn(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) = Unit

        override fun error(
            tag: String,
            event: LogEvent,
            throwable: Throwable?,
            attributes: Map<String, LogAttributeValue>,
        ) = Unit

        override fun info(
            tag: String,
            event: String,
        ) = Unit

        override fun warn(
            tag: String,
            event: String,
        ) = Unit

        override fun error(
            tag: String,
            event: String,
            throwableClass: String?,
        ) = Unit
    }

    class AtomicSelectionSmsProvider : ContentProvider() {
        private val lock = Any()
        private val nextId = AtomicLong(1L)
        private val rows = mutableMapOf<Long, ContentValues>()

        fun rowType(id: Long): Int? = synchronized(lock) { rows[id]?.getAsInteger(Telephony.Sms.TYPE) }

        fun setRowType(
            id: Long,
            type: Int,
        ) {
            synchronized(lock) {
                rows[id]?.put(Telephony.Sms.TYPE, type)
            }
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId.getAndIncrement()
            synchronized(lock) {
                rows[id] = ContentValues(values ?: ContentValues())
            }
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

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
            synchronized(lock) {
                val matched =
                    if (id != null && id > 0L) {
                        listOfNotNull(rows[id]?.let { id to it })
                    } else {
                        rows.entries.map { it.key to it.value }
                    }
                for ((rowId, cv) in matched) {
                    cursor.addRow(
                        Array<Any?>(cols.size) { index ->
                            when (val col = cols[index]) {
                                BaseColumns._ID -> rowId
                                else -> cv.get(col)
                            }
                        },
                    )
                }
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
            synchronized(lock) {
                val existing = rows[id] ?: return 0
                if (selection != null) {
                    val expectedType = selectionArgs?.firstOrNull()?.toIntOrNull()
                    val currentType = existing.getAsInteger(Telephony.Sms.TYPE)
                    if (selection.contains(Telephony.Sms.TYPE) && currentType != expectedType) {
                        return 0
                    }
                }
                if (values != null) {
                    existing.putAll(values)
                }
                return 1
            }
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String = "vnd.android-dir/mms-sms"
    }

    class AtomicSelectionMmsProvider : ContentProvider() {
        private val lock = Any()
        private val nextMmsId = AtomicLong(100L)
        private val nextPartId = AtomicLong(1000L)
        private val mmsRows = mutableMapOf<Long, ContentValues>()
        private val addrRows = mutableMapOf<Long, MutableList<ContentValues>>()
        private val partRows = mutableMapOf<Long, MutableList<ContentValues>>()
        private val partFiles = mutableMapOf<Long, File>()
        private lateinit var blobDir: File

        @Volatile
        var beforeUpdateHook: (() -> Unit)? = null

        fun reset(cacheDir: File) {
            synchronized(lock) {
                mmsRows.clear()
                addrRows.clear()
                partRows.clear()
                partFiles.clear()
                beforeUpdateHook = null
                blobDir =
                    File(cacheDir, "concurrent_mms_blobs").apply {
                        deleteRecursively()
                        mkdirs()
                    }
            }
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val copy = ContentValues(values ?: ContentValues())
            val segments = uri.pathSegments
            synchronized(lock) {
                return when {
                    segments.size == 2 && segments[1] == "addr" -> {
                        val mmsId = segments[0].toLong()
                        addrRows.getOrPut(mmsId) { mutableListOf() }.add(copy)
                        Uri.withAppendedPath(uri, addrRows.getValue(mmsId).size.toString())
                    }
                    segments.size == 2 && segments[1] == "part" -> {
                        val mmsId = segments[0].toLong()
                        val partId = nextPartId.getAndIncrement()
                        copy.put(BaseColumns._ID, partId)
                        copy.put(Telephony.Mms.Part.MSG_ID, mmsId)
                        partRows.getOrPut(mmsId) { mutableListOf() }.add(copy)
                        val file = File(blobDir, "part_$partId.bin")
                        partFiles[partId] = file
                        ContentUris.withAppendedId(Telephony.Mms.Part.CONTENT_URI, partId)
                    }
                    else -> {
                        val mmsId = nextMmsId.getAndIncrement()
                        copy.put(BaseColumns._ID, mmsId)
                        mmsRows[mmsId] = copy
                        ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
                    }
                }
            }
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            synchronized(lock) {
                val sourceRows =
                    when {
                        segments.size == 2 && segments[1] == "addr" ->
                            addrRows[segments[0].toLong()].orEmpty()
                        segments.size == 2 && segments[1] == "part" ->
                            partRows[segments[0].toLong()].orEmpty()
                        segments.size == 1 ->
                            listOfNotNull(mmsRows[segments[0].toLong()])
                        else -> mmsRows.values.toList()
                    }
                val cols = projection ?: sourceRows.firstOrNull()?.keySet()?.toTypedArray() ?: arrayOf(BaseColumns._ID)
                val cursor = MatrixCursor(cols)
                for (cv in sourceRows) {
                    cursor.addRow(Array<Any?>(cols.size) { index -> cv.get(cols[index]) })
                }
                return cursor
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            beforeUpdateHook?.invoke()
            val mmsId = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            synchronized(lock) {
                val existing = mmsRows[mmsId] ?: return 0
                if (selection != null) {
                    val expectedBox = selectionArgs?.firstOrNull()?.toIntOrNull()
                    val currentBox = existing.getAsInteger(Telephony.Mms.MESSAGE_BOX)
                    if (selection.contains(Telephony.Mms.MESSAGE_BOX) && currentBox != expectedBox) {
                        return 0
                    }
                }
                if (values != null) {
                    existing.putAll(values)
                }
                return 1
            }
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            val partId = ContentUris.parseId(uri)
            val file = synchronized(lock) { partFiles.getValue(partId) }
            if (!file.exists()) file.createNewFile()
            val pfdMode =
                if (mode.contains("w")) {
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY
                } else {
                    ParcelFileDescriptor.MODE_READ_ONLY
                }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String = "vnd.android-dir/mms"
    }
}
