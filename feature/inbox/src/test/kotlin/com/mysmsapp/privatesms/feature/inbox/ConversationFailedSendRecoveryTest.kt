package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationFailedSendRecoveryTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var scopedRepository: ScopedInboxRepository
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var smsProvider: RecoveryFakeSmsProvider
    private lateinit var transportGateway: RecordingSmsTransportGateway
    private lateinit var inboxSorter: RecordingBackgroundInboxSorter
    private lateinit var outboundHandler: OutboundSmsCustodyHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        scopedRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
        offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao())
        smsProvider = Robolectric.setupContentProvider(RecoveryFakeSmsProvider::class.java, "sms")
        transportGateway = RecordingSmsTransportGateway()
        inboxSorter = RecordingBackgroundInboxSorter()
        outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = transportGateway,
                notificationDispatcher = NoOpNotificationDispatcher,
                backgroundInboxSorter = inboxSorter,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `bindConversation populates thread-wide failedSendSummary even when failed messages sit beyond initial 50-message page`() =
        runBlocking {
            val threadId = 90L
            val records = mutableListOf<ThreadSmsRecord>()
            val baseMs = 1_766_000_000_000L
            // Two old failed messages above the 50-message window
            records += failedSmsRecord(id = 1L, threadId = threadId, timestampMs = baseMs + 1_000L)
            records += failedMmsRecord(id = 2L, threadId = threadId, timestampMs = baseMs + 2_000L)
            // 55 newer sent messages so initial page (50) contains zero failed messages
            for (i in 1..55) {
                records += sentSmsRecord(id = 100L + i, threadId = threadId, timestampMs = baseMs + 10_000L + i * 1_000L)
            }
            val repo = RecoveryFakeThreadRepo(records)
            val vm = createViewModel(repo = repo)

            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            val summary = vm.uiState.value.failedSendSummary
            assertEquals(2, summary.failedCount)
            assertTrue(summary.hasFailedMessages)
            assertFalse(summary.isRetrying)
            assertEquals(listOf("mms:2", "sms:1"), summary.failedMessages.map { it.messageId })
            assertEquals(50, vm.uiState.value.messages.size)
        }

    @Test
    fun `jumpToNextFailedMessage loads older pages across pagination boundary and cycles through failed messages`() =
        runBlocking {
            val threadId = 91L
            val records = mutableListOf<ThreadSmsRecord>()
            val baseMs = 1_766_000_000_000L
            // Older failed message beyond initial 50-message page
            records += failedSmsRecord(id = 10L, threadId = threadId, timestampMs = baseMs + 1_000L)
            for (i in 1..55) {
                records += sentSmsRecord(id = 100L + i, threadId = threadId, timestampMs = baseMs + 10_000L + i * 1_000L)
            }
            // Newer failed message inside initial page
            records += failedSmsRecord(id = 200L, threadId = threadId, timestampMs = baseMs + 100_000L)

            val repo = RecoveryFakeThreadRepo(records)
            val vm = createViewModel(repo = repo)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            // First tap jumps to newest failed message (already loaded)
            vm.jumpToNextFailedMessage()
            assertEquals("sms:200", vm.uiState.value.highlightedMessageId)

            // Second tap loads older page to reach sms:10 and highlights it
            vm.jumpToNextFailedMessage()
            assertEquals("sms:10", vm.uiState.value.highlightedMessageId)
            assertTrue(
                vm.uiState.value.messages
                    .any { it.sms.messageId == "sms:10" },
            )

            // Third tap cycles back to newest failed message
            vm.jumpToNextFailedMessage()
            assertEquals("sms:200", vm.uiState.value.highlightedMessageId)
        }

    @Test
    fun `jumpToNextFailedMessage surfaces capped banner and continues after loadOlderMessages`() =
        runBlocking {
            val threadId = 92L
            val records = mutableListOf<ThreadSmsRecord>()
            val baseMs = 1_766_000_000_000L
            // Very old failed message beyond MAX_IN_MEMORY_SEARCH_RECORDS (1500)
            records += failedSmsRecord(id = 1L, threadId = threadId, timestampMs = baseMs)
            for (i in 1..1_510) {
                records += sentSmsRecord(id = 10L + i, threadId = threadId, timestampMs = baseMs + i * 1_000L)
            }
            val repo = RecoveryFakeThreadRepo(records)
            val vm = createViewModel(repo = repo)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            vm.jumpToNextFailedMessage()

            assertTrue(vm.uiState.value.isDateJumpLoadCapped)
            assertNotNull(vm.uiState.value.dateJumpStatusMessage)
            assertTrue(vm.uiState.value.hasMoreOlderMessages)

            // Loading older messages resolves the pending failed-message jump target
            vm.loadOlderMessages()

            assertEquals("sms:1", vm.uiState.value.highlightedMessageId)
            assertFalse(vm.uiState.value.isDateJumpLoadCapped)
            assertNull(vm.uiState.value.dateJumpStatusMessage)
        }

    @Test
    fun `retryAllFailedMessages retries SMS and MMS sequentially, forwards selectedSubscriptionId, clears banner, and refreshes inbox`() =
        runBlocking {
            val threadId = 93L
            val baseMs = 1_766_000_000_000L
            val smsId = 301L
            val mmsId = 302L
            smsProvider.addFailedSms(id = smsId, threadId = threadId, address = "+919876543210", body = "Retry me SMS")
            val records =
                mutableListOf(
                    failedSmsRecord(id = smsId, threadId = threadId, timestampMs = baseMs + 1_000L),
                    failedMmsRecord(id = mmsId, threadId = threadId, timestampMs = baseMs + 2_000L),
                )
            val repo = RecoveryFakeThreadRepo(records)
            val dispatchOrder = mutableListOf<String>()
            transportGateway.onSend = { subId, _, _ ->
                dispatchOrder += "sms:$smsId:sub=$subId"
                records.replaceAll { rec ->
                    if (rec.stableMessageId == "sms:$smsId") {
                        rec.copy(smsType = Telephony.Sms.MESSAGE_TYPE_SENT)
                    } else {
                        rec
                    }
                }
            }
            val fakeMmsCoordinator =
                FakeMmsTransportCoordinator { id, subOverride ->
                    dispatchOrder += "mms:$id:sub=$subOverride"
                    records.replaceAll { rec ->
                        if (rec.stableMessageId == "mms:$id") {
                            rec.copy(smsType = Telephony.Sms.MESSAGE_TYPE_SENT)
                        } else {
                            rec
                        }
                    }
                    MmsSubmissionResult.InFlight(
                        transferId = "tx-retry-$id",
                        mmsId = id,
                        stagedContentUri = Uri.parse("content://mms/staged/$id"),
                        slotId = "slot-$id",
                    )
                }

            val vm =
                createViewModel(
                    repo = repo,
                    mmsCoordinator = fakeMmsCoordinator,
                    roleHeld = true,
                )
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)
            vm.onSelectSim(2)

            vm.retryAllFailedMessages()

            assertEquals(listOf("sms:301:sub=2", "mms:302:sub=2"), dispatchOrder)
            assertFalse(vm.uiState.value.failedSendSummary.hasFailedMessages)
            assertFalse(vm.uiState.value.failedSendSummary.isRetrying)
            assertNull(vm.uiState.value.mmsStatusMessage)
            assertTrue(inboxSorter.refreshCount >= 1)
        }

    @Test
    fun `retryAllFailedMessages keeps banner visible with updated remaining count and clear status on partial failure`() =
        runBlocking {
            val threadId = 94L
            val baseMs = 1_766_000_000_000L
            val smsId = 401L
            val mmsId = 402L
            smsProvider.addFailedSms(id = smsId, threadId = threadId, address = "+919876543210", body = "First SMS")
            val records =
                mutableListOf(
                    failedSmsRecord(id = smsId, threadId = threadId, timestampMs = baseMs + 1_000L),
                    failedMmsRecord(id = mmsId, threadId = threadId, timestampMs = baseMs + 2_000L),
                )
            val repo = RecoveryFakeThreadRepo(records)
            transportGateway.onSend = { _, _, _ ->
                records.replaceAll { rec ->
                    if (rec.stableMessageId == "sms:$smsId") {
                        rec.copy(smsType = Telephony.Sms.MESSAGE_TYPE_SENT)
                    } else {
                        rec
                    }
                }
            }
            val fakeMmsCoordinator =
                FakeMmsTransportCoordinator { _, _ ->
                    MmsSubmissionResult.Rejected(
                        MmsErrorMapper.mapSmsManagerError(android.telephony.SmsManager.MMS_ERROR_DATA_DISABLED),
                    )
                }
            val vm = createViewModel(repo = repo, mmsCoordinator = fakeMmsCoordinator, roleHeld = true)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            vm.retryAllFailedMessages()

            val summary = vm.uiState.value.failedSendSummary
            assertTrue(summary.hasFailedMessages)
            assertEquals(1, summary.failedCount)
            assertEquals(listOf("mms:402"), summary.failedMessages.map { it.messageId })
            assertFalse(summary.isRetrying)
            assertNotNull(vm.uiState.value.mmsStatusMessage)
            assertTrue(
                vm.uiState.value.mmsStatusMessage!!
                    .contains("1 of 2"),
            )
        }

    @Test
    fun `retryAllFailedMessages stops cleanly with user-facing feedback when default SMS role is missing`() =
        runBlocking {
            val threadId = 95L
            val smsId = 501L
            smsProvider.addFailedSms(id = smsId, threadId = threadId, address = "+919876543210", body = "Blocked SMS")
            val records = mutableListOf(failedSmsRecord(id = smsId, threadId = threadId, timestampMs = 1_766_000_001_000L))
            val repo = RecoveryFakeThreadRepo(records)
            var smsDispatched = false
            transportGateway.onSend = { _, _, _ -> smsDispatched = true }
            val vm = createViewModel(repo = repo, roleHeld = false)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)

            vm.retryAllFailedMessages()

            assertFalse(smsDispatched)
            assertFalse(vm.uiState.value.isSmsRoleHeld)
            assertFalse(vm.uiState.value.failedSendSummary.isRetrying)
            assertEquals(1, vm.uiState.value.failedSendSummary.failedCount)
            assertNotNull(vm.uiState.value.mmsStatusMessage)
            assertTrue(
                vm.uiState.value.mmsStatusMessage!!
                    .contains("default SMS", ignoreCase = true),
            )
        }

    @Test
    fun `refreshThreadAfterMutation updates failedSendSummary and refreshes inbox badge after bubble deletion`() =
        runBlocking {
            val threadId = 96L
            val records =
                mutableListOf(
                    failedSmsRecord(id = 601L, threadId = threadId, timestampMs = 1_766_000_001_000L),
                    sentSmsRecord(id = 602L, threadId = threadId, timestampMs = 1_766_000_002_000L),
                )
            val repo = RecoveryFakeThreadRepo(records)
            val vm = createViewModel(repo = repo)
            vm.bindConversation(senderAddress = "+919876543210", threadId = threadId)
            assertEquals(1, vm.uiState.value.failedSendSummary.failedCount)

            val refreshesBefore = inboxSorter.refreshCount
            records.removeAll { it.stableMessageId == "sms:601" }
            vm.refreshThreadAfterMutation()

            assertFalse(vm.uiState.value.failedSendSummary.hasFailedMessages)
            assertEquals(0, vm.uiState.value.failedSendSummary.failedCount)
            assertTrue(inboxSorter.refreshCount > refreshesBefore)
        }

    private fun createViewModel(
        repo: TelephonyThreadRepository,
        mmsCoordinator: MmsTransportCoordinator? = null,
        roleHeld: Boolean = true,
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = scopedRepository,
            telephonyThreadRepository = repo,
            outboundSmsCustodyHandler = outboundHandler,
            offlinePassbookRepository = offlinePassbookRepository,
            ioDispatcher = Dispatchers.Unconfined,
            backgroundInboxSorter = inboxSorter,
            mmsTransportCoordinator = mmsCoordinator,
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = roleHeld

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
            appContext = context,
        )

    private fun failedSmsRecord(
        id: Long,
        threadId: Long,
        timestampMs: Long,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = threadId,
            address = "+919876543210",
            body = "Failed SMS #$id",
            timestampEpochMs = timestampMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
            subId = 1,
            isRead = true,
            isMms = false,
        )

    private fun failedMmsRecord(
        id: Long,
        threadId: Long,
        timestampMs: Long,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = threadId,
            address = "+919876543210",
            body = "Failed MMS #$id",
            timestampEpochMs = timestampMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_FAILED,
            subId = 1,
            isRead = true,
            isMms = true,
        )

    private fun sentSmsRecord(
        id: Long,
        threadId: Long,
        timestampMs: Long,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = id,
            threadId = threadId,
            address = "+919876543210",
            body = "Sent SMS #$id",
            timestampEpochMs = timestampMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_SENT,
            subId = 1,
            isRead = true,
            isMms = false,
        )

    private class RecoveryFakeThreadRepo(
        private val records: MutableList<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        override suspend fun resolveThreadId(address: String): Long = records.firstOrNull()?.threadId ?: 1L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = records.toList()

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage {
            val eligible =
                if (beforeCursor != null) {
                    records.filter { beforeCursor.isStrictlyAfter(it) }
                } else {
                    records
                }
            val page = eligible.takeLast(pageSize)
            return ThreadMessagePage(records = page, hasMoreOlder = eligible.size > page.size)
        }

        override suspend fun loadMessagesRangeForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeCursor: ThreadMessageCursor?,
            minTimestampEpochMs: Long,
            maxRecords: Int,
        ): ThreadMessagePage {
            val eligible =
                if (beforeCursor != null) {
                    records.filter { beforeCursor.isStrictlyAfter(it) }
                } else {
                    records
                }
            val floored = if (minTimestampEpochMs <= 0L) minTimestampEpochMs else (minTimestampEpochMs / 1_000L) * 1_000L
            val inRange = eligible.filter { it.timestampEpochMs >= floored }
            val reachedCap = inRange.size > maxRecords
            val selected = if (reachedCap) inRange.takeLast(maxRecords) else inRange
            val hasMoreOlder = reachedCap || eligible.size > selected.size
            return ThreadMessagePage(
                records = selected,
                hasMoreOlder = hasMoreOlder,
                reachedRangeCap = reachedCap,
            )
        }

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    private class RecordingSmsTransportGateway : SmsTransportGateway {
        var onSend: ((subId: Int, destinationAddress: String, body: String) -> Unit)? = null

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            onSend?.invoke(subId, destinationAddress, body)
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class RecordingBackgroundInboxSorter : BackgroundInboxSorter {
        var refreshCount: Int = 0
            private set

        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() {
            refreshCount += 1
        }
    }

    private class FakeMmsTransportCoordinator(
        private val onRetry: (Long, Int?) -> MmsSubmissionResult,
    ) : MmsTransportCoordinator {
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult = error("Not used")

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
        ): MmsSubmissionResult = onRetry(mmsId, subscriptionIdOverride)

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }

    private object NoOpNotificationDispatcher : SmsNotificationDispatcher {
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
}

