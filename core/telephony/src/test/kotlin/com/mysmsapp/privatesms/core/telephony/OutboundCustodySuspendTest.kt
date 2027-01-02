package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsCompletedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDeferredEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferHookDispatcher
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsCompletedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class OutboundCustodySuspendTest {
    private lateinit var context: Context
    private lateinit var smsProvider: FakeSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(FakeSmsProvider::class.java, "sms")
    }

    @Test
    fun `sendAndPersistSmsSuspend reads preferences without runBlocking and applies delivery report and transliteration`() =
        runTest {
            val dao =
                SuspendingAppMetadataDao(
                    values =
                        mapOf(
                            TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED to "true",
                            TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED to "true",
                        ),
                )
            val gateway = CapturingSmsTransportGateway()
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val dispatcher = TrackingFailedNotificationDispatcher()
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = gateway,
                    notificationDispatcher = dispatcher,
                    providerStore = store,
                    preferenceReader = TelephonyMetadataPreferenceReader(context, dao),
                )

            val originalBody = "“Hello” — naïve"
            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15551234567"),
                    body = originalBody,
                    subId = 1,
                )

            assertTrue("Expected Sent result, got $result", result is OutboundSmsResult.Sent)
            assertEquals(SmsSimpleCharacterTransliterator.transliterate(originalBody), gateway.lastText)
            assertTrue("Expected transliterated text to differ from smart-quote input", gateway.lastText != originalBody)
            assertNotNull("Delivery report PendingIntent must be attached", gateway.lastDeliveryIntent)
            assertTrue("Suspending AppMetadataDao must have been queried", dao.getByKeyCalls >= 2)
        }

    @Test
    fun `onSendStatusResultSuspend and retryFailedSmsSuspend notify via notifyFailedMessageSuspend`() =
        runTest {
            val dao = SuspendingAppMetadataDao(emptyMap())
            val gateway = CapturingSmsTransportGateway(throwOnSend = true)
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val dispatcher = TrackingFailedNotificationDispatcher()
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = gateway,
                    notificationDispatcher = dispatcher,
                    providerStore = store,
                    preferenceReader = TelephonyMetadataPreferenceReader(context, dao),
                )

            val uri =
                store.insertOutboxRow(
                    recipient = "+15550001234",
                    body = "Hello",
                    subId = 1,
                    timestampEpochMs = 1_750_000_000_000L,
                )!!
            handler.onSendStatusResultSuspend(
                smsUri = uri,
                recipient = "+15550001234",
                partIndex = 0,
                totalParts = 1,
                resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
            )
            assertEquals(1, dispatcher.suspendFailedCalls)
            assertEquals(0, dispatcher.syncFailedCalls)

            val retryResult = handler.retryFailedSmsSuspend(uri)
            assertTrue(retryResult is OutboundSmsResult.Failed)
            assertEquals(2, dispatcher.suspendFailedCalls)
            assertEquals(0, dispatcher.syncFailedCalls)
        }

    @Test
    fun `sendAndPersistSmsSuspend propagates CancellationException from AppMetadataDao`() =
        runTest {
            val cancellingDao = SuspendingAppMetadataDao(emptyMap(), throwCancellation = true)
            val handler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = CapturingSmsTransportGateway(),
                    notificationDispatcher = TrackingFailedNotificationDispatcher(),
                    providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter()),
                    preferenceReader = TelephonyMetadataPreferenceReader(context, cancellingDao),
                )

            try {
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+15550009999"),
                    body = "Hello",
                    subId = 1,
                )
                fail("Expected CancellationException to propagate")
            } catch (expected: CancellationException) {
                assertEquals("cancelled dao read", expected.message)
            }
        }

    @Test
    fun `retryFailedSmsSuspend and onSendStatusResultSuspend propagate CancellationException`() =
        runTest {
            val store = TelephonySmsProviderStore(context, NoOpInboxSorter())
            val uri =
                store.insertFailedRow(
                    recipient = "+15550008888",
                    body = "Retry body",
                    subId = 1,
                    timestampEpochMs = 1_750_000_000_000L,
                )!!

            val cancellingDaoHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = CapturingSmsTransportGateway(),
                    notificationDispatcher = TrackingFailedNotificationDispatcher(),
                    providerStore = store,
                    preferenceReader =
                        TelephonyMetadataPreferenceReader(
                            context,
                            SuspendingAppMetadataDao(emptyMap(), throwCancellation = true),
                        ),
                )
            try {
                cancellingDaoHandler.retryFailedSmsSuspend(uri)
                fail("Expected CancellationException from AppMetadataDao to propagate")
            } catch (expected: CancellationException) {
                assertEquals("cancelled dao read", expected.message)
            }

            val cancellingNotifyHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = CapturingSmsTransportGateway(throwOnSend = true),
                    notificationDispatcher = TrackingFailedNotificationDispatcher(throwCancellationOnNotify = true),
                    providerStore = store,
                    preferenceReader = TelephonyMetadataPreferenceReader(context, SuspendingAppMetadataDao(emptyMap())),
                )
            try {
                cancellingNotifyHandler.onSendStatusResultSuspend(
                    smsUri = uri,
                    recipient = "+15550008888",
                    partIndex = 0,
                    totalParts = 1,
                    resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                )
                fail("Expected CancellationException from notifyFailedMessageSuspend to propagate")
            } catch (expected: CancellationException) {
                assertEquals("cancelled failed notification", expected.message)
            }
        }

    @Test
    fun `DefaultMmsTransferLifecycleHooks and dispatcher route outbound MMS failures via notifyFailedMessageSuspend`() =
        runTest {
            val dispatcher = TrackingFailedNotificationDispatcher()
            val sorter = NoOpInboxSorter()
            val hooks =
                DefaultMmsTransferLifecycleHooks(
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    postPersistenceCoordinator = InboundMessagePostPersistenceCoordinator(context, dispatcher, sorter),
                )
            val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
            val persistence = StubMmsPersistenceAdapter()

            MmsTransferHookDispatcher.dispatchOutboundFailedSuspend(
                persistenceAdapter = persistence,
                lifecycleHooks = hooks,
                mmsId = 99L,
                subscriptionId = 1,
                error = error,
            )
            assertEquals(1, dispatcher.suspendFailedCalls)
            assertEquals(0, dispatcher.syncFailedCalls)

            val cancellingHooks =
                object : MmsTransferLifecycleHooks {
                    override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
                        yield()
                        throw CancellationException("mms hook cancelled")
                    }
                }
            try {
                MmsTransferHookDispatcher.dispatchOutboundFailedSuspend(
                    persistenceAdapter = persistence,
                    lifecycleHooks = cancellingHooks,
                    mmsId = 99L,
                    subscriptionId = 1,
                    error = error,
                )
                fail("Expected CancellationException to propagate out of dispatchOutboundFailedSuspend")
            } catch (expected: CancellationException) {
                assertEquals("mms hook cancelled", expected.message)
            }
        }

    @Test
    fun `MmsTransferHookDispatcher propagates CancellationException across all five suspend wrappers`() =
        runTest {
            val persistence = StubMmsPersistenceAdapter()
            val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
            val hooks = cancellingMmsHooks()
            val cases: List<Pair<String, suspend () -> Unit>> =
                listOf(
                    "inbound completed" to {
                        MmsTransferHookDispatcher.dispatchInboundCompletedSuspend(persistence, hooks, 11L, sampleRetrieveConf(), 1, 100L)
                    },
                    "inbound deferred" to {
                        MmsTransferHookDispatcher.dispatchInboundDeferredSuspend(persistence, hooks, 12L, sampleNotificationInd(), 1, 200L)
                    },
                    "inbound download failed" to {
                        MmsTransferHookDispatcher.dispatchInboundDownloadFailedSuspend(persistence, hooks, 300L, 13L, 1, error, null)
                    },
                    "outbound completed" to {
                        MmsTransferHookDispatcher.dispatchOutboundCompletedSuspend(hooks, 14L, 1, 400L)
                    },
                    "outbound failed" to {
                        MmsTransferHookDispatcher.dispatchOutboundFailedSuspend(persistence, hooks, 15L, 1, error)
                    },
                )
            for ((expectedMessage, dispatch) in cases) {
                try {
                    dispatch()
                    fail("Expected CancellationException for $expectedMessage")
                } catch (expected: CancellationException) {
                    assertEquals(expectedMessage, expected.message)
                }
            }
        }

    @Test
    fun `MmsTransferHookDispatcher swallows non-cancellation exceptions across sync and suspend wrappers`() =
        runTest {
            val persistence = StubMmsPersistenceAdapter()
            val error = MmsErrorMapper.mapSmsManagerError(SmsManager.MMS_ERROR_UNSPECIFIED)
            val retrieveConf = sampleRetrieveConf()
            val notificationInd = sampleNotificationInd()
            var invocations = 0
            val failingHooks = failingMmsHooks { invocations += 1 }

            MmsTransferHookDispatcher.dispatchInboundCompleted(persistence, failingHooks, 21L, retrieveConf, 1, 100L)
            MmsTransferHookDispatcher.dispatchInboundCompletedSuspend(persistence, failingHooks, 21L, retrieveConf, 1, 100L)
            MmsTransferHookDispatcher.dispatchInboundDeferred(persistence, failingHooks, 22L, notificationInd, 1, 200L)
            MmsTransferHookDispatcher.dispatchInboundDeferredSuspend(persistence, failingHooks, 22L, notificationInd, 1, 200L)
            MmsTransferHookDispatcher.dispatchInboundDownloadFailed(persistence, failingHooks, 300L, 23L, 1, error, null)
            MmsTransferHookDispatcher.dispatchInboundDownloadFailedSuspend(persistence, failingHooks, 300L, 23L, 1, error, null)
            MmsTransferHookDispatcher.dispatchOutboundCompleted(failingHooks, 24L, 1, 400L)
            MmsTransferHookDispatcher.dispatchOutboundCompletedSuspend(failingHooks, 24L, 1, 400L)
            MmsTransferHookDispatcher.dispatchOutboundFailed(persistence, failingHooks, 25L, 1, error)
            MmsTransferHookDispatcher.dispatchOutboundFailedSuspend(persistence, failingHooks, 25L, 1, error)

            assertEquals(10, invocations)
        }

    @Test
    fun `MmsTransferHookDispatcher coerces non-positive mmsId when building OutboundMmsCompletedEvent`() =
        runTest {
            val captured = mutableListOf<OutboundMmsCompletedEvent>()
            val capturingHooks =
                object : MmsTransferLifecycleHooks {
                    override fun onOutboundMmsCompleted(event: OutboundMmsCompletedEvent) {
                        captured += event
                    }

                    override suspend fun onOutboundMmsCompletedSuspend(event: OutboundMmsCompletedEvent) {
                        captured += event
                    }
                }

            MmsTransferHookDispatcher.dispatchOutboundCompleted(
                capturingHooks,
                mmsId = -5L,
                subscriptionId = 2,
                completedAtEpochMs = 1_000L,
            )
            MmsTransferHookDispatcher.dispatchOutboundCompletedSuspend(
                capturingHooks,
                mmsId = 0L,
                subscriptionId = 3,
                completedAtEpochMs = 2_000L,
            )
            MmsTransferHookDispatcher.dispatchOutboundCompletedSuspend(
                capturingHooks,
                mmsId = 42L,
                subscriptionId = 4,
                completedAtEpochMs = 3_000L,
            )

            assertEquals(3, captured.size)
            assertEquals(-5L, captured[0].mmsId)
            assertEquals(ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 0L), captured[0].mmsUri)
            assertEquals(2, captured[0].subscriptionId)
            assertEquals(1_000L, captured[0].completedAtEpochMs)
            assertEquals(0L, captured[1].mmsId)
            assertEquals(ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 0L), captured[1].mmsUri)
            assertEquals(42L, captured[2].mmsId)
            assertEquals(ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 42L), captured[2].mmsUri)
        }

    private class StubMmsPersistenceAdapter : MmsProviderPersistenceAdapter {
        override fun persistOutboundSendReq(
            pdu: SendReqPdu,
            encodedSizeBytes: Int,
            subscriptionId: Int,
            now: EpochMillis,
        ): Long = 1L

        override fun markOutboundSent(
            mmsId: Long,
            serverMessageId: String?,
            responseStatus: MmsResponseStatus,
            sentAt: EpochMillis,
        ): Boolean = true

        override fun markOutboundFailed(
            mmsId: Long,
            responseStatus: MmsResponseStatus?,
        ): Boolean = true

        override fun resetOutboundToOutbox(
            mmsId: Long,
            subscriptionId: Int,
            transactionId: String,
            encodedSizeBytes: Int,
            now: EpochMillis,
        ): Boolean = true

        override fun persistNotificationInd(
            pdu: NotificationIndPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
        ): Long = 1L

        override fun persistRetrievedMms(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
            supersededNotificationMmsId: Long?,
        ): Long = 1L

        override fun applyDeliveryReport(pdu: DeliveryIndPdu): Int = 0

        override fun readPersistedMessage(mmsId: Long): PersistedMmsRecord? = null
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() {
            // no-op
        }

        override fun startInitialSortIfAuthorized() {
            // no-op
        }
    }

    private class SuspendingAppMetadataDao(
        private val values: Map<String, String>,
        private val throwCancellation: Boolean = false,
    ) : AppMetadataDao {
        var getByKeyCalls: Int = 0

        override suspend fun upsert(entity: AppMetadataEntity) {
            // no-op
        }

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            yield()
            getByKeyCalls += 1
            if (throwCancellation) {
                throw CancellationException("cancelled dao read")
            }
            val value = values[key] ?: return null
            return AppMetadataEntity(
                metadataKey = key,
                metadataValue = value,
                createdAtEpochMillis = 0L,
                updatedAtEpochMillis = 0L,
            )
        }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(null)

        override suspend fun deleteByKey(key: String) {
            // no-op
        }
    }

    private class CapturingSmsTransportGateway(
        private val throwOnSend: Boolean = false,
    ) : SmsTransportGateway {
        var lastText: String? = null
        var lastDeliveryIntent: PendingIntent? = null

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            if (throwOnSend) {
                throw IllegalStateException("radio offline")
            }
            lastText = body
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            if (throwOnSend) {
                throw IllegalStateException("radio offline")
            }
            lastText = body
            lastDeliveryIntent = deliveryIntentFactory?.invoke(0, 1)
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) {
            // no-op
        }
    }

    class FakeSmsProvider : ContentProvider() {
        private var nextId: Long = 1L
        private val rows = mutableMapOf<Long, ContentValues>()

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
                        Telephony.Sms._ID,
                        Telephony.Sms.ADDRESS,
                        Telephony.Sms.BODY,
                        Telephony.Sms.SUBSCRIPTION_ID,
                        Telephony.Sms.THREAD_ID,
                        Telephony.Sms.TYPE,
                    )
            val cursor = MatrixCursor(cols)
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            val matches = if (id != null && id >= 0L) listOfNotNull(rows[id]?.let { id to it }) else rows.entries.map { it.key to it.value }
            for ((rowId, cv) in matches) {
                val values =
                    cols.map { col ->
                        when (col) {
                            Telephony.Sms._ID -> rowId
                            Telephony.Sms.THREAD_ID -> cv.getAsLong(Telephony.Sms.THREAD_ID) ?: 10L
                            else -> cv.get(col)
                        }
                    }
                cursor.addRow(values)
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val copy = ContentValues(values ?: ContentValues())
            if (!copy.containsKey(Telephony.Sms.THREAD_ID)) {
                copy.put(Telephony.Sms.THREAD_ID, 10L)
            }
            rows[id] = copy
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            val existing = rows[id] ?: return 0
            if (values != null) {
                existing.putAll(values)
            }
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1
    }

    private class TrackingFailedNotificationDispatcher(
        private val throwCancellationOnNotify: Boolean = false,
    ) : SmsNotificationDispatcher {
        var syncFailedCalls: Int = 0
        var suspendFailedCalls: Int = 0

        override fun ensureChannelsRegistered() {
            // no-op
        }

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            // no-op
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            // no-op
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) {
            syncFailedCalls += 1
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            syncFailedCalls += 1
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
        ) {
            yield()
            if (throwCancellationOnNotify) {
                throw CancellationException("cancelled failed notification")
            }
            suspendFailedCalls += 1
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            yield()
            if (throwCancellationOnNotify) {
                throw CancellationException("cancelled failed notification")
            }
            suspendFailedCalls += 1
        }
    }
}

