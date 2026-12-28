package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.provider.BaseColumns
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsMessage
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.IncomingNotificationRoutingOptions
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliverReceiver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPart
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsCompletedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveD8TelephonyReliabilityTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: ControlledSmsProvider
    private lateinit var mmsProvider: ControlledMmsProvider
    private lateinit var threadsProvider: ControlledThreadsProvider
    private lateinit var contactsProvider: CountingContactsProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        smsProvider = Robolectric.setupContentProvider(ControlledSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(ControlledMmsProvider::class.java, "mms")
        threadsProvider = Robolectric.setupContentProvider(ControlledThreadsProvider::class.java, "mms-sms")
        contactsProvider = Robolectric.setupContentProvider(CountingContactsProvider::class.java, ContactsContract.AUTHORITY)
        smsProvider.reset()
        mmsProvider.reset()
        threadsProvider.reset()
        contactsProvider.reset()
    }

    @After
    fun tearDown() {
        database.close()
        MmsTransferResultReceiver.testCoordinatorOverride = null
        MmsTransferResultReceiver.testDispatcherOverride = null
    }

    // -------------------------------------------------------------------------
    // Fix 1a: InboundSmsPersistenceHandler null insert retry & failure handling
    // -------------------------------------------------------------------------

    @Test
    fun `InboundSmsPersistenceHandler does not log success or notify when provider insert returns null persistently`() =
        runTest {
            smsProvider.nullInsertResponsesRemaining.set(10)
            val logger = RecordingLogger()
            val notifications = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val handler =
                InboundSmsPersistenceHandler(
                    context = app,
                    backgroundInboxSorter = sorter,
                    notificationDispatcher = notifications,
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    logger = logger,
                )

            val uri = handler.persistInboundSmsSuspend(arrayOf(createTestSmsMessage()), subId = 1)

            assertNull("Persistent null provider insert must return null", uri)
            assertEquals("Handler must retry once (2 total attempts)", 2, smsProvider.insertAttempts.get())
            assertFalse(
                "Must NOT log INBOUND_SMS_PERSISTED on null insert",
                logger.infoEvents.any { it == LogEvent.INBOUND_SMS_PERSISTED },
            )
            assertTrue(
                "Must log error event on null insert",
                logger.errorEvents.any { it == LogEvent.DATABASE_MAINTENANCE },
            )
            assertEquals(0, notifications.smsCalls.get())
            assertEquals(0, sorter.refreshCalls.get())
        }

    @Test
    fun `InboundSmsPersistenceHandler succeeds on retry when second insert returns URI`() =
        runTest {
            smsProvider.nullInsertResponsesRemaining.set(1)
            val logger = RecordingLogger()
            val notifications = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val handler =
                InboundSmsPersistenceHandler(
                    context = app,
                    backgroundInboxSorter = sorter,
                    notificationDispatcher = notifications,
                    notificationPrivacyFilter = MessageNotificationPrivacyFilter(database.vaultTrashDao()),
                    logger = logger,
                )

            val uri = handler.persistInboundSmsSuspend(arrayOf(createTestSmsMessage()), subId = 1)

            assertNotNull("Second attempt should succeed and return inserted URI", uri)
            assertEquals(2, smsProvider.insertAttempts.get())
            assertTrue(logger.infoEvents.any { it == LogEvent.INBOUND_SMS_PERSISTED })
            assertEquals(1, notifications.smsCalls.get())
            assertEquals(1, sorter.refreshCalls.get())
        }

    // -------------------------------------------------------------------------
    // Fix 1b: SmsDeliverReceiver surfaces errors instead of silently swallowing
    // -------------------------------------------------------------------------

    @Test
    fun `SmsDeliverReceiver logs error and sets RESULT_CANCELED when insert throws or returns null`() =
        runBlocking {
            smsProvider.throwOnInsert = IllegalStateException("Simulated provider crash")
            val logger = RecordingLogger()
            val handler =
                InboundSmsPersistenceHandler(
                    context = app,
                    backgroundInboxSorter = RecordingInboxSorter(),
                    notificationDispatcher = RecordingNotificationDispatcher(),
                    logger = logger,
                )
            val receiver =
                SmsDeliverReceiver(
                    accessGuardOverride = allowGuard(),
                    persistenceHandlerOverride = handler,
                    asyncDispatcher = Dispatchers.IO,
                    logger = logger,
                )
            val pendingResult = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(receiver, pendingResult)

            val intent =
                Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
                    putExtra("pdus", arrayOf(TEST_GSM_PDU))
                    putExtra("format", SmsMessage.FORMAT_3GPP)
                }
            receiver.onReceive(app, intent)
            receiver.lastAsyncJob!!.join()

            assertNotNull("Receiver must record persistence error", receiver.lastPersistenceError)
            assertEquals(Activity.RESULT_CANCELED, pendingResult.resultCode)
            assertTrue(isPendingResultFinished(pendingResult))
            assertTrue(logger.errorEvents.any { it == LogEvent.DATABASE_MAINTENANCE })
        }

    // -------------------------------------------------------------------------
    // Fix 1c: Fallback InboundMmsPersistenceHandler decodes & persists before deleting
    // -------------------------------------------------------------------------

    @Test
    fun `fallback InboundMmsPersistenceHandler decodes RetrieveConfPdu and persists addr and part rows before deleting staging file`() {
        val retrieveConfBytes =
            encodeFallbackRetrieveConf(
                transactionId = "tx-d8-ok",
                messageId = "msg-d8-ok",
                dateEpochSeconds = 1_750_000_000L,
                from = "+919811112222",
                to = listOf("+919800001111"),
                cc = listOf("+919800002222"),
                subject = "Fallback MMS",
                body = "Hello fallback MMS",
            )
        val stagedFile = File(app.cacheDir, "d8-mms-ok.pdu").apply { writeBytes(retrieveConfBytes) }
        val stagedUri = Uri.fromFile(stagedFile)
        val logger = RecordingLogger()
        val sorter = RecordingInboxSorter()
        val dispatcher = RecordingNotificationDispatcher()
        threadsProvider.threadIdToReturn = 404L
        val handler =
            createFallbackMmsHandler(
                sorter = sorter,
                logger = logger,
                notificationDispatcher = dispatcher,
                activeSimProvider = singleSimProvider(phoneNumber = "+919800001111"),
            )

        kotlinx.coroutines.runBlocking {
            handler.markMmsDownloadCompletedSuspend(mmsId = 77L, stagingUri = stagedUri)
        }

        assertTrue("Addr rows must be persisted", mmsProvider.insertedAddrRows.isNotEmpty())
        assertTrue("Part rows must be persisted", mmsProvider.insertedPartRows.isNotEmpty())
        assertEquals("Hello fallback MMS", mmsProvider.insertedPartRows.first().getAsString(Telephony.Mms.Part.TEXT))
        assertEquals(
            TelephonyCustodyContract.MMS_MESSAGE_TYPE_RETRIEVE_CONF,
            mmsProvider.lastUpdatedValues?.getAsInteger(Telephony.Mms.MESSAGE_TYPE),
        )
        assertEquals(listOf("+919811112222", "+919800002222"), threadsProvider.lastQueriedRecipients)
        assertEquals(404L, mmsProvider.lastUpdatedValues?.getAsLong(Telephony.Mms.THREAD_ID))
        assertEquals(1, dispatcher.mmsCalls.size)
        val notification = dispatcher.mmsCalls.single()
        assertEquals(404L, notification.threadId)
        assertFalse(notification.retryableDownloadPending)
        assertNull("Group MMS fallback notification must clear 1-to-1 reply sender", notification.sender)
        assertEquals("+919811112222", notification.senderDisplayName)
        assertEquals(1, sorter.refreshCalls.get())
    }

    @Test
    fun `fallback InboundMmsPersistenceHandler evaluates downloaded text body for OTP and scam signals`() =
        runTest {
            val retrieveConfBytes =
                MmsPduCodec.encode(
                    RetrieveConfPdu(
                        transactionId = "tx-d8-otp-scam",
                        messageId = "msg-d8-otp-scam",
                        dateEpochSeconds = 1_750_000_050L,
                        from = MmsAddress("+919811113333"),
                        to = listOf(MmsAddress("+919800001111")),
                        cc = emptyList(),
                        subject = MmsEncodedText("Security alert"),
                        retrieveStatus = MmsRetrieveStatus.OK,
                        contentType = WspContentType(mimeType = WspContentTypeCodec.MIME_MULTIPART_MIXED),
                        parts =
                            listOf(
                                MmsPart(
                                    contentType = "text/plain",
                                    payload =
                                        "Urgent! Your KYC is suspended. Verify immediately at http://bit.ly/fake-kyc OTP 482910"
                                            .toByteArray(),
                                ),
                            ),
                    ),
                )
            val stagedFile = File(app.cacheDir, "d8-mms-scam.pdu").apply { writeBytes(retrieveConfBytes) }
            val stagedUri = Uri.fromFile(stagedFile)
            val sorter = RecordingInboxSorter()
            val dispatcher = RecordingNotificationDispatcher()
            threadsProvider.threadIdToReturn = 505L
            val handler =
                createFallbackMmsHandler(
                    sorter = sorter,
                    logger = RecordingLogger(),
                    notificationDispatcher = dispatcher,
                )

            handler.markMmsDownloadCompletedSuspend(
                mmsId = 78L,
                stagingUri = stagedUri,
                subId = 2,
                receivedAtEpochMs = 1_750_000_050_000L,
            )

            assertEquals(1, dispatcher.mmsCalls.size)
            val notification = dispatcher.mmsCalls.single()
            assertEquals(505L, notification.threadId)
            assertEquals(2, notification.subId)
            assertEquals("+919811113333", notification.sender)
            assertEquals(1_750_000_050_000L, notification.otpMetadata.receivedAtEpochMs)
            assertTrue("Downloaded scam body must be flagged by post-persistence pipeline", notification.isScamFlagged)
            assertEquals(1, sorter.refreshCalls.get())
        }

    @Test
    fun `fallback InboundMmsPersistenceHandler preserves staging payload and marks retryable when payload is corrupt or missing`() {
        val corruptFile = File(app.cacheDir, "d8-mms-corrupt.pdu").apply { writeBytes(byteArrayOf(0x01, 0x02, 0x03)) }
        val corruptUri = Uri.fromFile(corruptFile)
        val logger = RecordingLogger()
        val sorter = RecordingInboxSorter()
        val dispatcher = RecordingNotificationDispatcher()
        val handler =
            createFallbackMmsHandler(
                sorter = sorter,
                logger = logger,
                notificationDispatcher = dispatcher,
            )

        kotlinx.coroutines.runBlocking {
            handler.markMmsDownloadCompletedSuspend(mmsId = 88L, stagingUri = corruptUri)
        }

        assertTrue("Staging payload must be preserved on decode failure", corruptFile.exists())
        assertTrue("Corrupt payload must NOT persist parts", mmsProvider.insertedPartRows.isEmpty())
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
            mmsProvider.lastUpdatedValues?.getAsInteger(Telephony.Mms.STATUS),
        )
        assertTrue("Corrupt payload must NOT trigger post-persistence notifications", dispatcher.mmsCalls.isEmpty())
        assertEquals(0, sorter.refreshCalls.get())
        assertTrue(logger.warnEvents.any { it == LogEvent.INBOUND_MMS_DOWNLOAD_FAILED })
    }

    // -------------------------------------------------------------------------
    // Fix 2: Non-blocking suspending MMS lifecycle hooks & callers
    // -------------------------------------------------------------------------

    @Test
    fun `DefaultMmsTransferLifecycleHooks suspend path runs without runBlocking and propagates CancellationException`() =
        runTest {
            val dispatcher = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val hooks =
                DefaultMmsTransferLifecycleHooks(
                    notificationDispatcher = dispatcher,
                    backgroundInboxSorter = sorter,
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = null,
                            notificationDispatcher = dispatcher,
                            backgroundInboxSorter = sorter,
                            notificationAllowPredicate = { _, _, _ -> throw CancellationException("Test cancel") },
                            isUserUnlocked = { true },
                        ),
                )

            var caughtCancellation = false
            try {
                hooks.onInboundMmsCompletedSuspend(
                    InboundMmsCompletedEvent(
                        mmsId = 99L,
                        mmsUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, 99L),
                        subscriptionId = 1,
                        threadId = 55L,
                        senderAddress = "+919800001234",
                        subject = "Cancel test",
                        textSnippet = "Body",
                        receivedAtEpochMs = 1_750_000_000_000L,
                    ),
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("CancellationException must be propagated, not swallowed", caughtCancellation)
        }

    @Test
    fun `MmsTransferResultReceiver invokes suspending onPendingIntentResultSuspend`() =
        runBlocking {
            val coordinator = RecordingSuspendMmsCoordinator()

            val transferReceiver = MmsTransferResultReceiver().apply { this.coordinator = coordinator }
            val transferPending = createPendingResult(Activity.RESULT_OK)
            attachPendingResult(transferReceiver, transferPending)
            transferReceiver.onReceive(
                app,
                Intent(MmsTransferResultReceiver.ACTION_MMS_DOWNLOADED).apply {
                    putExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_ID, "tx-suspend-1")
                },
            )
            transferReceiver.lastAsyncJob!!.join()
            assertEquals(1, coordinator.onPendingIntentResultSuspendCalls.get())
            assertEquals(0, coordinator.onPendingIntentResultSyncCalls.get())
        }

    // -------------------------------------------------------------------------
    // Fix 3: AndroidContactsResolver background HandlerThread & debounced flow
    // -------------------------------------------------------------------------

    @Test
    fun `AndroidContactsResolver observes on background HandlerThread without Binder queries and debounces bursts`() =
        runTest {
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val resolver = AndroidContactsResolver(app)

            assertNotEquals(
                "Contacts observer must NOT run on main looper",
                Looper.getMainLooper(),
                resolver.observerLooper,
            )

            val initialGen = resolver.cacheGeneration
            val emissions = CopyOnWriteArrayList<Long>()
            val collector =
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    resolver.contactsChangeFlow.collect { gen -> emissions += gen }
                }

            val queriesBefore = contactsProvider.totalQueries.get()
            repeat(10) {
                app.contentResolver.notifyChange(ContactsContract.Contacts.CONTENT_URI, null)
            }
            assertEquals(
                "onChange must not run synchronous ContentResolver queries on the caller/Binder thread",
                queriesBefore,
                contactsProvider.totalQueries.get(),
            )

            shadowOf(resolver.observerLooper).idleFor(Duration.ofMillis(500L))
            assertEquals(
                "Burst of 10 rapid notifications must debounce into a single emission after initial state",
                1,
                emissions.count { it > initialGen },
            )
            collector.cancel()
        }

    // -------------------------------------------------------------------------
    // Fix 4: ScheduledSmsRadioDispatcher per-message Mutex lock
    // -------------------------------------------------------------------------

    @Test
    fun `ScheduledSmsRadioDispatcher per-message Mutex prevents concurrent double-send for same UUID`() =
        runBlocking {
            val firstSendEntered = CompletableDeferred<Unit>()
            val allowFirstSendToFinish = CompletableDeferred<Unit>()
            val radioSendCount = AtomicInteger(0)
            val scheduleUuid = UUID.randomUUID().toString()
            val dispatcher =
                createScheduledDispatcher(
                    onRadioSend = {
                        val callNum = radioSendCount.incrementAndGet()
                        if (callNum == 1) {
                            firstSendEntered.complete(Unit)
                            runBlocking { allowFirstSendToFinish.await() }
                        }
                    },
                )
            dispatcher.scheduleMessage(
                scheduleUuid = scheduleUuid,
                conversationId = 10L,
                recipientAddress = "+919820144510",
                recipientDisplayName = "Ananya",
                bodyText = "Scheduled once",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = 1_750_000_000_000L,
                nowEpochMillis = 1_749_999_900_000L,
            )

            val job1 =
                async(Dispatchers.Default) {
                    dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = 1_750_000_001_000L)
                }
            firstSendEntered.await()
            val job2 =
                async(Dispatchers.Default) {
                    dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = 1_750_000_001_000L)
                }
            allowFirstSendToFinish.complete(Unit)
            awaitAll(job1, job2)

            assertEquals("Per-message lock must allow only 1 outbox insert", 1, smsProvider.insertAttempts.get())
            assertEquals("Per-message lock must allow only 1 radio send", 1, radioSendCount.get())
            val stored = database.scheduledMessageLedgerDao().getWithParts(scheduleUuid)
            assertEquals(ScheduledMessageState.SENDING.name, stored?.message?.state)
        }

    @Test
    fun `ScheduledSmsRadioDispatcher allows distinct schedule UUIDs to dispatch concurrently`() =
        runBlocking {
            val bothEntered = CountDownLatch(2)
            val releaseBoth = CountDownLatch(1)
            val dispatcher =
                createScheduledDispatcher(
                    onRadioSend = {
                        bothEntered.countDown()
                        releaseBoth.await(3, TimeUnit.SECONDS)
                    },
                )
            val uuid1 = UUID.randomUUID().toString()
            val uuid2 = UUID.randomUUID().toString()
            listOf(uuid1 to 10L, uuid2 to 11L).forEach { (id, convId) ->
                dispatcher.scheduleMessage(
                    scheduleUuid = id,
                    conversationId = convId,
                    recipientAddress = "+919820144510",
                    recipientDisplayName = "Ananya",
                    bodyText = "Concurrent message",
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = 1_750_000_000_000L,
                    nowEpochMillis = 1_749_999_900_000L,
                )
            }

            val j1 = async(Dispatchers.Default) { dispatcher.dispatchDueMessage(uuid1, nowEpochMillis = 1_750_000_001_000L) }
            val j2 = async(Dispatchers.Default) { dispatcher.dispatchDueMessage(uuid2, nowEpochMillis = 1_750_000_001_000L) }
            val overlapped = bothEntered.await(3, TimeUnit.SECONDS)
            releaseBoth.countDown()
            awaitAll(j1, j2)

            assertTrue("Distinct schedule UUIDs must not block each other", overlapped)
        }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun allowGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            smsRoleController = createHeldSmsRoleController(),
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState: StateFlow<OnboardingCompletionState> =
                        MutableStateFlow(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit

                    override suspend fun resetOnboarding() = Unit
                },
        )

    private fun createHeldSmsRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = app.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    @Suppress("LongParameterList")
    private fun encodeFallbackRetrieveConf(
        transactionId: String,
        messageId: String,
        dateEpochSeconds: Long,
        from: String,
        to: List<String>,
        cc: List<String>,
        subject: String,
        body: String,
    ): ByteArray =
        MmsPduCodec.encode(
            RetrieveConfPdu(
                transactionId = transactionId,
                messageId = messageId,
                dateEpochSeconds = dateEpochSeconds,
                from = MmsAddress(from),
                to = to.map(::MmsAddress),
                cc = cc.map(::MmsAddress),
                subject = MmsEncodedText(subject),
                retrieveStatus = MmsRetrieveStatus.OK,
                contentType = WspContentType(mimeType = WspContentTypeCodec.MIME_MULTIPART_MIXED),
                parts = listOf(MmsPart(contentType = "text/plain", payload = body.toByteArray())),
            ),
        )

    private fun singleSimProvider(phoneNumber: String): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getDefaultSmsSubscriptionId(): Int = 1

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Airtel",
                        displayName = "Airtel",
                        isDefaultSms = true,
                        phoneNumber = phoneNumber,
                    ),
                )
        }

    private fun createFallbackMmsHandler(
        sorter: BackgroundInboxSorter,
        logger: AppLogger,
        notificationDispatcher: SmsNotificationDispatcher = RecordingNotificationDispatcher(),
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    ): InboundMmsPersistenceHandler =
        InboundMmsPersistenceHandler(
            context = app,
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
            mobileDataChecker =
                object : MobileDataAvailabilityChecker {
                    override fun isMobileDataAvailable(): Boolean = true
                },
            logger = logger,
            postPersistenceCoordinator =
                InboundMessagePostPersistenceCoordinator(
                    context = app,
                    notificationDispatcher = notificationDispatcher,
                    backgroundInboxSorter = sorter,
                    notificationAllowPredicate = { _, _, _ -> true },
                    isUserUnlocked = { true },
                ),
            activeSimProvider = activeSimProvider,
        )

    private fun createScheduledDispatcher(onRadioSend: () -> Unit): ScheduledSmsRadioDispatcher {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = app,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val notificationHelper = ScheduleNotificationHelper(app)
        val roleController = createHeldSmsRoleController()
        val providerStore = TelephonySmsProviderStore(app, RecordingInboxSorter())
        val radioTransport =
            object : SmsRadioTransport {
                override fun sendSinglePart(
                    subId: Int?,
                    recipientAddress: String,
                    text: String,
                    sentIntent: PendingIntent,
                ) {
                    onRadioSend()
                }

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) {
                    onRadioSend()
                }
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = app,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = radioTransport,
                providerStore = providerStore,
                smsRoleController = roleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Default,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = app,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
            )
        return dispatcher
    }

    private fun createTestSmsMessage(): SmsMessage = SmsMessage.createFromPdu(TEST_GSM_PDU, SmsMessage.FORMAT_3GPP)

    private fun createPendingResult(initialCode: Int): BroadcastReceiver.PendingResult =
        ReflectionHelpers.callConstructor(
            BroadcastReceiver.PendingResult::class.java,
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, initialCode),
            ReflectionHelpers.ClassParameter.from(String::class.java, null),
            ReflectionHelpers.ClassParameter.from(Bundle::class.java, null),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ReflectionHelpers.ClassParameter.from(IBinder::class.java, null),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
        )

    private fun attachPendingResult(
        receiver: BroadcastReceiver,
        pendingResult: BroadcastReceiver.PendingResult,
    ) {
        ReflectionHelpers.setField(receiver, "mPendingResult", pendingResult)
    }

    private fun isPendingResultFinished(pendingResult: BroadcastReceiver.PendingResult): Boolean =
        Shadow.extract<ShadowBroadcastPendingResult>(pendingResult).future.isDone

    private class RecordingLogger : AppLogger {
        val infoEvents = CopyOnWriteArrayList<LogEvent>()
        val warnEvents = CopyOnWriteArrayList<LogEvent>()
        val errorEvents = CopyOnWriteArrayList<LogEvent>()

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

        override fun info(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) {
            infoEvents += event
        }

        override fun warn(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) {
            warnEvents += event
        }

        override fun error(
            tag: String,
            event: LogEvent,
            throwable: Throwable?,
            attributes: Map<String, LogAttributeValue>,
        ) {
            errorEvents += event
        }
    }

    private data class RecordedMmsCall(
        val mmsUri: Uri?,
        val sender: String?,
        val senderDisplayName: String?,
        val subject: String?,
        val retryableDownloadPending: Boolean,
        val subId: Int,
        val threadId: Long?,
        val otpMetadata: OtpNotificationMetadata,
        val isScamFlagged: Boolean,
        val routingOptions: IncomingNotificationRoutingOptions,
    )

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val smsCalls = AtomicInteger(0)
        val mmsCalls = CopyOnWriteArrayList<RecordedMmsCall>()

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            smsCalls.incrementAndGet()
        }

        override suspend fun notifyIncomingSmsSuspend(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
            smartRepliesEnabled: Boolean,
            isScamFlagged: Boolean,
            routingOptions: IncomingNotificationRoutingOptions,
        ) {
            smsCalls.incrementAndGet()
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            mmsCalls +=
                RecordedMmsCall(
                    mmsUri = mmsUri,
                    sender = sender,
                    senderDisplayName = null,
                    subject = subject,
                    retryableDownloadPending = retryableDownloadPending,
                    subId = subId,
                    threadId = threadId,
                    otpMetadata = OtpNotificationMetadata(),
                    isScamFlagged = false,
                    routingOptions = IncomingNotificationRoutingOptions(),
                )
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
            senderDisplayName: String?,
            category: SmsCategory?,
            otpMetadata: OtpNotificationMetadata,
            isScamFlagged: Boolean,
            routingOptions: IncomingNotificationRoutingOptions,
        ) {
            mmsCalls +=
                RecordedMmsCall(
                    mmsUri = mmsUri,
                    sender = sender,
                    senderDisplayName = senderDisplayName,
                    subject = subject,
                    retryableDownloadPending = retryableDownloadPending,
                    subId = subId,
                    threadId = threadId,
                    otpMetadata = otpMetadata,
                    isScamFlagged = isScamFlagged,
                    routingOptions = routingOptions,
                )
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    private class RecordingInboxSorter : BackgroundInboxSorter {
        val refreshCalls = AtomicInteger(0)
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() {
            refreshCalls.incrementAndGet()
        }
    }

    private class RecordingSuspendMmsCoordinator : MmsTransportCoordinator {
        val onPendingIntentResultSyncCalls = AtomicInteger(0)
        val onPendingIntentResultSuspendCalls = AtomicInteger(0)
        val handleInboundWapPushSyncCalls = AtomicInteger(0)
        val handleInboundWapPushSuspendCalls = AtomicInteger(0)

        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult = error("unused")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("unused")

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome {
            handleInboundWapPushSyncCalls.incrementAndGet()
            return InboundWapPushOutcome.DownloadStarted("tx-sync", 1L, Uri.EMPTY, "slot-1")
        }

        override suspend fun handleInboundWapPushSuspend(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome {
            handleInboundWapPushSuspendCalls.incrementAndGet()
            return InboundWapPushOutcome.DownloadStarted("tx-suspend", 1L, Uri.EMPTY, "slot-1")
        }

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("unused")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) {
            onPendingIntentResultSyncCalls.incrementAndGet()
        }

        override suspend fun onPendingIntentResultSuspend(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
            transferMetadata: MmsTransferMetadata?,
        ) {
            onPendingIntentResultSuspendCalls.incrementAndGet()
        }
    }

    class ControlledSmsProvider : ContentProvider() {
        val insertAttempts = AtomicInteger(0)
        val nullInsertResponsesRemaining = AtomicInteger(0)

        @Volatile
        var throwOnInsert: Throwable? = null

        fun reset() {
            insertAttempts.set(0)
            nullInsertResponsesRemaining.set(0)
            throwOnInsert = null
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(arrayOf(BaseColumns._ID))

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? {
            val attempt = insertAttempts.incrementAndGet()
            throwOnInsert?.let { throw it }
            if (nullInsertResponsesRemaining.getAndDecrement() > 0) {
                return null
            }
            return ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, attempt.toLong())
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1
    }

    class ControlledMmsProvider : ContentProvider() {
        val insertedAddrRows = CopyOnWriteArrayList<ContentValues>()
        val insertedPartRows = CopyOnWriteArrayList<ContentValues>()

        @Volatile
        var lastUpdatedValues: ContentValues? = null

        fun reset() {
            insertedAddrRows.clear()
            insertedPartRows.clear()
            lastUpdatedValues = null
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cursor = MatrixCursor(arrayOf(BaseColumns._ID))
            val path = uri.path.orEmpty()
            val singleRowId =
                if (!path.endsWith("/addr") && !path.endsWith("/part")) {
                    runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
                } else {
                    null
                }
            if (singleRowId != null) {
                cursor.addRow(arrayOf(singleRowId))
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? {
            val copy = values?.let { ContentValues(it) } ?: ContentValues()
            when {
                uri.toString().endsWith("/addr") -> insertedAddrRows += copy
                uri.toString().endsWith("/part") -> insertedPartRows += copy
            }
            return ContentUris.withAppendedId(uri, (insertedAddrRows.size + insertedPartRows.size).toLong())
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            lastUpdatedValues = values?.let { ContentValues(it) }
            return 1
        }
    }

    class ControlledThreadsProvider : ContentProvider() {
        @Volatile
        var threadIdToReturn: Long = 303L

        @Volatile
        var lastQueriedRecipients: List<String> = emptyList()

        fun reset() {
            threadIdToReturn = 303L
            lastQueriedRecipients = emptyList()
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            lastQueriedRecipients = uri.getQueryParameters("recipient")
            return MatrixCursor(arrayOf(BaseColumns._ID)).apply {
                addRow(arrayOf<Any>(threadIdToReturn))
            }
        }

        override fun getType(uri: Uri): String = "vnd.android-dir/mms-sms"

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

    class CountingContactsProvider : ContentProvider() {
        val totalQueries = AtomicInteger(0)

        fun reset() {
            totalQueries.set(0)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            totalQueries.incrementAndGet()
            return MatrixCursor(arrayOf(BaseColumns._ID))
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
        ): Int = 0
    }

    companion object {
        // Valid 3GPP GSM SMS-DELIVER PDU: sender "+15551234567", body "Hello"
        private val TEST_GSM_PDU =
            byteArrayOf(
                0x00,
                0x04,
                0x0B,
                0x91.toByte(),
                0x51,
                0x55,
                0x21,
                0x43,
                0x65,
                0xF7.toByte(),
                0x00,
                0x00,
                0x52,
                0x30,
                0x51,
                0x21,
                0x00,
                0x00,
                0x00,
                0x05,
                0xC8.toByte(),
                0x32,
                0x9B.toByte(),
                0xFD.toByte(),
                0x06,
            )
    }
}
