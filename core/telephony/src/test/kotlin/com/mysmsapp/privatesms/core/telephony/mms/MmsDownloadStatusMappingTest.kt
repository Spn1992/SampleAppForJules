package com.mysmsapp.privatesms.core.telephony.mms

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsDownloadStateResolver
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsDownloadStatusMappingTest {
    private lateinit var context: Context
    private lateinit var mmsProvider: StatusTrackingMmsProvider
    private lateinit var smsProvider: EmptySmsProvider
    private lateinit var roleController: MutableRoleController
    private lateinit var accessGuard: TelephonyAccessGuard
    private lateinit var persistenceAdapter: AndroidMmsProviderPersistenceAdapter
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var smsGateway: StatusObservingMmsGateway
    private lateinit var coordinator: DefaultMmsTransportCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(EmptySmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(StatusTrackingMmsProvider::class.java, "mms")
        mmsProvider.reset()

        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        roleController = MutableRoleController(context.packageName, holdsRole = true)
        accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
        persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = { 1_796_800_123_000L },
            )
        stagingStore.clearAllStagedAndExportedFiles()
        smsGateway = StatusObservingMmsGateway { mmsProvider.snapshotStatuses() }
        coordinator =
            DefaultMmsTransportCoordinator(
                context = context,
                accessGuard = accessGuard,
                carrierConfigResolver = AndroidMmsCarrierConfigResolver(smsGateway),
                attachmentPreparer = MmsAttachmentPreparer(),
                stagingStore = stagingStore,
                pruneScheduler =
                    object : MmsStagedFilePruneScheduler {
                        override fun scheduleOrphanPrune(
                            initialDelayMinutes: Long,
                            maxAgeMillis: Long,
                        ) = Unit
                    },
                persistenceAdapter = persistenceAdapter,
                smsManagerGateway = smsGateway,
                logger = NoOpAppLogger,
                clockEpochMs = { 1_796_800_123_000L },
            )
    }

    @Test
    fun `persistNotificationInd writes MMS_STATUS_UNSTARTED and markInboundDownloading writes MMS_STATUS_DOWNLOADING`() {
        val mmsId =
            persistenceAdapter.persistNotificationInd(
                pdu = buildNotificationInd("tx-persist-1", "http://mms.carrier.local/dl/1"),
                subscriptionId = 1,
                receivedAt = EpochMillis(1_796_800_123_000L),
            )

        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
            persistenceAdapter.readPersistedMessage(mmsId)!!.deliveryStatus,
        )

        assertTrue(persistenceAdapter.markInboundDownloading(mmsId))
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
            persistenceAdapter.readPersistedMessage(mmsId)!!.deliveryStatus,
        )

        assertFalse(persistenceAdapter.markInboundDownloading(0L))
        assertFalse(persistenceAdapter.markInboundDownloading(-5L))
        assertFalse(persistenceAdapter.markInboundDownloading(999_999L))

        roleController.holdsRole = false
        val thrown = runCatching { persistenceAdapter.markInboundDownloading(mmsId) }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
    }

    @Test
    fun `handleInboundWapPush leaves deferred notifications in MMS_STATUS_UNSTARTED`() {
        val rawBytes = MmsPduCodec.encode(buildNotificationInd("tx-deferred", "http://mms.carrier.local/dl/deferred"))

        val outcome = coordinator.handleInboundWapPush(rawBytes, subscriptionId = 1, autoDownload = false)

        assertTrue(outcome is InboundWapPushOutcome.DownloadStarted)
        val started = outcome as InboundWapPushOutcome.DownloadStarted
        assertEquals("", started.transferId)
        assertTrue(smsGateway.downloadCalls.isEmpty())
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
            persistenceAdapter.readPersistedMessage(started.notificationMmsId)!!.deliveryStatus,
        )
    }

    @Test
    fun `handleInboundWapPush autoDownload persists MMS_STATUS_DOWNLOADING before calling gateway`() {
        val rawBytes = MmsPduCodec.encode(buildNotificationInd("tx-auto", "http://mms.carrier.local/dl/auto"))

        val outcome = coordinator.handleInboundWapPush(rawBytes, subscriptionId = 1, autoDownload = true)

        assertTrue(outcome is InboundWapPushOutcome.DownloadStarted)
        val started = outcome as InboundWapPushOutcome.DownloadStarted
        assertEquals(1, smsGateway.downloadCalls.size)
        val call = smsGateway.downloadCalls.single()
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
            call.statusesAtDispatch[started.notificationMmsId],
        )
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
            persistenceAdapter.readPersistedMessage(started.notificationMmsId)!!.deliveryStatus,
        )
    }

    @Test
    fun `retryDownloadNotification persists MMS_STATUS_DOWNLOADING before calling gateway from unstarted and failed rows`() {
        val unstartedId =
            persistenceAdapter.persistNotificationInd(
                pdu = buildNotificationInd("tx-retry-unstarted", "http://mms.carrier.local/dl/retry-1"),
                subscriptionId = 1,
                receivedAt = EpochMillis(1_796_800_123_000L),
            )
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
            persistenceAdapter.readPersistedMessage(unstartedId)!!.deliveryStatus,
        )

        val retry1 =
            coordinator.retryDownloadNotification(
                notificationMmsId = unstartedId,
                contentLocation = "http://mms.carrier.local/dl/retry-1",
                transactionId = "tx-retry-unstarted",
                subscriptionId = 1,
            )
        assertTrue(retry1 is MmsSubmissionResult.InFlight)
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
            smsGateway.downloadCalls[0].statusesAtDispatch[unstartedId],
        )

        assertTrue(persistenceAdapter.markInboundDownloadFailed(unstartedId, retryable = true))
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
            persistenceAdapter.readPersistedMessage(unstartedId)!!.deliveryStatus,
        )

        val retry2 =
            coordinator.retryDownloadNotification(
                notificationMmsId = unstartedId,
                contentLocation = "http://mms.carrier.local/dl/retry-1",
                transactionId = "tx-retry-unstarted",
                subscriptionId = 1,
            )
        assertTrue(retry2 is MmsSubmissionResult.InFlight)
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
            smsGateway.downloadCalls[1].statusesAtDispatch[unstartedId],
        )
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
            persistenceAdapter.readPersistedMessage(unstartedId)!!.deliveryStatus,
        )
    }

    @Test
    fun `MmsDownloadStateResolver maps all status codes consistently`() {
        val notif = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND
        val retrieve = TelephonyCustodyContract.MMS_MESSAGE_TYPE_RETRIEVE_CONF

        assertEquals(
            MmsDownloadState.DOWNLOADING,
            MmsDownloadStateResolver.resolve(notif, TelephonyCustodyContract.MMS_STATUS_DOWNLOADING),
        )
        assertEquals(
            MmsDownloadState.RETRYABLE_FAILURE,
            MmsDownloadStateResolver.resolve(notif, TelephonyCustodyContract.MMS_STATUS_UNSTARTED),
        )
        assertEquals(
            MmsDownloadState.RETRYABLE_FAILURE,
            MmsDownloadStateResolver.resolve(notif, 0),
        )
        assertEquals(
            MmsDownloadState.RETRYABLE_FAILURE,
            MmsDownloadStateResolver.resolve(notif, TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE),
        )
        assertEquals(
            MmsDownloadState.RETRYABLE_FAILURE,
            MmsDownloadStateResolver.resolve(notif, TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE),
        )
        assertEquals(
            MmsDownloadState.DOWNLOADED,
            MmsDownloadStateResolver.resolve(retrieve, 0),
        )
        assertEquals(
            MmsDownloadState.RETRYABLE_FAILURE,
            MmsDownloadStateResolver.resolve(retrieve, TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE),
        )
        assertEquals(
            MmsDownloadState.RETRYABLE_FAILURE,
            MmsDownloadStateResolver.resolve(retrieve, TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE),
        )
    }

    private data class ParityStatusCase(
        val threadId: Long,
        val sender: String,
        val messageType: Int,
        val status: Int,
        val expectedState: MmsDownloadState,
    )

    private fun buildParityCases(): List<ParityStatusCase> =
        listOf(
            ParityStatusCase(
                threadId = 101L,
                sender = "+919800000101",
                messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = 0,
                expectedState = MmsDownloadState.RETRYABLE_FAILURE,
            ),
            ParityStatusCase(
                threadId = 102L,
                sender = "+919800000102",
                messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = TelephonyCustodyContract.MMS_STATUS_UNSTARTED,
                expectedState = MmsDownloadState.RETRYABLE_FAILURE,
            ),
            ParityStatusCase(
                threadId = 103L,
                sender = "+919800000103",
                messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = TelephonyCustodyContract.MMS_STATUS_DOWNLOADING,
                expectedState = MmsDownloadState.DOWNLOADING,
            ),
            ParityStatusCase(
                threadId = 104L,
                sender = "+919800000104",
                messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                expectedState = MmsDownloadState.RETRYABLE_FAILURE,
            ),
            ParityStatusCase(
                threadId = 105L,
                sender = "+919800000105",
                messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                status = TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE,
                expectedState = MmsDownloadState.RETRYABLE_FAILURE,
            ),
            ParityStatusCase(
                threadId = 106L,
                sender = "+919800000106",
                messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_RETRIEVE_CONF,
                status = 0,
                expectedState = MmsDownloadState.DOWNLOADED,
            ),
        )

    @Test
    fun `inbox loader and conversation repository resolve identical MmsDownloadState for all status codes`() =
        runBlocking {
            val cases = buildParityCases()
            cases.forEachIndexed { idx, case ->
                mmsProvider.seedRow(
                    threadId = case.threadId,
                    sender = case.sender,
                    messageType = case.messageType,
                    status = case.status,
                    dateSeconds = 1_796_800_000L + idx,
                )
            }

            val inboxLoader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = accessGuard,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val inboxThreadsByThreadId = inboxLoader.loadThreadsReadOnly().associateBy { it.threadId }

            val threadRepository =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = accessGuard,
                    backgroundInboxSorter = NoOpBackgroundInboxSorter,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            for (case in cases) {
                val inboxState = inboxThreadsByThreadId.getValue(case.threadId).mmsDownloadState
                val conversationState =
                    threadRepository
                        .loadMessagesForThread(threadId = case.threadId, fallbackAddress = case.sender)
                        .single()
                        .mmsDownloadState

                assertEquals(
                    "Inbox state mismatch for msgType=${case.messageType}, status=${case.status}",
                    case.expectedState,
                    inboxState,
                )
                assertEquals(
                    "Conversation state mismatch for msgType=${case.messageType}, status=${case.status}",
                    case.expectedState,
                    conversationState,
                )
                assertEquals(
                    "Inbox and conversation states diverged for msgType=${case.messageType}, status=${case.status}",
                    inboxState,
                    conversationState,
                )
            }
        }

    private fun buildNotificationInd(
        txId: String,
        contentLocation: String,
    ): NotificationIndPdu =
        NotificationIndPdu(
            transactionId = txId,
            from = MmsAddress("+919820144120"),
            subject = MmsEncodedText("Photo"),
            messageSizeBytes = 2048L,
            expirySeconds = 3600L,
            contentLocation = contentLocation,
        )

    private class MutableRoleController(
        override val packageName: String,
        var holdsRole: Boolean,
    ) : SmsRoleController {
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = holdsRole

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class StatusObservingMmsGateway(
        private val statusSnapshot: () -> Map<Long, Int?>,
    ) : MmsSmsManagerGateway {
        data class DownloadCall(
            val subscriptionId: Int,
            val locationUrl: String,
            val statusesAtDispatch: Map<Long, Int?>,
        )

        val downloadCalls = mutableListOf<DownloadCall>()

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) {
            downloadCalls +=
                DownloadCall(
                    subscriptionId = subscriptionId,
                    locationUrl = locationUrl,
                    statusesAtDispatch = statusSnapshot(),
                )
        }
    }

    class EmptySmsProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(BaseColumns._ID))

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    class StatusTrackingMmsProvider : ContentProvider() {
        private var nextMmsId = 100L
        private val mmsRows = LinkedHashMap<Long, ContentValues>()
        private val addrRows = LinkedHashMap<Long, MutableList<ContentValues>>()

        fun reset() {
            nextMmsId = 100L
            mmsRows.clear()
            addrRows.clear()
        }

        fun snapshotStatuses(): Map<Long, Int?> = mmsRows.mapValues { (_, cv) -> cv.getAsInteger(Telephony.Mms.STATUS) }

        fun seedRow(
            threadId: Long,
            sender: String,
            messageType: Int,
            status: Int,
            dateSeconds: Long,
        ): Long {
            val id = nextMmsId++
            mmsRows[id] =
                ContentValues().apply {
                    put(BaseColumns._ID, id)
                    put(Telephony.Mms.THREAD_ID, threadId)
                    put(Telephony.Mms.DATE, dateSeconds)
                    put(Telephony.Mms.DATE_SENT, 0L)
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                    put(Telephony.Mms.MESSAGE_TYPE, messageType)
                    put(Telephony.Mms.STATUS, status)
                    put(Telephony.Mms.SUBSCRIPTION_ID, 1)
                    put(Telephony.Mms.READ, 0)
                    put(Telephony.Mms.SEEN, 0)
                    put(Telephony.Mms.SUBJECT, "Photo")
                    put(Telephony.Mms.MESSAGE_SIZE, 2048L)
                    put(Telephony.Mms.CONTENT_LOCATION, "http://mms.carrier.local/dl/$threadId")
                    put(Telephony.Mms.TRANSACTION_ID, "tx-$threadId")
                }
            addrRows[id] =
                mutableListOf(
                    ContentValues().apply {
                        put(Telephony.Mms.Addr.MSG_ID, id)
                        put(Telephony.Mms.Addr.ADDRESS, sender)
                        put(Telephony.Mms.Addr.TYPE, Wap209Headers.FROM)
                        put(Telephony.Mms.Addr.CHARSET, 106)
                    },
                )
            return id
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val segments = uri.pathSegments
            return when {
                segments.isEmpty() -> {
                    val id = nextMmsId++
                    mmsRows[id] =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, id)
                        }
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, id)
                }
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    val row =
                        ContentValues(values ?: ContentValues()).apply {
                            put(Telephony.Mms.Addr.MSG_ID, mmsId)
                        }
                    addrRows.getOrPut(mmsId) { mutableListOf() } += row
                    uri
                }
                else -> uri
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
            val existing = mmsRows[id] ?: return 0
            if (values != null) {
                existing.putAll(values)
            }
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: arrayOf(BaseColumns._ID)
            val cursor = MatrixCursor(cols)
            val rows = selectRowsForQuery(uri.pathSegments, selection, selectionArgs)
            rows.forEach { row -> cursor.addRow(extractColumns(row, cols)) }
            return cursor
        }

        private fun selectRowsForQuery(
            segments: List<String>,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<ContentValues> =
            when (segments.size) {
                0 -> mmsRows.values.filter { matchesThreadFilter(it, selection, selectionArgs) }
                1 -> selectSingleSegmentRows(segments[0])
                2 -> selectTwoSegmentRows(segments[0], segments[1])
                else -> emptyList()
            }

        private fun selectSingleSegmentRows(segment: String): List<ContentValues> =
            when (segment) {
                "part" -> emptyList()
                "addr" -> addrRows.values.flatten()
                else ->
                    segment
                        .toLongOrNull()
                        ?.let { mmsRows[it] }
                        ?.let(::listOf)
                        .orEmpty()
            }

        private fun selectTwoSegmentRows(
            first: String,
            second: String,
        ): List<ContentValues> {
            if (second != "addr") return emptyList()
            return first.toLongOrNull()?.let { addrRows[it] }.orEmpty()
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
            return if (mmsRows.remove(id) != null) 1 else 0
        }

        override fun getType(uri: Uri): String? = null

        private fun matchesThreadFilter(
            row: ContentValues,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Boolean {
            if (selection.isNullOrBlank() || selectionArgs.isNullOrEmpty()) return true
            if (selection.contains("${Telephony.Mms.THREAD_ID} = ?")) {
                val expectedThreadId = selectionArgs.firstOrNull()?.toLongOrNull() ?: return true
                return row.getAsLong(Telephony.Mms.THREAD_ID) == expectedThreadId
            }
            return true
        }

        private fun extractColumns(
            row: ContentValues,
            cols: Array<out String>,
        ): Array<Any?> = Array(cols.size) { idx -> row.get(cols[idx]) }
    }

    private object NoOpAppLogger : AppLogger {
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

    private object NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }
}