private fun sampleRetrieveConf(): RetrieveConfPdu =
    RetrieveConfPdu(
        dateEpochSeconds = 1_750_000_000L,
        contentType = WspContentType(mimeType = "application/vnd.wap.multipart.related"),
        parts = emptyList(),
    )

private fun sampleNotificationInd(): NotificationIndPdu =
    NotificationIndPdu(
        transactionId = "tx-1",
        messageSizeBytes = 128L,
        expirySeconds = 3_600L,
        contentLocation = "http://mmsc.example/1",
    )

private fun cancellingMmsHooks(): MmsTransferLifecycleHooks =
    object : MmsTransferLifecycleHooks {
        override suspend fun onInboundMmsCompletedSuspend(event: InboundMmsCompletedEvent) {
            yield()
            throw CancellationException("inbound completed")
        }

        override suspend fun onInboundMmsDeferredSuspend(event: InboundMmsDeferredEvent) {
            yield()
            throw CancellationException("inbound deferred")
        }

        override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
            yield()
            throw CancellationException("inbound download failed")
        }

        override suspend fun onOutboundMmsCompletedSuspend(event: OutboundMmsCompletedEvent) {
            yield()
            throw CancellationException("outbound completed")
        }

        override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
            yield()
            throw CancellationException("outbound failed")
        }
    }