internal class RecoveryFakeSmsProvider : ContentProvider() {
    data class SmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        var type: Int,
        var subId: Int = -1,
    )

    private val rows = LinkedHashMap<Long, SmsRow>()

    fun addFailedSms(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
    ) {
        rows[id] = SmsRow(id = id, threadId = threadId, address = address, body = body, type = Telephony.Sms.MESSAGE_TYPE_FAILED)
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
            projection ?: arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = MatrixCursor(cols)
        val singleId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
        val targetRows = if (singleId != null) listOfNotNull(rows[singleId]) else rows.values.toList()
        for (row in targetRows) {
            cursor.addRow(
                cols
                    .map<String, Any?> { col ->
                        when (col) {
                            Telephony.Sms._ID -> row.id
                            Telephony.Sms.THREAD_ID -> row.threadId
                            Telephony.Sms.ADDRESS -> row.address
                            Telephony.Sms.BODY -> row.body
                            Telephony.Sms.TYPE -> row.type
                            Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                            else -> null
                        }
                    }.toTypedArray(),
            )
        }
        return cursor
    }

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
    ): Int {
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
        val row = rows[id] ?: return 0
        values?.getAsInteger(Telephony.Sms.TYPE)?.let { row.type = it }
        values?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID)?.let { row.subId = it }
        return 1
    }
}
