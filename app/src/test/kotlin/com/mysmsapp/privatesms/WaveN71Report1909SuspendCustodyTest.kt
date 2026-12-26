package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.feature.blocking.Report1909DispatchResult
import com.mysmsapp.privatesms.feature.blocking.TelephonyReport1909Dispatcher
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN71Report1909SuspendCustodyTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
    }

    @Test
    fun `queueReportSms invokes sendAndPersistSmsSuspend without runBlocking IO reads`() =
        runTest {
            val dao =
                TrackingPreferenceDao(
                    values =
                        mapOf(
                            TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED to "true",
                            TelephonyMetadataPreferenceReader.KEY_SMS_SIMPLE_CHARACTERS_ENABLED to "true",
                        ),
                )
            val gateway = CapturingGateway()
            val notifications = TrackingNotificationDispatcher()
            val dispatcher = TelephonyReport1909Dispatcher(buildHandler(dao, gateway, notifications))

            val payload = "“Spam” — loan offer, VM-SPAM, 21/12/26"
            val result = dispatcher.queueReportSms(payload)

            assertEquals(Report1909DispatchResult.Queued, result)
            assertEquals(TelephonyReport1909Dispatcher.TRAI_DND_SHORT_CODE, gateway.lastRecipient)
            assertEquals(SmsSimpleCharacterTransliterator.transliterate(payload), gateway.lastSentText)
            assertNotNull("Delivery report PendingIntent must be attached", gateway.lastDeliveryIntent)
            assertTrue(
                "Preference reads must not park Dispatchers.IO via runBlocking: ${dao.queryThreads}",
                dao.queryThreads.size >= 2 &&
                    dao.queryThreads.none { it.startsWith("DefaultDispatcher-worker") },
            )
            assertEquals(0, notifications.syncFailedCalls.get())
        }

    @Test
    fun `queueReportSms forwards explicit subId to OutboundSmsCustodyHandler`() =
        runTest {
            val dao = TrackingPreferenceDao(emptyMap())
            val gateway = CapturingGateway()
            val notifications = TrackingNotificationDispatcher()
            val dispatcher = TelephonyReport1909Dispatcher(buildHandler(dao, gateway, notifications))

            val result =
                dispatcher.queueReportSms(
                    payload = "Spam loan offer, VM-SPAM, 25/12/26",
                    subId = 22,
                )

            assertEquals(Report1909DispatchResult.Queued, result)
            assertEquals(22, gateway.lastSubId)
            assertEquals(TelephonyReport1909Dispatcher.TRAI_DND_SHORT_CODE, gateway.lastRecipient)
        }

    @Test
    fun `queueReportSms notifies via notifyFailedMessageSuspend on send failure`() =
        runTest {
            val dao = TrackingPreferenceDao(emptyMap())
            val gateway = CapturingGateway(throwOnSend = true)
            val notifications = TrackingNotificationDispatcher()
            val dispatcher = TelephonyReport1909Dispatcher(buildHandler(dao, gateway, notifications))

            val result = dispatcher.queueReportSms("Spam report payload")

            assertTrue("Expected Failed dispatch result, got $result", result is Report1909DispatchResult.Failed)
            assertEquals(1, notifications.suspendFailedCalls.get())
            assertEquals(0, notifications.syncFailedCalls.get())
        }

    @Test
    fun `queueReportSms propagates CancellationException from suspending preference read`() =
        runTest {
            val dao = TrackingPreferenceDao(emptyMap(), throwCancellation = true)
            val gateway = CapturingGateway()
            val notifications = TrackingNotificationDispatcher()
            val dispatcher = TelephonyReport1909Dispatcher(buildHandler(dao, gateway, notifications))

            try {
                dispatcher.queueReportSms("Spam report payload")
                fail("Expected CancellationException to propagate")
            } catch (expected: CancellationException) {
                assertEquals("cancelled 1909 preference read", expected.message)
            }
        }

    private fun buildHandler(
        dao: TrackingPreferenceDao,
        gateway: CapturingGateway,
        notifications: TrackingNotificationDispatcher,
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = notifications,
            backgroundInboxSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun syncAuthorizationState() = Unit

                    override fun startInitialSortIfAuthorized() = Unit
                },
            preferenceReader = TelephonyMetadataPreferenceReader(context, dao),
        )

    private class TrackingPreferenceDao(
        private val values: Map<String, String>,
        private val throwCancellation: Boolean = false,
    ) : AppMetadataDao {
        val queryThreads = CopyOnWriteArrayList<String>()

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flowOf(values[key]?.let { AppMetadataEntity(key, it, 0L, 0L) })

        override suspend fun getByKey(key: String): AppMetadataEntity? {
            queryThreads += Thread.currentThread().name
            if (throwCancellation) {
                yield()
                throw CancellationException("cancelled 1909 preference read")
            }
            return values[key]?.let { AppMetadataEntity(key, it, 0L, 0L) }
        }

        override suspend fun upsert(entity: AppMetadataEntity) = Unit

        override suspend fun deleteByKey(key: String) = Unit
    }

    private class CapturingGateway(
        private val throwOnSend: Boolean = false,
    ) : SmsTransportGateway {
        var lastSubId: Int? = null
        var lastRecipient: String? = null
        var lastSentText: String? = null
        var lastDeliveryIntent: PendingIntent? = null

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            if (throwOnSend) error("Simulated radio error")
            lastSubId = subId
            lastRecipient = destinationAddress
            lastSentText = body
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            if (throwOnSend) error("Simulated radio error")
            lastSubId = subId
            lastRecipient = destinationAddress
            lastSentText = body
            lastDeliveryIntent = deliveryIntentFactory?.invoke(0, 1)
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class TrackingNotificationDispatcher : SmsNotificationDispatcher {
        val syncFailedCalls = AtomicInteger(0)
        val suspendFailedCalls = AtomicInteger(0)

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
        ) {
            syncFailedCalls.incrementAndGet()
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            syncFailedCalls.incrementAndGet()
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
        ) {
            suspendFailedCalls.incrementAndGet()
        }

        override suspend fun notifyFailedMessageSuspend(
            messageUri: Uri?,
            recipient: String,
            threadId: Long?,
            recipientDisplayName: String?,
        ) {
            suspendFailedCalls.incrementAndGet()
        }
    }

    class FakeSmsContentProvider : ContentProvider() {
        private var nextId = 1L

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri = ContentUris.withAppendedId(Uri.parse("content://sms"), nextId++)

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
        ): Int = 1
    }
}