private fun failingMmsHooks(onInvoke: () -> Unit): MmsTransferLifecycleHooks =
    object : MmsTransferLifecycleHooks {
        override fun onInboundMmsCompleted(event: InboundMmsCompletedEvent) = failHook("sync inbound completed")

        override suspend fun onInboundMmsCompletedSuspend(event: InboundMmsCompletedEvent) = failHook("suspend inbound completed")

        override fun onInboundMmsDeferred(event: InboundMmsDeferredEvent) = failHook("sync inbound deferred")

        override suspend fun onInboundMmsDeferredSuspend(event: InboundMmsDeferredEvent) = failHook("suspend inbound deferred")

        override fun onInboundMmsDownloadFailed(event: InboundMmsDownloadFailedEvent) = failHook("sync inbound download failed")

        override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) =
            failHook("suspend inbound download failed")

        override fun onOutboundMmsCompleted(event: OutboundMmsCompletedEvent) = failHook("sync outbound completed")

        override suspend fun onOutboundMmsCompletedSuspend(event: OutboundMmsCompletedEvent) = failHook("suspend outbound completed")

        override fun onOutboundMmsFailed(event: OutboundMmsFailedEvent) = failHook("sync outbound failed")

        override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) = failHook("suspend outbound failed")

        private fun failHook(label: String): Nothing {
            onInvoke()
            throw IllegalStateException("boom: $label")
        }
    }
