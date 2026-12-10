package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.database.JournalEntryStatus
import com.mysmsapp.privatesms.core.database.JournalTransport
import com.mysmsapp.privatesms.core.database.MmsDownloadState
import com.mysmsapp.privatesms.core.database.OutboundDeliveryState
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationPoster
import com.mysmsapp.privatesms.core.telephony.manifest.HeadlessSmsSendService
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliverReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.WapPushDeliverReceiver
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class EncryptedPduJournalAndSyncTest {

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var smsProvider: InMemorySmsContentProvider
    private lateinit var mmsProvider: InMemoryMmsContentProvider
    private lateinit var notificationPoster: AndroidSmsNotificationPoster
    private lateinit var workScheduler: WorkManagerSchedulerGateway
    private lateinit var tempDir: File
    private lateinit var dataStoreScope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("pdu_journal_test").toFile()
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        smsProvider = Robolectric.setupContentProvider(InMemorySmsContentProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(InMemoryMmsContentProvider::class.java, "mms")

        database = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        val wmConfig = Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.DEBUG)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, wmConfig)

        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        org.robolectric.shadows.ShadowSubscriptionManager.setDefaultSmsSubscriptionId(1)
        notificationPoster = AndroidSmsNotificationPoster(context = context)
        workScheduler = WorkManagerSchedulerGateway(context)
    }

    @After
    fun tearDown() {
        database.close()
        dataStoreScope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun `SmsDeliverReceiver retains journaled PDUs on TelephonyProvider failure during cold start and flushes on recovery`() = runBlocking {
        // Onboarding is still Loading / Incomplete on cold start, while ROLE_SMS is held
        val coldOnboardingStore = ControllableOnboardingStateStore(
            initialState = OnboardingCompletionState.Loading,
        )
        val roleController = ControllableSmsRoleController(roleHeld = true)
        val accessGuard = TelephonyAccessGuard(coldOnboardingStore, roleController)

        assertFalse(accessGuard.canAccessTelephonyProvider())
        assertTrue(accessGuard.canAcceptInboundCarrierCustody())

        val realProviderGateway = ContentResolverTelephonyProviderGateway(context)
        val faultInjectingGateway = FaultInjectingTelephonyProviderGateway(realProviderGateway).apply {
            failSmsInboxMode = FaultMode.THROW_EXCEPTION
        }
        val mmsGateway = AndroidSmsManagerMmsDownloadGateway(context)

        val coordinator = InboundPduCoordinator(
            journalDao = database.inboundPduJournalDao(),
            threadSummaryDao = database.threadSummaryDao(),
            providerGateway = faultInjectingGateway,
            mmsDownloadGateway = mmsGateway,
            notificationPoster = notificationPoster,
            workScheduler = workScheduler,
            clockEpochMillis = { 1_765_100_000_000L },
        )

        val receiver = SmsDeliverReceiver().apply {
            this.accessGuardOverride = accessGuard
            this.inboundPduCoordinatorOverride = coordinator
            this.dispatcherOverride = Dispatchers.Unconfined
        }

        val pduBytes = PduBlobCodec.build3gppDeliverPdu(
            senderAddress = "VM-HDFCBK-T",
            body = "UPI debit Rs. 2,800.00 to Indane Gas. Ref 634019283712.",
            timestampEpochMillis = 1_765_099_995_000L,
        )
        val deliverIntent = Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
            putExtra("pdus", arrayOf<Any>(pduBytes))
            putExtra("format", "3gpp")
            putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
        }

        // 1. Broadcast arrives during simulated TelephonyProvider database lock failure
        receiver.onReceive(context, deliverIntent)
        receiver.lastAsyncJob?.join()

        val pendingEntries = database.inboundPduJournalDao().getPendingEntries()
        assertEquals(1, pendingEntries.size)
        val retainedEntry = pendingEntries.single()
        assertEquals(JournalTransport.SMS, retainedEntry.transport)
        assertEquals(JournalEntryStatus.PENDING, retainedEntry.status)
        assertNotNull("Raw PDU bytes must remain durable in journal on failure", retainedEntry.rawPduBlob)
        assertEquals(1, retainedEntry.attemptCount)
        assertEquals("IllegalStateException", retainedEntry.lastErrorType)
        assertEquals(0, smsProvider.insertedInboxRows.size)

        // Verify InboundJournalFlushWorker was enqueued with NetworkType.NOT_REQUIRED (safe for offline flavor)
        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(InboundJournalFlushWorker.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, workInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, workInfos.single().state)
        assertEquals(NetworkType.NOT_REQUIRED, workInfos.single().constraints.requiredNetworkType)

        // 2. Also verify null URI return retains pending state and increments attempt count
        faultInjectingGateway.failSmsInboxMode = FaultMode.RETURN_NULL
        val nullRetryWorker = buildFlushWorker(coordinator, accessGuard)
        assertEquals(ListenableWorker.Result.retry(), nullRetryWorker.doWork())
        val afterNullRetry = database.inboundPduJournalDao().getById(retainedEntry.journalId)!!
        assertEquals(JournalEntryStatus.PENDING, afterNullRetry.status)
        assertNotNull(afterNullRetry.rawPduBlob)
        assertEquals(2, afterNullRetry.attemptCount)
        assertEquals("NullSmsProviderUri", afterNullRetry.lastErrorType)

        // 3. Recover TelephonyProvider and run InboundJournalFlushWorker
        faultInjectingGateway.failSmsInboxMode = FaultMode.NONE
        val recoveryWorker = buildFlushWorker(coordinator, accessGuard)
        assertEquals(ListenableWorker.Result.success(), recoveryWorker.doWork())

        // Provider row written cleanly
        assertEquals(1, smsProvider.insertedInboxRows.size)
        val inboxValues = smsProvider.insertedInboxRows.single()
        assertEquals("VM-HDFCBK-T", inboxValues.getAsString(Telephony.Sms.ADDRESS))
        assertEquals(
            "UPI debit Rs. 2,800.00 to Indane Gas. Ref 634019283712.",
            inboxValues.getAsString(Telephony.Sms.BODY),
        )
        assertEquals(1, inboxValues.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID))

        // Journal row marked COMMITTED and raw_pdu_blob immediately purged to NULL
        val committedEntry = database.inboundPduJournalDao().getById(retainedEntry.journalId)!!
        assertEquals(JournalEntryStatus.COMMITTED, committedEntry.status)
        assertNotNull(committedEntry.providerUri)
        assertNull("raw_pdu_blob must be purged immediately after commit", committedEntry.rawPduBlob)
        assertEquals(0, database.inboundPduJournalDao().getPendingEntries().size)

        // Thread summary classified with TRAI -T badge and TRANSACTIONS category
        val threads = database.threadSummaryDao().getAllSnapshot()
        assertEquals(1, threads.size)
        val summary = threads.single()
        assertEquals("VM-HDFCBK-T", summary.displayTitle)
        assertEquals("TRANSACTIONS", summary.category)
        assertEquals("T", summary.traiSuffix)
        assertTrue(summary.labelsCsv.contains("Banking"))
        assertEquals(1, summary.subscriptionId)

        // Notification posted on messages_transactions channel
        val nm = context.getSystemService(NotificationManager::class.java)
        val shadowNm = Shadows.shadowOf(nm)
        assertTrue(
            shadowNm.allNotifications.any { it.channelId == "messages_transactions" },
        )
    }

    @Test
    fun `WapPushDeliverReceiver journals NotificationInd while offline and MmsDownloadWorker completes SmsManager retrieval on retry`() = runBlocking {
        val onboardingStore = ControllableOnboardingStateStore(OnboardingCompletionState.Completed)
        val roleController = ControllableSmsRoleController(roleHeld = true)
        val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)

        val providerGateway = ContentResolverTelephonyProviderGateway(context)
        val mmsDownloadGateway = AndroidSmsManagerMmsDownloadGateway(context).apply {
            mobileDataAvailableProvider = { false } // Simulate offline device during WAP_PUSH_DELIVER
        }

        val coordinator = InboundPduCoordinator(
            journalDao = database.inboundPduJournalDao(),
            threadSummaryDao = database.threadSummaryDao(),
            providerGateway = providerGateway,
            mmsDownloadGateway = mmsDownloadGateway,
            notificationPoster = notificationPoster,
            workScheduler = workScheduler,
            clockEpochMillis = { 1_765_200_123_456L },
        )

        val wapReceiver = WapPushDeliverReceiver().apply {
            this.accessGuardOverride = accessGuard
            this.inboundPduCoordinatorOverride = coordinator
            this.dispatcherOverride = Dispatchers.Unconfined
        }

        val wapPushPdu = WapPushNotificationParser.encodeNotificationInd(
            transactionId = "tx-rohan-mms-01",
            contentLocation = "http://mms.carrier.example/retrieve/tx-rohan-mms-01",
            fromAddress = "Rohan Verma",
            messageSizeBytes = 655_360L, // 640 KB
            subject = "Weekend Trip Photo",
        )
        val wapIntent = Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
            type = "application/vnd.wap.mms-message"
            putExtra("data", wapPushPdu)
            putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
        }

        // 1. Receive WAP_PUSH_DELIVER while offline
        wapReceiver.onReceive(context, wapIntent)
        wapReceiver.lastAsyncJob?.join()

        // Journal committed to Telephony.Mms and raw WAP Push bytes purged immediately
        assertEquals(0, database.inboundPduJournalDao().getPendingEntries().size)
        val journalEntry = database.inboundPduJournalDao().getById(1L)!!
        assertEquals(JournalTransport.MMS_WAP_PUSH, journalEntry.transport)
        assertEquals(JournalEntryStatus.COMMITTED, journalEntry.status)
        assertNull("WAP Push raw_pdu_blob must be purged after Telephony.Mms insert", journalEntry.rawPduBlob)

        // Telephony.Mms NotificationInd persisted with epoch-second timestamp via MmsTimestampMapper
        assertEquals(1, mmsProvider.mmsRows.size)
        val mmsId = mmsProvider.mmsRows.keys.single()
        val storedMms = mmsProvider.mmsRows.getValue(mmsId)
        assertEquals(1_765_200_123L, storedMms.getAsLong(Telephony.Mms.DATE))
        assertEquals(
            WapPushNotificationParser.MESSAGE_TYPE_NOTIFICATION_IND,
            storedMms.getAsInteger(Telephony.Mms.MESSAGE_TYPE),
        )
        assertEquals("Rohan Verma", mmsProvider.addressRows[mmsId]?.firstOrNull()?.getAsString(Telephony.Mms.Addr.ADDRESS))

        // ThreadSummary shows FAILED MMS state with Retry MMS metadata
        val pendingSummary = database.threadSummaryDao().getByPendingMmsId(mmsId)
        assertNotNull(pendingSummary)
        assertEquals("Rohan Verma", pendingSummary!!.displayTitle)
        assertEquals(MmsDownloadState.FAILED, pendingSummary.mmsDownloadState)
        assertEquals(655_360L, pendingSummary.pendingMmsSizeBytes)
        assertTrue(pendingSummary.snippet.contains("640 KB"))

        // Failure notification posted on failed_messages channel & MmsDownloadWorker scheduled
        val nm = context.getSystemService(NotificationManager::class.java)
        assertTrue(Shadows.shadowOf(nm).allNotifications.any { it.channelId == "failed_messages" })

        val mmsWorkInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork("${MmsDownloadWorker.UNIQUE_WORK_PREFIX}$mmsId")
            .get()
        assertEquals(1, mmsWorkInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, mmsWorkInfos.single().state)

        // 2. Restore mobile data and run MmsDownloadWorker (invoking SmsManager.downloadMultimediaMessage)
        mmsDownloadGateway.mobileDataAvailableProvider = { true }
        mmsDownloadGateway.stagedPayloadInterceptor = { interceptedId, _ ->
            MmsDownloadOutcome.Success(
                retrievedEpochMillis = 1_765_200_500_000L,
                subject = "Weekend Trip Photo",
                parts = listOf(
                    DownloadedMmsPart(
                        contentType = "text/plain",
                        textBody = "Downloaded MMS photo caption ($interceptedId)",
                    ),
                    DownloadedMmsPart(
                        contentType = "image/jpeg",
                        binaryData = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
                        fileName = "trip.jpg",
                    ),
                ),
            )
        }

        val mmsWorker = buildMmsDownloadWorker(
            mmsId = mmsId,
            contentLocation = "http://mms.carrier.example/retrieve/tx-rohan-mms-01",
            subscriptionId = 1,
            coordinator = coordinator,
            guard = accessGuard,
        )
        assertEquals(ListenableWorker.Result.success(), mmsWorker.doWork())

        // Telephony.Mms upgraded to RETRIEVE_CONF (0x84) and parts written to MmsUris.partUriForMessage
        val upgradedMms = mmsProvider.mmsRows.getValue(mmsId)
        assertEquals(
            WapPushNotificationParser.MESSAGE_TYPE_RETRIEVE_CONF,
            upgradedMms.getAsInteger(Telephony.Mms.MESSAGE_TYPE),
        )
        assertEquals(2, mmsProvider.partRows[mmsId]?.size)
        assertEquals(4, mmsProvider.partFiles[mmsId]?.values?.firstOrNull()?.length()?.toInt())

        // ThreadSummary updated to COMPLETED with no pending MMS ID
        val completedThread = database.threadSummaryDao().getByThreadId(pendingSummary.threadId)!!
        assertEquals(MmsDownloadState.COMPLETED, completedThread.mmsDownloadState)
        assertNull(completedThread.pendingMmsId)
        assertTrue(completedThread.snippet.contains("Downloaded MMS photo caption"))
    }

    @Test
    fun `HeadlessSmsSendService queues ACTION_RESPOND_VIA_MESSAGE sends through outbound_queue and SmsManager`() = runBlocking {
        val onboardingStore = ControllableOnboardingStateStore(OnboardingCompletionState.Completed)
        val roleController = ControllableSmsRoleController(roleHeld = true)
        val accessGuard = TelephonyAccessGuard(onboardingStore, roleController)
        val providerGateway = ContentResolverTelephonyProviderGateway(context)

        val observedStatesAtSendTime = mutableListOf<String>()
        var failNextCarrierSend = false
        val recordingSender = object : OutboundSmsSenderGateway {
            override fun sendTextSms(
                destinationAddress: String,
                messageBody: String,
                subscriptionId: Int,
            ) {
                database.openHelper.readableDatabase
                    .query("SELECT delivery_state FROM outbound_queue ORDER BY queue_id DESC LIMIT 1")
                    .use { cursor ->
                        if (cursor.moveToFirst()) {
                            observedStatesAtSendTime += cursor.getString(0)
                        }
                    }
                if (failNextCarrierSend) {
                    throw IllegalStateException("No cellular service")
                }
                // Also delegate to AndroidOutboundSmsSenderGateway to verify SmsManager invocation
                AndroidOutboundSmsSenderGateway(context).sendTextSms(
                    destinationAddress = destinationAddress,
                    messageBody = messageBody,
                    subscriptionId = subscriptionId,
                )
            }
        }

        val outboundCoordinator = OutboundSmsCoordinator(
            outboundQueueDao = database.outboundQueueDao(),
            threadSummaryDao = database.threadSummaryDao(),
            providerGateway = providerGateway,
            senderGateway = recordingSender,
            notificationPoster = notificationPoster,
            workScheduler = workScheduler,
            clockEpochMillis = { 1_765_300_000_000L },
        )

        val controller = Robolectric.buildService(HeadlessSmsSendService::class.java)
        val service = controller.create().get().apply {
            this.accessGuardOverride = accessGuard
            this.outboundSmsCoordinatorOverride = outboundCoordinator
            this.dispatcherOverride = Dispatchers.Unconfined
        }

        val quickReplyIntent = Intent(
            TelephonyManager.ACTION_RESPOND_VIA_MESSAGE,
            Uri.parse("smsto:+919876543210"),
        ).apply {
            putExtra(Intent.EXTRA_TEXT, "On my way in 5 minutes")
            putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 2)
        }

        service.onStartCommand(quickReplyIntent, 0, 1)
        service.lastAsyncJob?.join()

        // Disk state transitioned to SENDING before SmsManager send, then settled in SENT (never DELIVERED)
        assertEquals(listOf(OutboundDeliveryState.SENDING), observedStatesAtSendTime)
        val sentRow = database.outboundQueueDao().getById(1L)!!
        assertEquals("+919876543210", sentRow.destinationAddress)
        assertEquals("On my way in 5 minutes", sentRow.messageBody)
        assertEquals(2, sentRow.subscriptionId)
        assertEquals(HeadlessSmsSendService.SOURCE_RESPOND_VIA_MESSAGE, sentRow.sourceAction)
        assertEquals(OutboundDeliveryState.SENT, sentRow.deliveryState)
        assertNotNull(sentRow.providerUri)

        assertEquals(1, smsProvider.insertedSentRows.size)
        val thread = database.threadSummaryDao().getAllSnapshot().single()
        assertEquals("You: On my way in 5 minutes", thread.snippet)

        // Verify transient carrier failure queues OutboundQueueFlushWorker and recovers cleanly
        failNextCarrierSend = true
        val secondIntent = Intent(
            TelephonyManager.ACTION_RESPOND_VIA_MESSAGE,
            Uri.parse("smsto:+919811122233"),
        ).apply {
            putExtra("sms_body", "Call you right back")
        }
        service.onStartCommand(secondIntent, 0, 2)
        service.lastAsyncJob?.join()

        val failedRow = database.outboundQueueDao().getById(2L)!!
        assertEquals(OutboundDeliveryState.FAILED, failedRow.deliveryState)

        failNextCarrierSend = false
        val outboundFlushWorker = buildOutboundFlushWorker(outboundCoordinator, accessGuard)
        assertEquals(ListenableWorker.Result.success(), outboundFlushWorker.doWork())
        assertEquals(OutboundDeliveryState.SENT, database.outboundQueueDao().getById(2L)!!.deliveryState)
    }

    @Test
    fun `ContentObserver reconciles Telephony Sms and Mms after onboarding completes and pauses immediately on role loss`() = runBlocking {
        // Seed Telephony.Sms and Telephony.Mms rows before onboarding finishes
        smsProvider.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, 101L)
                put(Telephony.Sms.ADDRESS, "JD-IRCTC-G")
                put(
                    Telephony.Sms.BODY,
                    "PNR 4521890312 confirmed for Train 12952 Mumbai Rajdhani.",
                )
                put(Telephony.Sms.DATE, 1_765_400_000_000L)
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                put(Telephony.Sms.SUBSCRIPTION_ID, 1)
            },
        )
        smsProvider.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, 102L)
                put(Telephony.Sms.ADDRESS, "AD-SBIINB-T")
                put(
                    Telephony.Sms.BODY,
                    "Your OTP for SBI NetBanking login is 482910. Do not share this code.",
                )
                put(Telephony.Sms.DATE, 1_765_400_060_000L)
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                put(Telephony.Sms.SUBSCRIPTION_ID, 2)
            },
        )
        val seededMmsUri = mmsProvider.insert(
            Telephony.Mms.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Mms.THREAD_ID, 103L)
                put(Telephony.Mms.DATE, 1_765_400_120L) // epoch seconds
                put(Telephony.Mms.READ, 0)
                put(Telephony.Mms.MESSAGE_TYPE, WapPushNotificationParser.MESSAGE_TYPE_NOTIFICATION_IND)
                put(Telephony.Mms.CONTENT_LOCATION, "http://mms.local/103")
                put(Telephony.Mms.MESSAGE_SIZE, 655_360L)
                put(Telephony.Mms.SUBSCRIPTION_ID, 1)
            },
        )
        val seededMmsId = ContentUris.parseId(seededMmsUri)
        mmsProvider.insert(
            MmsUris.addrUriForMessage(seededMmsId),
            ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, seededMmsId)
                put(Telephony.Mms.Addr.ADDRESS, "Rohan Verma")
                put(Telephony.Mms.Addr.TYPE, ContentResolverTelephonyProviderGateway.PDU_HEADER_FROM)
            },
        )

        val backingDataStore = PreferenceDataStoreFactory.create(
            scope = dataStoreScope,
            produceFile = { File(tempDir, "sync_onboarding.preferences_pb") },
        )
        val onboardingStore = DataStoreOnboardingStateStore(
            dataStore = backingDataStore,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val roleController = ControllableSmsRoleController(roleHeld = true)

        val syncManager = AndroidTelephonyThreadSyncManager(
            context = context,
            onboardingStateStore = onboardingStore,
            smsRoleController = roleController,
            threadSummaryDao = database.threadSummaryDao(),
            ioDispatcher = Dispatchers.Unconfined,
            clockEpochMillis = { 1_765_400_200_000L },
        )

        // Before onboarding completes: observer must NOT be active and thread_summaries stays empty
        assertEquals(OnboardingCompletionState.Incomplete, onboardingStore.completionState.value)
        assertFalse(syncManager.isObserverActive.value)
        assertEquals(0, syncManager.reconcileNow())
        assertTrue(database.threadSummaryDao().getAllSnapshot().isEmpty())

        // Complete onboarding: observer activates and reconciles SMS + MMS threads
        onboardingStore.markOnboardingCompleted()
        syncManager.awaitActiveReconcile()
        assertTrue(syncManager.isObserverActive.value)

        val syncedThreads = database.threadSummaryDao().getAllSnapshot()
        assertEquals(3, syncedThreads.size)

        val irctc = syncedThreads.first { it.threadId == 101L }
        assertEquals("G", irctc.traiSuffix)
        assertTrue(irctc.labelsCsv.contains("Travel"))

        val sbiOtp = syncedThreads.first { it.threadId == 102L }
        assertTrue(sbiOtp.isOtp)
        assertEquals(1, sbiOtp.unreadCount)

        val rohanMms = syncedThreads.first { it.threadId == 103L }
        assertEquals("MMS", rohanMms.transport)
        assertEquals(MmsDownloadState.PENDING, rohanMms.mmsDownloadState)
        assertEquals(seededMmsId, rohanMms.pendingMmsId)

        // Live ContentObserver notification reconciles newly inserted SMS automatically
        smsProvider.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, 104L)
                put(Telephony.Sms.ADDRESS, "+919900112233")
                put(Telephony.Sms.BODY, "Dinner at 8 PM?")
                put(Telephony.Sms.DATE, 1_765_400_300_000L)
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            },
        )
        context.contentResolver.notifyChange(Telephony.Sms.CONTENT_URI, null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        syncManager.awaitActiveReconcile()

        assertEquals(4, database.threadSummaryDao().getAllSnapshot().size)

        // Constraint 5: Losing ROLE_SMS pauses and unregisters ContentObserver IMMEDIATELY
        roleController.roleHeld = false
        context.contentResolver.notifyChange(Telephony.Sms.CONTENT_URI, null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse("ContentObserver must unregister immediately when ROLE_SMS is lost", syncManager.isObserverActive.value)

        // Further provider changes while ROLE_SMS is lost must NOT be synchronized
        smsProvider.insert(
            Telephony.Sms.Inbox.CONTENT_URI,
            ContentValues().apply {
                put(Telephony.Sms.THREAD_ID, 105L)
                put(Telephony.Sms.ADDRESS, "+919988776655")
                put(Telephony.Sms.BODY, "Should not sync while role lost")
                put(Telephony.Sms.DATE, 1_765_400_400_000L)
            },
        )
        context.contentResolver.notifyChange(Telephony.Sms.CONTENT_URI, null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, syncManager.reconcileNow())
        assertEquals(4, database.threadSummaryDao().getAllSnapshot().size)
    }

    private fun buildFlushWorker(
        coordinator: InboundPduCoordinator,
        guard: TelephonyAccessGuard,
    ): InboundJournalFlushWorker {
        return TestListenableWorkerBuilder<InboundJournalFlushWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker {
                        return InboundJournalFlushWorker(
                            appContext = appContext,
                            workerParams = workerParameters,
                            coordinatorOverride = coordinator,
                            guardOverride = guard,
                        )
                    }
                },
            )
            .build()
    }

    private fun buildMmsDownloadWorker(
        mmsId: Long,
        contentLocation: String,
        subscriptionId: Int,
        coordinator: InboundPduCoordinator,
        guard: TelephonyAccessGuard,
    ): MmsDownloadWorker {
        return TestListenableWorkerBuilder<MmsDownloadWorker>(context)
            .setInputData(
                workDataOf(
                    MmsDownloadWorker.KEY_MMS_ID to mmsId,
                    MmsDownloadWorker.KEY_CONTENT_LOCATION to contentLocation,
                    MmsDownloadWorker.KEY_SUBSCRIPTION_ID to subscriptionId,
                ),
            )
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker {
                        return MmsDownloadWorker(
                            appContext = appContext,
                            workerParams = workerParameters,
                            coordinatorOverride = coordinator,
                            guardOverride = guard,
                        )
                    }
                },
            )
            .build()
    }

    private fun buildOutboundFlushWorker(
        coordinator: OutboundSmsCoordinator,
        guard: TelephonyAccessGuard,
    ): OutboundQueueFlushWorker {
        return TestListenableWorkerBuilder<OutboundQueueFlushWorker>(context)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker {
                        return OutboundQueueFlushWorker(
                            appContext = appContext,
                            workerParams = workerParameters,
                            coordinatorOverride = coordinator,
                            guardOverride = guard,
                        )
                    }
                },
            )
            .build()
    }

    private enum class FaultMode {
        NONE,
        RETURN_NULL,
        THROW_EXCEPTION,
    }

    private class FaultInjectingTelephonyProviderGateway(
        private val delegate: InboundTelephonyProviderGateway,
    ) : InboundTelephonyProviderGateway by delegate {
        var failSmsInboxMode: FaultMode = FaultMode.NONE

        override fun insertSmsInbox(
            senderAddress: String,
            body: String,
            receivedEpochMillis: Long,
            sentEpochMillis: Long,
            subscriptionId: Int,
        ): Uri? {
            return when (failSmsInboxMode) {
                FaultMode.NONE -> delegate.insertSmsInbox(
                    senderAddress = senderAddress,
                    body = body,
                    receivedEpochMillis = receivedEpochMillis,
                    sentEpochMillis = sentEpochMillis,
                    subscriptionId = subscriptionId,
                )
                FaultMode.RETURN_NULL -> null
                FaultMode.THROW_EXCEPTION -> throw IllegalStateException("Simulated SQLiteDatabaseLockedException")
            }
        }
    }

    private class ControllableOnboardingStateStore(
        initialState: OnboardingCompletionState,
    ) : OnboardingStateStore {
        private val stateFlow = MutableStateFlow(initialState)
        private val boolFlow = MutableStateFlow(initialState == OnboardingCompletionState.Completed)

        override val completionState: StateFlow<OnboardingCompletionState> = stateFlow
        override val isOnboardingCompleted: StateFlow<Boolean> = boolFlow

        override fun isOnboardingCompletedSync(): Boolean =
            stateFlow.value == OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() {
            boolFlow.value = true
            stateFlow.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            boolFlow.value = false
            stateFlow.value = OnboardingCompletionState.Incomplete
        }
    }

    private class ControllableSmsRoleController(
        var roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        override fun isSmsRoleAvailable(): Boolean = true
        override fun isSmsRoleHeld(): Boolean = roleHeld
        override fun isNotificationsPermissionGranted(): Boolean = true
        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_REQUEST_ROLE_SMS")
        override fun createAppInfoSettingsIntent(): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }

    class InMemorySmsContentProvider : ContentProvider() {
        private var nextId = 1L
        val allRows = LinkedHashMap<Long, ContentValues>()
        val insertedInboxRows = mutableListOf<ContentValues>()
        val insertedSentRows = mutableListOf<ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextId++
            val copy = ContentValues(values ?: ContentValues()).apply {
                put(BaseColumns._ID, id)
                if (!containsKey(Telephony.Sms.THREAD_ID)) {
                    val sender = getAsString(Telephony.Sms.ADDRESS).orEmpty()
                    put(
                        Telephony.Sms.THREAD_ID,
                        ThreadClassificationHelper.fallbackThreadIdForSender(sender),
                    )
                }
            }
            allRows[id] = copy
            val path = uri.path.orEmpty()
            if (path.contains("inbox") || copy.getAsInteger(Telephony.Sms.TYPE) == Telephony.Sms.MESSAGE_TYPE_INBOX) {
                insertedInboxRows += ContentValues(copy)
            } else if (path.contains("sent") || copy.getAsInteger(Telephony.Sms.TYPE) == Telephony.Sms.MESSAGE_TYPE_SENT) {
                insertedSentRows += ContentValues(copy)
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
            val cols = projection ?: arrayOf(
                BaseColumns._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
            val cursor = MatrixCursor(cols)
            val lastSeg = uri.lastPathSegment?.toLongOrNull()
            val targetRows = if (lastSeg != null) {
                listOfNotNull(allRows[lastSeg])
            } else {
                allRows.values.toList()
            }
            for (row in targetRows) {
                cursor.addRow(cols.map { col -> row.get(col) }.toTypedArray())
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    class InMemoryMmsContentProvider : ContentProvider() {
        private var nextMmsId = 1L
        private var nextPartId = 1L
        val mmsRows = LinkedHashMap<Long, ContentValues>()
        val addressRows = LinkedHashMap<Long, MutableList<ContentValues>>()
        val partRows = LinkedHashMap<Long, MutableList<ContentValues>>()
        val partFiles = LinkedHashMap<Long, LinkedHashMap<Long, File>>()

        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val segments = uri.pathSegments
            val copy = ContentValues(values ?: ContentValues())
            return when {
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    addressRows.getOrPut(mmsId) { mutableListOf() }.add(copy)
                    // Backfill deterministic thread_id on parent MMS row if absent
                    val parent = mmsRows[mmsId]
                    val addr = copy.getAsString(Telephony.Mms.Addr.ADDRESS).orEmpty()
                    if (parent != null && !parent.containsKey(Telephony.Mms.THREAD_ID) && addr.isNotBlank()) {
                        parent.put(
                            Telephony.Mms.THREAD_ID,
                            ThreadClassificationHelper.fallbackThreadIdForSender(addr),
                        )
                    }
                    Uri.withAppendedPath(uri, "1")
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    val partId = nextPartId++
                    copy.put(BaseColumns._ID, partId)
                    partRows.getOrPut(mmsId) { mutableListOf() }.add(copy)
                    Uri.parse("content://mms/$mmsId/part/$partId")
                }
                else -> {
                    val mmsId = nextMmsId++
                    copy.put(BaseColumns._ID, mmsId)
                    mmsRows[mmsId] = copy
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
                }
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

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            val segments = uri.pathSegments
            if (segments.size >= 3 && segments[1] == "part") {
                val mmsId = segments[0].toLongOrNull() ?: return null
                val partId = segments[2].toLongOrNull() ?: return null
                val file = partFiles
                    .getOrPut(mmsId) { LinkedHashMap() }
                    .getOrPut(partId) {
                        Files.createTempFile("mms_part_${mmsId}_$partId", ".bin").toFile().apply {
                            deleteOnExit()
                        }
                    }
                return ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_TRUNCATE or
                        ParcelFileDescriptor.MODE_READ_WRITE,
                )
            }
            return super.openFile(uri, mode)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            return when {
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    val cols = projection ?: arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE)
                    val cursor = MatrixCursor(cols)
                    for (row in addressRows[mmsId].orEmpty()) {
                        cursor.addRow(cols.map { col -> row.get(col) }.toTypedArray())
                    }
                    cursor
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    val cols = projection ?: arrayOf(Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT)
                    val cursor = MatrixCursor(cols)
                    for (row in partRows[mmsId].orEmpty()) {
                        cursor.addRow(cols.map { col -> row.get(col) }.toTypedArray())
                    }
                    cursor
                }
                else -> {
                    val cols = projection ?: arrayOf(
                        BaseColumns._ID,
                        Telephony.Mms.THREAD_ID,
                        Telephony.Mms.DATE,
                        Telephony.Mms.DATE_SENT,
                        Telephony.Mms.READ,
                        Telephony.Mms.MESSAGE_TYPE,
                        Telephony.Mms.CONTENT_LOCATION,
                        Telephony.Mms.MESSAGE_SIZE,
                        Telephony.Mms.SUBJECT,
                        Telephony.Mms.SUBSCRIPTION_ID,
                    )
                    val cursor = MatrixCursor(cols)
                    val target = if (segments.size == 1) {
                        val id = segments[0].toLongOrNull()
                        if (id != null) listOfNotNull(mmsRows[id]) else emptyList()
                    } else {
                        mmsRows.values.toList()
                    }
                    for (row in target) {
                        cursor.addRow(cols.map { col -> row.get(col) }.toTypedArray())
                    }
                    cursor
                }
            }
        }

        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
