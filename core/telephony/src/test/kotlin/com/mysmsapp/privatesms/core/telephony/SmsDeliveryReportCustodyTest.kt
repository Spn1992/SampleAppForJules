package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.UserManager
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.PersistedDeliveryTrackerState
import com.mysmsapp.privatesms.core.telephony.custody.PersistedSendTrackerState
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusMapper
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliveryStatusReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SmsDeliveryReportCustodyTest {
    private lateinit var context: Context
    private lateinit var smsProvider: DeliveryStatusSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
        )
        smsProvider = Robolectric.setupContentProvider(DeliveryStatusSmsProvider::class.java, "sms")
        Robolectric.setupContentProvider(EmptyMmsProvider::class.java, "mms")
        smsProvider.clear()
        context
            .getSharedPreferences(SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `OutboundSmsCustodyHandler wires explicit unexported deliveryIntent and transitions STATUS_PENDING to STATUS_COMPLETE`() =
        runTest {
            val transport = CapturingSmsTransportGateway()
            val handler = createOutboundHandler(transport)

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+919876543210"),
                    body = "Hello delivery report!",
                    subId = 1,
                ) as OutboundSmsResult.Sent

            val smsUri = result.messageUris.single()
            val smsId = ContentUris.parseId(smsUri)
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[smsId]?.status)
            assertEquals(1, transport.capturedDeliveryIntents.size)

            val sentShadow = shadowOf(transport.capturedSentIntents.single())
            val deliveryShadow = shadowOf(transport.capturedDeliveryIntents.single())
            assertNotEquals(sentShadow.requestCode, deliveryShadow.requestCode)

            val deliveryIntent = deliveryShadow.savedIntent
            assertEquals(context.packageName, deliveryIntent.`package`)
            assertEquals(SmsDeliveryStatusReceiver::class.java.name, deliveryIntent.component?.className)
            assertEquals(smsUri, deliveryIntent.data)

            handler.onSendStatusResultSuspend(
                smsUri = smsUri,
                recipient = "+919876543210",
                partIndex = 0,
                totalParts = 1,
                resultCode = Activity.RESULT_OK,
            )
            assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, smsProvider.rows[smsId]?.type)
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[smsId]?.status)

            val receiver = createDeliveryReceiver(roleHeld = true, handler = handler)
            deliverBroadcast(receiver, deliveryIntent, Activity.RESULT_OK)
            assertEquals(Telephony.Sms.STATUS_COMPLETE, smsProvider.rows[smsId]?.status)
        }

    @Test
    fun `multipart SMS stays STATUS_PENDING until all parts deliver and marks STATUS_FAILED if any part fails`() =
        runTest {
            val handler = createOutboundHandler(CapturingSmsTransportGateway())

            val okUri =
                (handler.sendAndPersistSmsSuspend(listOf("+919876543211"), "Part test ok", 1) as OutboundSmsResult.Sent)
                    .messageUris
                    .single()
            val okId = ContentUris.parseId(okUri)

            handler.onDeliveryStatusResultSuspend(
                okUri,
                partIndex = 0,
                totalParts = 2,
                providerDeliveryStatus = Telephony.Sms.STATUS_COMPLETE,
            )
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[okId]?.status)

            handler.onDeliveryStatusResultSuspend(
                okUri,
                partIndex = 1,
                totalParts = 2,
                providerDeliveryStatus = Telephony.Sms.STATUS_COMPLETE,
            )
            assertEquals(Telephony.Sms.STATUS_COMPLETE, smsProvider.rows[okId]?.status)

            val failUri =
                (handler.sendAndPersistSmsSuspend(listOf("+919876543212"), "Part test fail", 1) as OutboundSmsResult.Sent)
                    .messageUris
                    .single()
            val failId = ContentUris.parseId(failUri)
            handler.onDeliveryStatusResultSuspend(
                failUri,
                partIndex = 0,
                totalParts = 2,
                providerDeliveryStatus = Telephony.Sms.STATUS_FAILED,
            )
            assertEquals(Telephony.Sms.STATUS_FAILED, smsProvider.rows[failId]?.status)
        }

    @Test
    fun `multipart SMS send and delivery trackers survive process death without storing PII`() =
        runTest {
            val sensitiveRecipient = "+919876540001"
            val sensitiveBody = "Confidential multipart secret 998877"
            val firstHandler = createOutboundHandler(CapturingSmsTransportGateway(partCount = 2))
            val okUri =
                (firstHandler.sendAndPersistSmsSuspend(listOf(sensitiveRecipient), sensitiveBody, 1) as OutboundSmsResult.Sent)
                    .messageUris
                    .single()
            val okId = ContentUris.parseId(okUri)

            // Part 0 succeeds before process death
            firstHandler.onSendStatusResultSuspend(
                okUri,
                sensitiveRecipient,
                partIndex = 0,
                totalParts = 2,
                resultCode = Activity.RESULT_OK,
            )
            firstHandler.onDeliveryStatusResultSuspend(
                okUri,
                partIndex = 0,
                totalParts = 2,
                providerDeliveryStatus = Telephony.Sms.STATUS_COMPLETE,
            )
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, smsProvider.rows[okId]?.type)
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[okId]?.status)

            val prefs = context.getSharedPreferences(SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME, Context.MODE_PRIVATE)
            val prefsDump = prefs.all.toString()
            assertFalse("Persisted tracker store must not contain phone numbers", prefsDump.contains(sensitiveRecipient))
            assertFalse("Persisted tracker store must not contain message body", prefsDump.contains(sensitiveBody))

            // Simulate process death: instantiate a fresh OutboundSmsCustodyHandler backed by the same Context
            val restartedHandler = createOutboundHandler(CapturingSmsTransportGateway(partCount = 2))
            restartedHandler.onSendStatusResultSuspend(
                okUri,
                sensitiveRecipient,
                partIndex = 1,
                totalParts = 2,
                resultCode = Activity.RESULT_OK,
            )
            assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, smsProvider.rows[okId]?.type)

            restartedHandler.onDeliveryStatusResultSuspend(
                okUri,
                partIndex = 1,
                totalParts = 2,
                providerDeliveryStatus = Telephony.Sms.STATUS_COMPLETE,
            )
            assertEquals(Telephony.Sms.STATUS_COMPLETE, smsProvider.rows[okId]?.status)
            assertTrue(prefs.all.isEmpty())
        }

    @Test
    fun `multipart SMS failure notification is deduplicated across process death`() =
        runTest {
            val sensitiveRecipient = "+919876540002"
            val failedNotifications = mutableListOf<Pair<Uri?, String>>()
            val recordingDispatcher =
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
                    ) {
                        failedNotifications += messageUri to recipient
                    }
                }

            val firstHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = CapturingSmsTransportGateway(partCount = 2),
                    notificationDispatcher = recordingDispatcher,
                    backgroundInboxSorter = NoOpInboxSorter(),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsDeliveryReportsEnabled = true),
                )
            val failUri =
                (firstHandler.sendAndPersistSmsSuspend(listOf(sensitiveRecipient), "Fail across restart", 1) as OutboundSmsResult.Sent)
                    .messageUris
                    .single()
            val failId = ContentUris.parseId(failUri)
            firstHandler.onSendStatusResultSuspend(failUri, sensitiveRecipient, 0, 2, SmsManager.RESULT_ERROR_GENERIC_FAILURE)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, smsProvider.rows[failId]?.type)
            assertEquals(1, failedNotifications.size)

            // Process dies and restarts before part 1 fails -> must NOT emit duplicate failure notification
            val restartedHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = CapturingSmsTransportGateway(partCount = 2),
                    notificationDispatcher = recordingDispatcher,
                    backgroundInboxSorter = NoOpInboxSorter(),
                    preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsDeliveryReportsEnabled = true),
                )
            restartedHandler.onSendStatusResultSuspend(failUri, sensitiveRecipient, 1, 2, SmsManager.RESULT_ERROR_GENERIC_FAILURE)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, smsProvider.rows[failId]?.type)
            assertEquals("Failure notification must be deduplicated across process death", 1, failedNotifications.size)
            assertTrue(
                context
                    .getSharedPreferences(SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME, Context.MODE_PRIVATE)
                    .all
                    .isEmpty(),
            )
        }

    @Test
    fun `retryFailedSmsSuspend resets status to STATUS_PENDING and wires deliveryIntent`() =
        runTest {
            val transport = CapturingSmsTransportGateway()
            val handler = createOutboundHandler(transport)

            val initialUri =
                (handler.sendAndPersistSmsSuspend(listOf("+919876543213"), "Retry me", 1) as OutboundSmsResult.Sent)
                    .messageUris
                    .single()
            val smsId = ContentUris.parseId(initialUri)
            handler.onSendStatusResultSuspend(initialUri, "+919876543213", 0, 1, SmsManager.RESULT_ERROR_GENERIC_FAILURE)
            handler.onDeliveryStatusResultSuspend(initialUri, 0, 1, Telephony.Sms.STATUS_FAILED)
            assertEquals(Telephony.Sms.STATUS_FAILED, smsProvider.rows[smsId]?.status)

            transport.capturedDeliveryIntents.clear()
            val retried = handler.retryFailedSmsSuspend(initialUri)
            assertTrue(retried is OutboundSmsResult.Sent)
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[smsId]?.status)
            assertEquals(1, transport.capturedDeliveryIntents.size)
        }

    @Test
    fun `SmsDeliveryStatusMapper maps 3GPP and 3GPP2 TP-Status codes and falls back safely on malformed PDU`() {
        assertEquals(Telephony.Sms.STATUS_COMPLETE, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(0x00, "3gpp"))
        assertEquals(Telephony.Sms.STATUS_COMPLETE, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(0x02, "3gpp"))
        assertEquals(Telephony.Sms.STATUS_PENDING, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(0x20, "3gpp"))
        assertEquals(Telephony.Sms.STATUS_PENDING, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(0x3F, "3gpp"))
        assertEquals(Telephony.Sms.STATUS_FAILED, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(0x40, "3gpp"))
        assertEquals(Telephony.Sms.STATUS_FAILED, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(0x7F, "3gpp"))
        assertEquals(Telephony.Sms.STATUS_COMPLETE, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(0x00, "3gpp2"))
        assertEquals(Telephony.Sms.STATUS_PENDING, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(2 shl 16, "3gpp2"))
        assertEquals(Telephony.Sms.STATUS_FAILED, SmsDeliveryStatusMapper.mapTpStatusToProviderStatus(3 shl 16, "3gpp2"))

        val malformedIntent =
            Intent(context, SmsDeliveryStatusReceiver::class.java).apply {
                putExtra("pdu", byteArrayOf(0x01, 0x02))
                putExtra("format", "3gpp")
            }
        assertEquals(
            Telephony.Sms.STATUS_COMPLETE,
            SmsDeliveryStatusMapper.resolveProviderDeliveryStatus(malformedIntent, Activity.RESULT_OK),
        )
        assertEquals(
            Telephony.Sms.STATUS_FAILED,
            SmsDeliveryStatusMapper.resolveProviderDeliveryStatus(
                malformedIntent,
                SmsManager.RESULT_ERROR_GENERIC_FAILURE,
            ),
        )
    }

    @Test
    fun `SmsDeliveryStatusReceiver rejects malformed URIs, invalid part indices, and revoked SMS role, and is unexported`() =
        runTest {
            val handler = createOutboundHandler(CapturingSmsTransportGateway())
            val sentUri =
                (handler.sendAndPersistSmsSuspend(listOf("+919876543214"), "Guard test", 1) as OutboundSmsResult.Sent)
                    .messageUris
                    .single()
            val smsId = ContentUris.parseId(sentUri)

            val deniedReceiver = createDeliveryReceiver(roleHeld = false, handler = handler)
            val validIntent =
                Intent(context, SmsDeliveryStatusReceiver::class.java).apply {
                    data = sentUri
                    putExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, 0)
                    putExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, 1)
                }
            deliverBroadcast(deniedReceiver, validIntent, Activity.RESULT_OK)
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[smsId]?.status)

            val receiver = createDeliveryReceiver(roleHeld = true, handler = handler)
            deliverBroadcast(receiver, null, Activity.RESULT_OK)
            deliverBroadcast(
                receiver,
                Intent(context, SmsDeliveryStatusReceiver::class.java).apply { data = Uri.parse("content://mms/$smsId") },
                Activity.RESULT_OK,
            )
            deliverBroadcast(
                receiver,
                Intent(context, SmsDeliveryStatusReceiver::class.java).apply {
                    data = sentUri
                    putExtra(SmsDeliveryStatusReceiver.EXTRA_PART_INDEX, 5)
                    putExtra(SmsDeliveryStatusReceiver.EXTRA_TOTAL_PARTS, 2)
                },
                Activity.RESULT_OK,
            )
            assertEquals(Telephony.Sms.STATUS_PENDING, smsProvider.rows[smsId]?.status)

            val receiverInfo = context.packageManager.getReceiverInfo(ComponentName(context, SmsDeliveryStatusReceiver::class.java), 0)
            assertFalse("SmsDeliveryStatusReceiver must be unexported", receiverInfo.exported)
        }

    @Test
    fun `AndroidTelephonyThreadRepository exposes smsStatus and deliveryReportStatus and invalidates thread signature on status change`() =
        runTest {
            val smsUri =
                smsProvider.insert(
                    Telephony.Sms.CONTENT_URI,
                    ContentValues().apply {
                        put(Telephony.Sms.THREAD_ID, 42L)
                        put(Telephony.Sms.ADDRESS, "+919876543215")
                        put(Telephony.Sms.BODY, "Delivery visibility")
                        put(Telephony.Sms.DATE, 1_730_000_100_000L)
                        put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                        put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_PENDING)
                        put(Telephony.Sms.READ, 1)
                    },
                )
            val smsId = ContentUris.parseId(smsUri)

            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = guard(roleHeld = true),
                    backgroundInboxSorter = NoOpInboxSorter(),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            val initialRecord = repo.loadMessagesForThread(threadId = 42L).single()
            assertEquals(Telephony.Sms.STATUS_PENDING, initialRecord.smsStatus)
            assertEquals(SmsDeliveryReportStatus.PENDING, initialRecord.deliveryReportStatus)
            val pendingSignature = repo.readThreadSignature(threadId = 42L, fallbackAddress = null)!!

            smsProvider.rows[smsId] = smsProvider.rows[smsId]!!.copy(status = Telephony.Sms.STATUS_COMPLETE)

            val deliveredRecord = repo.loadMessagesForThread(threadId = 42L).single()
            assertEquals(Telephony.Sms.STATUS_COMPLETE, deliveredRecord.smsStatus)
            assertEquals(SmsDeliveryReportStatus.DELIVERED, deliveredRecord.deliveryReportStatus)
            val deliveredSignature = repo.readThreadSignature(threadId = 42L, fallbackAddress = null)!!

            assertNotEquals(pendingSignature.latestSmsStatusHash, deliveredSignature.latestSmsStatusHash)
        }

    @Test
    fun `OutboundSmsCustodyHandler writes STATUS_NONE and passes null deliveryIntentFactory when delivery reports disabled`() =
        runTest {
            val transport = CapturingSmsTransportGateway(partCount = 2)
            val handler = createOutboundHandler(transport, deliveryReportsEnabled = false)

            val result =
                handler.sendAndPersistSmsSuspend(
                    recipients = listOf("+919876543220"),
                    body = "Long multipart message sent with delivery reports disabled",
                    subId = 1,
                ) as OutboundSmsResult.Sent

            val smsUri = result.messageUris.single()
            val smsId = ContentUris.parseId(smsUri)
            assertEquals(Telephony.Sms.STATUS_NONE, smsProvider.rows[smsId]?.status)
            assertEquals(2, transport.capturedSentIntents.size)
            assertTrue(transport.capturedDeliveryIntents.isEmpty())
            assertTrue(transport.sawNullDeliveryIntentFactory)

            handler.onSendStatusResultSuspend(smsUri, "+919876543220", 0, 2, SmsManager.RESULT_ERROR_GENERIC_FAILURE)
            transport.capturedSentIntents.clear()
            transport.capturedDeliveryIntents.clear()
            transport.sawNullDeliveryIntentFactory = false

            val retried = handler.retryFailedSmsSuspend(smsUri)
            assertTrue(retried is OutboundSmsResult.Sent)
            assertEquals(Telephony.Sms.STATUS_NONE, smsProvider.rows[smsId]?.status)
            assertTrue(transport.capturedDeliveryIntents.isEmpty())
            assertTrue(transport.sawNullDeliveryIntentFactory)
        }

    @Test
    fun `TelephonyMetadataPreferenceReader reads AppMetadataDao and fails closed when locked or unavailable`() =
        runTest {
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val dao = db.appMetadataDao()
                val reader = TelephonyMetadataPreferenceReader(context = context, appMetadataDao = dao)

                assertFalse("Suspend default must be false when key absent", reader.isSmsDeliveryReportsEnabledSuspend())

                dao.upsert(
                    AppMetadataEntity(
                        metadataKey = TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED,
                        metadataValue = "true",
                        createdAtEpochMillis = 1000L,
                        updatedAtEpochMillis = 1000L,
                    ),
                )
                assertTrue(reader.isSmsDeliveryReportsEnabledSuspend())

                val userManager = context.getSystemService(UserManager::class.java)
                if (userManager != null) {
                    shadowOf(userManager).setUserUnlocked(false)
                    assertFalse("Direct Boot locked suspend must fail closed to false", reader.isSmsDeliveryReportsEnabledSuspend())
                    shadowOf(userManager).setUserUnlocked(true)
                }

                val throwingDao =
                    object : AppMetadataDao {
                        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = emptyFlow()

                        override suspend fun getByKey(key: String): AppMetadataEntity? = error("Encrypted DB locked")

                        override suspend fun upsert(entity: AppMetadataEntity) = Unit

                        override suspend fun deleteByKey(key: String) = Unit
                    }
                val failingReader = TelephonyMetadataPreferenceReader(context = context, appMetadataDao = throwingDao)
                assertFalse(failingReader.isSmsDeliveryReportsEnabledSuspend())
                assertNull(dao.getByKey("nonexistent_key"))
            } finally {
                db.close()
            }
        }

    @Test
    fun `SharedPreferencesOutboundSmsTrackerStore uses apply without commit and batches clearTracker into a single edit`() {
        val recordingPrefsByName = LinkedHashMap<String, RecordingSharedPreferences>()
        val recordingContext =
            object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences =
                    recordingPrefsByName.getOrPut(name) {
                        RecordingSharedPreferences(super.getSharedPreferences(name, mode))
                    }
            }

        val store = SharedPreferencesOutboundSmsTrackerStore(recordingContext)
        val trackerKey = "content://sms/501"
        val sendState = PersistedSendTrackerState(totalParts = 3, succeededParts = setOf(0))
        val deliveryState = PersistedDeliveryTrackerState(totalParts = 3, deliveredParts = setOf(0))
        val failureDetails =
            SmsSendFailureDetails(
                reason = SmsSendFailureReason.GENERIC_FAILURE,
                resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                carrierErrorCode = 17,
            )

        store.saveSendTracker(trackerKey, sendState)
        store.saveDeliveryTracker(trackerKey, deliveryState)
        store.saveSendFailure(trackerKey, failureDetails)

        assertEquals(sendState, store.loadAllSendTrackers()[trackerKey])
        assertEquals(deliveryState, store.loadAllDeliveryTrackers()[trackerKey])
        assertEquals(failureDetails, store.loadSendFailure(trackerKey))

        val trackerPrefs = recordingPrefsByName.getValue(SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME)
        val failurePrefs = recordingPrefsByName.getValue(SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME)
        assertEquals(0, trackerPrefs.commitCalls)
        assertEquals(2, trackerPrefs.applyCalls)
        assertEquals(0, failurePrefs.commitCalls)
        assertEquals(1, failurePrefs.applyCalls)

        val editsBeforeClear = trackerPrefs.editCalls
        val appliesBeforeClear = trackerPrefs.applyCalls
        store.clearTracker(trackerKey)

        assertEquals(
            "clearTracker must batch send and delivery removal into one edit",
            editsBeforeClear + 1,
            trackerPrefs.editCalls,
        )
        assertEquals(appliesBeforeClear + 1, trackerPrefs.applyCalls)
        assertEquals(0, trackerPrefs.commitCalls)
        assertEquals(
            setOf("send_$trackerKey", "deliv_$trackerKey"),
            trackerPrefs.lastRemovedKeys,
        )
        assertTrue(store.loadAllSendTrackers().isEmpty())
        assertTrue(store.loadAllDeliveryTrackers().isEmpty())

        store.saveSendTracker(trackerKey, sendState)
        store.removeSendTracker(trackerKey)
        store.saveDeliveryTracker(trackerKey, deliveryState)
        store.removeDeliveryTracker(trackerKey)
        store.removeSendFailure(trackerKey)
        store.clearAll()

        assertEquals("Tracker prefs must never call synchronous commit()", 0, trackerPrefs.commitCalls)
        assertEquals("Failure prefs must never call synchronous commit()", 0, failurePrefs.commitCalls)
        assertTrue(trackerPrefs.applyCalls >= 8)
        assertTrue(failurePrefs.applyCalls >= 3)
    }

    @Test
    fun `OutboundSmsCustodyHandler processes concurrent multipart SMS status burst on Dispatchers IO`() =
        runBlocking {
            val partCount = 4
            val messageCount = 8
            val handler = createOutboundHandler(CapturingSmsTransportGateway(partCount = partCount))
            val uris =
                (0 until messageCount).map { idx ->
                    (
                        handler.sendAndPersistSmsSuspend(
                            recipients = listOf("+91987650000$idx"),
                            body = "Multipart burst message #$idx",
                            subId = 1,
                        ) as OutboundSmsResult.Sent
                    ).messageUris.single()
                }

            withContext(Dispatchers.IO) {
                val sendJobs =
                    uris.flatMapIndexed { idx, uri ->
                        (0 until partCount).map { partIndex ->
                            async {
                                handler.onSendStatusResultSuspend(
                                    smsUri = uri,
                                    recipient = "+91987650000$idx",
                                    partIndex = partIndex,
                                    totalParts = partCount,
                                    resultCode = Activity.RESULT_OK,
                                )
                            }
                        }
                    }
                val deliveryJobs =
                    uris.flatMap { uri ->
                        (0 until partCount).map { partIndex ->
                            async {
                                handler.onDeliveryStatusResultSuspend(
                                    smsUri = uri,
                                    partIndex = partIndex,
                                    totalParts = partCount,
                                    providerDeliveryStatus = Telephony.Sms.STATUS_COMPLETE,
                                )
                            }
                        }
                    }
                (sendJobs + deliveryJobs).awaitAll()
            }

            for (uri in uris) {
                val id = ContentUris.parseId(uri)
                assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, smsProvider.rows[id]?.type)
                assertEquals(Telephony.Sms.STATUS_COMPLETE, smsProvider.rows[id]?.status)
            }
            val prefs = context.getSharedPreferences(SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME, Context.MODE_PRIVATE)
            assertTrue(prefs.all.isEmpty())
        }

    private fun createOutboundHandler(
        transport: SmsTransportGateway,
        deliveryReportsEnabled: Boolean = true,
    ): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = transport,
            notificationDispatcher = NoOpNotificationDispatcher(),
            backgroundInboxSorter = NoOpInboxSorter(),
            preferenceReader = TelephonyMetadataPreferenceReader.fixed(smsDeliveryReportsEnabled = deliveryReportsEnabled),
        )

    private fun createDeliveryReceiver(
        roleHeld: Boolean,
        handler: OutboundSmsCustodyHandler,
    ): SmsDeliveryStatusReceiver =
        SmsDeliveryStatusReceiver(
            accessGuardOverride = guard(roleHeld),
            outboundHandlerOverride = handler,
            asyncDispatcher = UnconfinedTestDispatcher(),
        )

    private fun deliverBroadcast(
        receiver: SmsDeliveryStatusReceiver,
        intent: Intent?,
        resultCode: Int,
    ) {
        val pendingResult =
            ReflectionHelpers.callConstructor(
                BroadcastReceiver.PendingResult::class.java,
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, resultCode),
                ReflectionHelpers.ClassParameter.from(String::class.java, null),
                ReflectionHelpers.ClassParameter.from(Bundle::class.java, null),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
                ReflectionHelpers.ClassParameter.from(IBinder::class.java, null),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            )
        ReflectionHelpers.setField(receiver, "mPendingResult", pendingResult)
        receiver.onReceive(context, intent)
        runBlocking { receiver.lastAsyncJob?.join() }
    }

    private fun guard(roleHeld: Boolean): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit
                },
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
        )

    private class RecordingSharedPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        var editCalls: Int = 0
        var applyCalls: Int = 0
        var commitCalls: Int = 0
        var lastRemovedKeys: Set<String> = emptySet()

        override fun edit(): SharedPreferences.Editor {
            editCalls += 1
            val editorDelegate = delegate.edit()
            val removedKeys = LinkedHashSet<String>()
            return object : SharedPreferences.Editor by editorDelegate {
                override fun remove(key: String?): SharedPreferences.Editor {
                    if (key != null) removedKeys += key
                    editorDelegate.remove(key)
                    return this
                }

                override fun putString(
                    key: String?,
                    value: String?,
                ): SharedPreferences.Editor {
                    editorDelegate.putString(key, value)
                    return this
                }

                override fun clear(): SharedPreferences.Editor {
                    editorDelegate.clear()
                    return this
                }

                override fun apply() {
                    applyCalls += 1
                    lastRemovedKeys = removedKeys.toSet()
                    editorDelegate.apply()
                }

                override fun commit(): Boolean {
                    commitCalls += 1
                    lastRemovedKeys = removedKeys.toSet()
                    return editorDelegate.commit()
                }
            }
        }
    }

    private class CapturingSmsTransportGateway(
        private val partCount: Int = 1,
    ) : SmsTransportGateway {
        val capturedSentIntents = mutableListOf<PendingIntent>()
        val capturedDeliveryIntents = mutableListOf<PendingIntent>()
        var sawNullDeliveryIntentFactory: Boolean = false

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sentIntent?.let { capturedSentIntents += it }
        }

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            deliveryIntentFactory: ((partIndex: Int, totalParts: Int) -> PendingIntent?)?,
        ) {
            if (deliveryIntentFactory == null) {
                sawNullDeliveryIntentFactory = true
            }
            for (partIndex in 0 until partCount) {
                sentIntentFactory(partIndex, partCount)?.let { capturedSentIntents += it }
                deliveryIntentFactory?.invoke(partIndex, partCount)?.let { capturedDeliveryIntents += it }
            }
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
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

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    data class SmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val type: Int,
        val status: Int,
        val read: Int,
        val errorCode: Int,
        val subId: Int,
    )

    class DeliveryStatusSmsProvider : ContentProvider() {
        val rows = LinkedHashMap<Long, SmsRow>()
        private var nextId = 1L

        @Synchronized
        fun clear() {
            rows.clear()
            nextId = 1L
        }

        override fun onCreate(): Boolean = true

        @Synchronized
        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            rows[id] =
                SmsRow(
                    id = id,
                    threadId = values?.getAsLong(Telephony.Sms.THREAD_ID) ?: 1L,
                    address = values?.getAsString(Telephony.Sms.ADDRESS).orEmpty(),
                    body = values?.getAsString(Telephony.Sms.BODY).orEmpty(),
                    date = values?.getAsLong(Telephony.Sms.DATE) ?: System.currentTimeMillis(),
                    type = values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX,
                    status = values?.getAsInteger(Telephony.Sms.STATUS) ?: Telephony.Sms.STATUS_NONE,
                    read = values?.getAsInteger(Telephony.Sms.READ) ?: 0,
                    errorCode = values?.getAsInteger(Telephony.Sms.ERROR_CODE) ?: 0,
                    subId = values?.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID) ?: -1,
                )
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id)
        }

        @Synchronized
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return 0
            val existing = rows[id] ?: return 0
            rows[id] =
                existing.copy(
                    type = values?.getAsInteger(Telephony.Sms.TYPE) ?: existing.type,
                    status = values?.getAsInteger(Telephony.Sms.STATUS) ?: existing.status,
                    errorCode = values?.getAsInteger(Telephony.Sms.ERROR_CODE) ?: existing.errorCode,
                    date = values?.getAsLong(Telephony.Sms.DATE) ?: existing.date,
                    read = values?.getAsInteger(Telephony.Sms.READ) ?: existing.read,
                )
            return 1
        }

        @Synchronized
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: DEFAULT_COLUMNS
            val cursor = MatrixCursor(cols)
            val targetId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
            val matching = filterRows(targetId, selection, selectionArgs)
            for (row in matching) {
                cursor.addRow(Array<Any?>(cols.size) { index -> columnValue(row, cols[index]) })
            }
            return cursor
        }

        private fun filterRows(
            targetId: Long?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): List<SmsRow> =
            rows.values.filter { row ->
                when {
                    targetId != null -> row.id == targetId
                    selection?.contains(Telephony.Sms.THREAD_ID) == true && selectionArgs != null ->
                        row.threadId == selectionArgs.firstOrNull()?.toLongOrNull()
                    else -> true
                }
            }

        private fun columnValue(
            row: SmsRow,
            col: String,
        ): Any? =
            when (col) {
                BaseColumns._ID -> row.id
                Telephony.Sms.THREAD_ID -> row.threadId
                Telephony.Sms.ADDRESS -> row.address
                Telephony.Sms.BODY -> row.body
                Telephony.Sms.DATE -> row.date
                Telephony.Sms.TYPE -> row.type
                Telephony.Sms.STATUS -> row.status
                Telephony.Sms.READ -> row.read
                Telephony.Sms.ERROR_CODE -> row.errorCode
                Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                else -> null
            }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String = "vnd.android-dir/mms-sms"

        companion object {
            private val DEFAULT_COLUMNS =
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.STATUS,
                    Telephony.Sms.READ,
                    Telephony.Sms.ERROR_CODE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
        }
    }

    class EmptyMmsProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(BaseColumns._ID))

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun getType(uri: Uri): String = "vnd.android-dir/mms"
    }
}
