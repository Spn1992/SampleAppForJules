package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.telephony.custody.AndroidSmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.InboundSmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.SystemMobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.manifest.HeadlessSmsSendService
import com.mysmsapp.privatesms.core.telephony.manifest.QuickReplySendStatusReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.SmsDeliverReceiver
import com.mysmsapp.privatesms.core.telephony.manifest.WapPushDeliverReceiver
import com.mysmsapp.privatesms.core.telephony.mms.MmsNotificationInd
import com.mysmsapp.privatesms.core.telephony.mms.MmsNotificationIndParser
import com.mysmsapp.privatesms.core.telephony.mms.MmsStagingProvider
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyCustodyReceiversAndServiceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var smsProvider: FakeSmsContentProvider
    private lateinit var mmsProvider: FakeMmsWithAddrAndPartProvider
    private lateinit var defaultPrivacyDb: PrivateSmsDatabase
    private lateinit var defaultPrivacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as Application
        shadowOf(app).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        smsProvider = Robolectric.setupContentProvider(FakeSmsContentProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(FakeMmsWithAddrAndPartProvider::class.java, "mms")
        Robolectric.setupContentProvider(
            MmsStagingProvider::class.java,
            MmsStagingProvider.authorityFor(context),
        )
        Settings.Global.putInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
        Settings.Global.putInt(context.contentResolver, "mobile_data", 1)
        defaultPrivacyDb =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        defaultPrivacyFilter = MessageNotificationPrivacyFilter(defaultPrivacyDb.vaultTrashDao())
    }

    @After
    fun tearDown() {
        defaultPrivacyDb.close()
    }

    @Test
    fun `SmsDeliverReceiver reassembles multipart SMS into content sms inbox during Step 5 and on cold wakeups`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val prefsDir = tempFolder.newFolder("sms_custody_prefs")
            val prefsFile = File(prefsDir, "mysms_onboarding_prefs.preferences_pb")
            val pausedColdDispatcher = StandardTestDispatcher(testScheduler)
            val dsScope = CoroutineScope(SupervisorJob() + pausedColdDispatcher)

            try {
                val dataStore =
                    PreferenceDataStoreFactory.create(
                        scope = dsScope,
                        produceFile = { prefsFile },
                    )
                val realOnboardingStore =
                    DataStoreOnboardingStateStore(
                        dataStore = dataStore,
                        ioDispatcher = pausedColdDispatcher,
                    )
                val roleController = FakeSmsRoleController(roleHeld = true)
                val guard = TelephonyAccessGuard(realOnboardingStore, roleController)
                val notifications = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
                val sorter =
                    DefaultBackgroundInboxSorter(
                        onboardingStateStore = realOnboardingStore,
                        smsRoleController = roleController,
                        accessGuard = guard,
                        inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                        ioDispatcher = testDispatcher,
                        threadLoader = ContentResolverTelephonyInboxThreadLoader(context, guard),
                    )
                val handler =
                    InboundSmsPersistenceHandler(
                        context = context,
                        notificationDispatcher = notifications,
                        backgroundInboxSorter = sorter,
                        notificationPrivacyFilter = defaultPrivacyFilter,
                    )
                val receiver =
                    SmsDeliverReceiver(
                        accessGuardOverride = guard,
                        persistenceHandlerOverride = handler,
                        asyncDispatcher = testDispatcher,
                    )

                // Phase A: Cold wakeup BEFORE DataStore finishes loading (`OnboardingCompletionState.Loading`)
                assertEquals(OnboardingCompletionState.Loading, realOnboardingStore.completionStateSync())
                assertTrue(guard.canAcceptInboundCustody())
                assertFalse(guard.canReadHistoricalTelephony())

                val coldWakeupPdus =
                    SmsDeliverPduTestFactory.buildMultipart3gppSmsDeliverPdus(
                        e164Digits = "919876543210",
                        parts =
                            listOf(
                                "Your OTP is 849201 for Airtel account login. ",
                                "Valid for 10 mins. Do not share this code with anyone.",
                            ),
                        refNumber = 0x21,
                    )
                val coldIntent =
                    Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
                        putExtra("pdus", coldWakeupPdus)
                        putExtra("format", "3gpp")
                        putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 2)
                    }

                receiver.onReceive(context, coldIntent)
                receiver.lastAsyncJob?.join()

                assertEquals("Cold wakeup must persist multipart SMS immediately", 1, smsProvider.inboxRows.size)
                val coldRow = smsProvider.inboxRows.first()
                assertEquals("+919876543210", coldRow.getAsString(Telephony.Sms.ADDRESS))
                assertEquals(
                    "Your OTP is 849201 for Airtel account login. Valid for 10 mins. Do not share this code with anyone.",
                    coldRow.getAsString(Telephony.Sms.BODY),
                )
                assertEquals(2, coldRow.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID).toInt())
                assertTrue("Carrier DATE_SENT must be preserved (> 0)", coldRow.getAsLong(Telephony.Sms.DATE_SENT) > 0L)
                assertEquals(Telephony.Sms.MESSAGE_TYPE_INBOX, coldRow.getAsInteger(Telephony.Sms.TYPE).toInt())

                // Verify notification posted on messages_otp with redacted lock-screen publicVersion
                val notifManager = context.getSystemService(NotificationManager::class.java)!!
                val postedNotif = shadowOf(notifManager).allNotifications.last()
                assertEquals("messages_otp", postedNotif.channelId)
                assertEquals(Notification.VISIBILITY_PRIVATE, postedNotif.visibility)
                val publicText =
                    postedNotif.publicVersion.extras
                        .getCharSequence(Notification.EXTRA_TEXT)
                        ?.toString()
                        .orEmpty()
                assertFalse(publicText.contains("849201"))

                // Phase B: Step 5 of onboarding (`OnboardingCompletionState.Incomplete` after Step 4 ROLE_SMS grant)
                pausedColdDispatcher.scheduler.advanceUntilIdle()
                val resolvedStep5 =
                    realOnboardingStore.completionState.first {
                        it != OnboardingCompletionState.Loading
                    }
                assertEquals(OnboardingCompletionState.Incomplete, resolvedStep5)
                assertTrue(guard.canAcceptInboundCustody())
                assertFalse("History reads must still be blocked during Step 5", guard.canReadHistoricalTelephony())

                val step5Pdus =
                    SmsDeliverPduTestFactory.buildMultipart3gppSmsDeliverPdus(
                        e164Digits = "919811122233",
                        parts =
                            listOf(
                                "HDFC Bank Alert: Rs. 1,450.00 debited via UPI to Metro Mart. ",
                                "Avl Bal Rs. 48,910.00. Ref 6341190021.",
                            ),
                        refNumber = 0x22,
                    )
                val step5Intent =
                    Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
                        putExtra("pdus", step5Pdus)
                        putExtra("format", "3gpp")
                        putExtra(Telephony.Sms.SUBSCRIPTION_ID, 1)
                    }

                receiver.onReceive(context, step5Intent)
                receiver.lastAsyncJob?.join()

                assertEquals("Step 5 incoming multipart SMS must be persisted", 2, smsProvider.inboxRows.size)
                val step5Row = smsProvider.inboxRows[1]
                assertEquals("+919811122233", step5Row.getAsString(Telephony.Sms.ADDRESS))
                assertEquals(
                    "HDFC Bank Alert: Rs. 1,450.00 debited via UPI to Metro Mart. Avl Bal Rs. 48,910.00. Ref 6341190021.",
                    step5Row.getAsString(Telephony.Sms.BODY),
                )
                assertEquals(1, step5Row.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID).toInt())

                // Phase C: Role revoked -> inbound broadcast ignored safely
                roleController.roleHeld = false
                receiver.onReceive(context, step5Intent)
                receiver.lastAsyncJob?.join()
                assertEquals(2, smsProvider.inboxRows.size)
            } finally {
                dsScope.cancel()
            }
        }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `WapPushDeliverReceiver writes NotificationInd metadata with second-scaled timestamps, invokes SmsManager, and stores retryable status when mobile data is off`() =
        runTest {
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val roleController = FakeSmsRoleController(roleHeld = true)
            val store = CompletedTestOnboardingStore()
            val guard = TelephonyAccessGuard(store, roleController)

            val downloadCalls = AtomicInteger(0)
            var capturedLocation: String? = null
            var capturedDestinationUri: Uri? = null
            val recordingTransport =
                object : SmsTransportGateway {
                    private val delegate = AndroidSmsTransportGateway(context)

                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: android.app.PendingIntent?,
                    ) {
                        delegate.sendTextSms(subId, destinationAddress, body, sentIntent)
                    }

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: android.app.PendingIntent?,
                    ) {
                        downloadCalls.incrementAndGet()
                        capturedLocation = contentLocation
                        capturedDestinationUri = destinationContentUri
                        delegate.downloadMultimediaMessage(
                            subId = subId,
                            contentLocation = contentLocation,
                            destinationContentUri = destinationContentUri,
                            downloadedIntent = downloadedIntent,
                        )
                    }
                }

            val mobileDataChecker = SystemMobileDataAvailabilityChecker(context)
            val notifications = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard, testDispatcher),
                    ioDispatcher = testDispatcher,
                    threadLoader = ContentResolverTelephonyInboxThreadLoader(context, guard, testDispatcher),
                )
            val mmsHandler =
                InboundMmsPersistenceHandler(
                    context = context,
                    smsTransportGateway = recordingTransport,
                    mobileDataChecker = mobileDataChecker,
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = context,
                            notificationDispatcher = notifications,
                            backgroundInboxSorter = sorter,
                            notificationPrivacyFilter = defaultPrivacyFilter,
                        ),
                )
            val receiver =
                WapPushDeliverReceiver(
                    accessGuardOverride = guard,
                    persistenceHandlerOverride = mmsHandler,
                    asyncDispatcher = testDispatcher,
                )

            val carrierSentMillis = 1_796_485_320_000L
            val notificationInd =
                MmsNotificationInd(
                    transactionId = "tx-airtel-mms-01",
                    fromAddress = "+919876543210",
                    subject = "Family dinner photo attached",
                    contentLocation = "http://mmsc.airtel.in/mms/retrieve/tx-airtel-mms-01",
                    messageSize = 319_488L,
                    expiryEpochSeconds = 1_796_571_720L,
                    messageId = "<mms-01@airtel.in>",
                    dateSent = EpochMillis(carrierSentMillis),
                )
            val pduBytes = MmsNotificationIndParser.encode(notificationInd)

            // 1. Mobile data ON -> persists NotificationInd with second-scaled timestamps and calls SmsManager
            val telephonyManager = context.getSystemService(TelephonyManager::class.java)!!
            shadowOf(telephonyManager).setDataEnabled(true)
            Settings.Global.putInt(context.contentResolver, "mobile_data", 1)
            val wapIntent =
                Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                    type = WapPushDeliverReceiver.MMS_WAP_PUSH_MIME
                    putExtra("data", pduBytes)
                    putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
                }
            receiver.onReceive(context, wapIntent)
            receiver.lastAsyncJob?.join()

            assertEquals(1, mmsProvider.mmsRows.size)
            val storedMms = mmsProvider.mmsRows.values.first()
            val mmsId = storedMms.getAsLong(BaseColumns._ID)

            // Verify second-scaled DATE and DATE_SENT (< 10_000_000_000L epoch seconds!)
            val rawDate = storedMms.getAsLong(Telephony.Mms.DATE)
            val rawDateSent = storedMms.getAsLong(Telephony.Mms.DATE_SENT)
            assertTrue("Expected second-scaled MMS DATE (< 10B), got $rawDate", rawDate in 1_000_000_000L..9_999_999_999L)
            assertEquals(carrierSentMillis / 1000L, rawDateSent)
            assertEquals(Telephony.Mms.MESSAGE_BOX_INBOX, storedMms.getAsInteger(Telephony.Mms.MESSAGE_BOX).toInt())
            assertEquals("tx-airtel-mms-01", storedMms.getAsString(Telephony.Mms.TRANSACTION_ID))
            assertEquals("http://mmsc.airtel.in/mms/retrieve/tx-airtel-mms-01", storedMms.getAsString(Telephony.Mms.CONTENT_LOCATION))
            assertEquals("Family dinner photo attached", storedMms.getAsString(Telephony.Mms.SUBJECT))
            assertEquals(TelephonyCustodyContract.MMS_STATUS_DOWNLOADING, storedMms.getAsInteger(Telephony.Mms.STATUS).toInt())

            // Verify sender Addr row persisted via MmsUris.addrUriForMessage(mmsId)
            val addrs = mmsProvider.addrRowsByMms[mmsId].orEmpty()
            assertEquals(1, addrs.size)
            assertEquals("+919876543210", addrs.single().getAsString(Telephony.Mms.Addr.ADDRESS))

            // Verify SmsManager.downloadMultimediaMessage was invoked with staging content:// URI
            assertEquals(1, downloadCalls.get())
            assertEquals("http://mmsc.airtel.in/mms/retrieve/tx-airtel-mms-01", capturedLocation)
            assertNotNull(capturedDestinationUri)
            assertEquals("content", capturedDestinationUri!!.scheme)

            // 2. Mobile data OFF -> stores retryable STATUS_TRANSIENT_FAILURE (130) without losing MMS metadata
            Settings.Global.putInt(context.contentResolver, "mobile_data", 0)
            val offlinePduBytes =
                MmsNotificationIndParser.encode(
                    notificationInd.copy(
                        transactionId = "tx-offline-mms-02",
                        contentLocation = "http://mmsc.airtel.in/mms/retrieve/tx-offline-mms-02",
                    ),
                )
            val offlineWapIntent =
                Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                    type = WapPushDeliverReceiver.MMS_WAP_PUSH_MIME
                    putExtra("data", offlinePduBytes)
                    putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 2)
                }
            receiver.onReceive(context, offlineWapIntent)
            receiver.lastAsyncJob?.join()

            assertEquals(2, mmsProvider.mmsRows.size)
            val offlineRow = mmsProvider.mmsRows.values.last()
            assertEquals(
                TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                offlineRow.getAsInteger(Telephony.Mms.STATUS).toInt(),
            )
            assertEquals("tx-offline-mms-02", offlineRow.getAsString(Telephony.Mms.TRANSACTION_ID))
            // SmsManager download count remained 1 while mobile data was unavailable
            assertEquals(1, downloadCalls.get())

            // Verify thread loader surfaces retryable MMS thread alongside first MMS thread
            sorter.startInitialSortIfAuthorized()
            val threads = sorter.threads.value
            assertTrue(threads.any { it.isMms && it.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE })
            assertTrue(threads.all { it.matchesFilter(InboxFilterTab.ALL_MESSAGES) })
        }

    @Test
    fun `HeadlessSmsSendService sends ACTION_RESPOND_VIA_MESSAGE via SmsManager and records Sent or Failed rows`() =
        runTest {
            // Grant ROLE_SMS in Robolectric's RoleManager so default zero-arg service resolution authorizes custody
            val roleManager = context.getSystemService(RoleManager::class.java)!!
            shadowOf(roleManager).addAvailableRole(RoleManager.ROLE_SMS)
            shadowOf(roleManager).addHeldRole(RoleManager.ROLE_SMS)

            // 1. Successful call quick-reply via real SmsManager + HeadlessSmsSendService
            val quickReplyIntent =
                Intent(
                    TelephonyManager.ACTION_RESPOND_VIA_MESSAGE,
                    Uri.parse("smsto:+919876543210"),
                ).apply {
                    putExtra(Intent.EXTRA_TEXT, "In a meeting right now, will call you back shortly.")
                    putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
                }

            val controller = Robolectric.buildService(HeadlessSmsSendService::class.java, quickReplyIntent)
            val service = controller.create().get()
            service.onStartCommand(quickReplyIntent, 0, 1)
            service.lastSendJob?.join()

            val activeSmsManager =
                context
                    .getSystemService(SmsManager::class.java)!!
                    .createForSubscriptionId(1)
            val shadowSmsManager = shadowOf(activeSmsManager)
            val sentParams = shadowSmsManager.lastSentTextMessageParams
            assertNotNull("Expected SmsManager.sendTextMessage to be called", sentParams)
            assertEquals("+919876543210", sentParams.destinationAddress)
            assertEquals("In a meeting right now, will call you back shortly.", sentParams.text)
            assertNotNull("Expected sentIntent attached to dispatched SMS", sentParams.sentIntent)

            // Row is inserted in OUTBOX before carrier confirmation (never prematurely SENT)
            assertEquals(1, smsProvider.rowsOfType(Telephony.Sms.MESSAGE_TYPE_OUTBOX).size)
            val outboxRow = smsProvider.rowsOfType(Telephony.Sms.MESSAGE_TYPE_OUTBOX).single()
            assertEquals("+919876543210", outboxRow.getAsString(Telephony.Sms.ADDRESS))
            assertEquals(
                "In a meeting right now, will call you back shortly.",
                outboxRow.getAsString(Telephony.Sms.BODY),
            )
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, outboxRow.getAsInteger(Telephony.Sms.TYPE).toInt())

            // Simulate carrier RESULT_OK callback via QuickReplySendStatusReceiver -> transitions to SENT
            val dispatchedIntent = shadowOf(sentParams.sentIntent).savedIntent
            assertNotNull("Expected PendingIntent data URI", dispatchedIntent.data)
            val statusReceiver = QuickReplySendStatusReceiver()
            deliverSendStatus(statusReceiver, dispatchedIntent, android.app.Activity.RESULT_OK)
            assertEquals(1, smsProvider.rowsOfType(Telephony.Sms.MESSAGE_TYPE_SENT).size)
            assertEquals(0, smsProvider.rowsOfType(Telephony.Sms.MESSAGE_TYPE_OUTBOX).size)

            // 2. Radio / transport failure -> records Failed row and posts failed_messages alert
            val failingTransport =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: android.app.PendingIntent?,
                    ): Unit = throw IllegalStateException("Simulated cellular radio unavailable")

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: android.app.PendingIntent?,
                    ) = Unit
                }
            val store = CompletedTestOnboardingStore()
            val roleController = FakeSmsRoleController(roleHeld = true)
            val guard = TelephonyAccessGuard(store, roleController)
            val notifications = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            val failingOutboundHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = failingTransport,
                    notificationDispatcher = notifications,
                    backgroundInboxSorter = sorter,
                )
            val failingService =
                HeadlessSmsSendService(
                    accessGuardOverride = guard,
                    outboundHandlerOverride = failingOutboundHandler,
                    serviceDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            val failedReplyIntent =
                Intent(
                    TelephonyManager.ACTION_RESPOND_VIA_MESSAGE,
                    Uri.parse("smsto:+919811122233"),
                ).apply {
                    putExtra(Intent.EXTRA_TEXT, "Call me in 5 mins.")
                }
            failingService.onStartCommand(failedReplyIntent, 0, 2)
            failingService.lastSendJob?.join()

            assertEquals(1, smsProvider.rowsOfType(Telephony.Sms.MESSAGE_TYPE_FAILED).size)
            val failedRow = smsProvider.rowsOfType(Telephony.Sms.MESSAGE_TYPE_FAILED).single()
            assertEquals("+919811122233", failedRow.getAsString(Telephony.Sms.ADDRESS))
            assertEquals("Call me in 5 mins.", failedRow.getAsString(Telephony.Sms.BODY))
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, failedRow.getAsInteger(Telephony.Sms.TYPE).toInt())

            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val postedChannels = shadowOf(notifManager).allNotifications.map { it.channelId }
            assertTrue("Expected failed_messages alert on send failure", "failed_messages" in postedChannels)
        }

    @Test
    fun `multipart 3-part SMS failure on part 1 marks Telephony row FAILED with recipient alert and retry recovers to SENT`() =
        runTest {
            val store = CompletedTestOnboardingStore()
            val roleController = FakeSmsRoleController(roleHeld = true)
            val guard = TelephonyAccessGuard(store, roleController)
            val notifications = AndroidSmsNotificationDispatcher(context, defaultPrivacyFilter)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            val capturedIntents = ArrayList<android.app.PendingIntent>()
            val capturedSubIds = ArrayList<Int>()
            val multipartGateway =
                object : SmsTransportGateway {
                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntent: android.app.PendingIntent?,
                    ) = Unit

                    override fun sendTextSms(
                        subId: Int,
                        destinationAddress: String,
                        body: String,
                        sentIntentFactory: (partIndex: Int, totalParts: Int) -> android.app.PendingIntent?,
                    ) {
                        capturedSubIds += subId
                        capturedIntents.clear()
                        for (partIndex in 0 until 3) {
                            capturedIntents += sentIntentFactory(partIndex, 3)!!
                        }
                    }

                    override fun downloadMultimediaMessage(
                        subId: Int,
                        contentLocation: String,
                        destinationContentUri: Uri,
                        downloadedIntent: android.app.PendingIntent?,
                    ) = Unit
                }

            val outboundHandler =
                OutboundSmsCustodyHandler(
                    context = context,
                    smsTransportGateway = multipartGateway,
                    notificationDispatcher = notifications,
                    backgroundInboxSorter = sorter,
                )
            val statusReceiver =
                QuickReplySendStatusReceiver(
                    accessGuardOverride = guard,
                    outboundHandlerOverride = outboundHandler,
                )

            // Dispatch a 3-part Hindi SMS on SIM 2 (subId = 2)
            val longHindi = "नमस्ते आरव, ".repeat(15)
            val result =
                outboundHandler.sendAndPersistSmsSuspend(
                    recipients = listOf("+919820144120"),
                    body = longHindi,
                    subId = 2,
                )
            assertTrue(result is com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult.Sent)
            val smsUri = (result as com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult.Sent).messageUris.single()

            // Verify 3 distinct PendingIntents with unique request codes and non-null URI + extras
            assertEquals(3, capturedIntents.size)
            val savedIntents = capturedIntents.map { shadowOf(it).savedIntent }
            val requestCodes = capturedIntents.map { shadowOf(it).requestCode }.toSet()
            assertEquals("Expected unique request code per message part", 3, requestCodes.size)
            savedIntents.forEachIndexed { idx, intent ->
                assertEquals(smsUri, intent.data)
                assertEquals("+919820144120", intent.getStringExtra(QuickReplySendStatusReceiver.EXTRA_RECIPIENT))
                assertEquals(idx, intent.getIntExtra(QuickReplySendStatusReceiver.EXTRA_PART_INDEX, -1))
                assertEquals(3, intent.getIntExtra(QuickReplySendStatusReceiver.EXTRA_TOTAL_PARTS, -1))
            }

            // Row starts in OUTBOX with SUBSCRIPTION_ID = 2
            val initialRow = smsProvider.allRows.single()
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, initialRow.getAsInteger(Telephony.Sms.TYPE).toInt())
            assertEquals(2, initialRow.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID).toInt())

            // Simulate radio failure on part 1 (index 0), while parts 2 and 3 return RESULT_OK
            deliverSendStatus(statusReceiver, savedIntents[0], SmsManager.RESULT_ERROR_NO_SERVICE)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, initialRow.getAsInteger(Telephony.Sms.TYPE).toInt())

            deliverSendStatus(statusReceiver, savedIntents[1], android.app.Activity.RESULT_OK)
            deliverSendStatus(statusReceiver, savedIntents[2], android.app.Activity.RESULT_OK)
            // Must remain FAILED because part 1 failed
            assertEquals(Telephony.Sms.MESSAGE_TYPE_FAILED, initialRow.getAsInteger(Telephony.Sms.TYPE).toInt())

            // Verify failure alert notification includes recipient
            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val failedNotif = shadowOf(notifManager).allNotifications.last { it.channelId == "failed_messages" }
            val notifText =
                failedNotif.extras
                    .getCharSequence(android.app.Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected recipient in failure alert, got: $notifText", notifText.contains("+919820144120"))

            // Retry failed SMS on SIM 2 -> resets row to OUTBOX, then transitions to SENT when all 3 parts return RESULT_OK
            val retryResult = outboundHandler.retryFailedSmsSuspend(smsUri = smsUri, subIdOverride = 2)
            assertTrue(retryResult is com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult.Sent)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, initialRow.getAsInteger(Telephony.Sms.TYPE).toInt())
            assertEquals(listOf(2, 2), capturedSubIds)

            val retryIntents = capturedIntents.map { shadowOf(it).savedIntent }
            for (i in 0 until 2) {
                deliverSendStatus(statusReceiver, retryIntents[i], android.app.Activity.RESULT_OK)
                assertEquals(
                    "Must stay OUTBOX until all 3 parts confirm",
                    Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                    initialRow.getAsInteger(Telephony.Sms.TYPE).toInt(),
                )
            }
            deliverSendStatus(statusReceiver, retryIntents[2], android.app.Activity.RESULT_OK)
            assertEquals(Telephony.Sms.MESSAGE_TYPE_SENT, initialRow.getAsInteger(Telephony.Sms.TYPE).toInt())
        }

    private fun deliverSendStatus(
        receiver: QuickReplySendStatusReceiver,
        intent: Intent,
        resultCode: Int,
    ) {
        val pendingResult =
            org.robolectric.util.ReflectionHelpers.callConstructor(
                android.content.BroadcastReceiver.PendingResult::class.java,
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(Int::class.javaPrimitiveType, resultCode),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(String::class.java, null),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(android.os.Bundle::class.java, null),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(Int::class.javaPrimitiveType, 0),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(Boolean::class.javaPrimitiveType, false),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(Boolean::class.javaPrimitiveType, false),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(android.os.IBinder::class.java, null),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(Int::class.javaPrimitiveType, 0),
                org.robolectric.util.ReflectionHelpers.ClassParameter
                    .from(Int::class.javaPrimitiveType, 0),
            )
        org.robolectric.util.ReflectionHelpers
            .setField(receiver, "mPendingResult", pendingResult)
        receiver.onReceive(context, intent)
        runBlocking { receiver.lastAsyncJob?.join() }
    }

    @Test
    fun `SmsSegmentCounter computes accurate GSM-7 and UCS-2 segments for Hindi and ASCII text`() {
        val ascii160 = "a".repeat(160)
        val ascii161 = "a".repeat(161)
        val hindi70 = "न".repeat(70)
        val hindi75 = "नमस्ते आरव, मीटिंग 3 बजे शुरू होगी। कृपया समय पर जुड़ें और सभी नोट्स लाएं।!"
        assertEquals(75, hindi75.length)

        val m160 = SmsSegmentCounter.calculate(ascii160)
        assertEquals(1, m160.segmentCount)
        assertEquals(SmsEncoding.GSM_7, m160.encoding)

        val m161 = SmsSegmentCounter.calculate(ascii161)
        assertEquals(2, m161.segmentCount)
        assertEquals(SmsEncoding.GSM_7, m161.encoding)

        val mh70 = SmsSegmentCounter.calculate(hindi70)
        assertEquals(1, mh70.segmentCount)
        assertEquals(SmsEncoding.UCS_2, mh70.encoding)

        val mh75 = SmsSegmentCounter.calculate(hindi75)
        assertEquals(2, mh75.segmentCount)
        assertEquals(SmsEncoding.UCS_2, mh75.encoding)
        assertTrue(mh75.formatSummary().contains("2 SMS (UCS-2)"))
    }

    @Test
    fun `AndroidTelephonyThreadRepository loads inbound and outbound by threadId and marks unread rows READ = 1`() =
        runTest {
            val store = CompletedTestOnboardingStore()
            val roleController = FakeSmsRoleController(roleHeld = true)
            val guard = TelephonyAccessGuard(store, roleController)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            context.contentResolver.insert(
                Telephony.Sms.Inbox.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.THREAD_ID, 42L)
                    put(Telephony.Sms.ADDRESS, "+919820144120")
                    put(Telephony.Sms.BODY, "Did you reach safely?")
                    put(Telephony.Sms.DATE, 1_765_000_000_000L)
                    put(Telephony.Sms.READ, 0)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                    put(Telephony.Sms.SUBSCRIPTION_ID, 1)
                },
            )
            context.contentResolver.insert(
                Telephony.Sms.Sent.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Sms.THREAD_ID, 42L)
                    put(Telephony.Sms.ADDRESS, "+919820144120")
                    put(Telephony.Sms.BODY, "Yes, just reached!")
                    put(Telephony.Sms.DATE, 1_765_000_060_000L)
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                    put(Telephony.Sms.SUBSCRIPTION_ID, 1)
                },
            )

            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = guard,
                    backgroundInboxSorter = sorter,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            val updated = repo.markThreadAsRead(threadId = 42L, fallbackAddress = "+919820144120")
            assertEquals(1, updated)

            val messages = repo.loadMessagesForThread(threadId = 42L, fallbackAddress = "+919820144120")
            assertEquals(2, messages.size)
            assertTrue(!messages[0].isOutbound)
            assertTrue(messages[0].isRead)
            assertTrue(messages[1].isOutbound)
            assertEquals(OutboundDeliveryState.SENT, messages[1].outboundState)
        }

    @Test
    fun `inbound SMS for a thread in vaulted_thread_rule suppresses system notifications via MessageNotificationPrivacyFilter`() =
        runTest {
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val dao = db.vaultTrashDao()
                dao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 42L,
                        normalizedAddressKey = "+919876543210",
                        lockedAtMillis = 1_730_000_000_000L,
                    ),
                )
                val privacyFilter = MessageNotificationPrivacyFilter(dao)
                val store = CompletedTestOnboardingStore()
                val roleController = FakeSmsRoleController(roleHeld = true)
                val guard = TelephonyAccessGuard(store, roleController)
                val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
                val sorter =
                    DefaultBackgroundInboxSorter(
                        onboardingStateStore = store,
                        smsRoleController = roleController,
                        accessGuard = guard,
                        inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    )
                val handler =
                    InboundSmsPersistenceHandler(
                        context = context,
                        notificationDispatcher = notifications,
                        backgroundInboxSorter = sorter,
                        notificationPrivacyFilter = privacyFilter,
                    )

                val pdus =
                    SmsDeliverPduTestFactory.buildMultipart3gppSmsDeliverPdus(
                        e164Digits = "919876543210",
                        parts = listOf("Confidential vaulted message"),
                        refNumber = 0x55,
                    )
                val deliverIntent =
                    Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).apply {
                        putExtra("pdus", pdus)
                        putExtra("format", "3gpp")
                    }
                val smsMessages = Telephony.Sms.Intents.getMessagesFromIntent(deliverIntent)
                assertNotNull(smsMessages)

                handler.persistInboundSmsSuspend(
                    messages = smsMessages,
                    subId = 1,
                    receivedAtEpochMs = 1_730_000_005_000L,
                )

                // Also verify direct dispatcher call is suppressed for the vaulted sender/thread
                notifications.notifyIncomingSms(
                    messageUri = Uri.parse("content://sms/999"),
                    sender = "+919876543210",
                    body = "Direct dispatcher attempt for vaulted thread",
                    subId = 1,
                    threadId = 42L,
                )

                val notifManager = context.getSystemService(NotificationManager::class.java)!!
                assertEquals(
                    "Zero notifications may be posted for a vaulted thread",
                    0,
                    shadowOf(notifManager).allNotifications.size,
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun `inbound SMS and MMS handlers fail closed when privacy filter is null or throws`() =
        runTest {
            val store = CompletedTestOnboardingStore()
            val roleController = FakeSmsRoleController(roleHeld = true)
            val guard = TelephonyAccessGuard(store, roleController)
            val sorter =
                DefaultBackgroundInboxSorter(
                    onboardingStateStore = store,
                    smsRoleController = roleController,
                    accessGuard = guard,
                    inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            val throwingDao =
                java.lang.reflect.Proxy.newProxyInstance(
                    com.mysmsapp.privatesms.core.database.VaultTrashDao::class.java.classLoader,
                    arrayOf(com.mysmsapp.privatesms.core.database.VaultTrashDao::class.java),
                ) { _, _, _ -> throw IllegalStateException("SQLCipher unavailable during Direct Boot") }
                    as com.mysmsapp.privatesms.core.database.VaultTrashDao
            val recordingDispatcher = CountingNotificationDispatcher()
            val pdus = SmsDeliverPduTestFactory.buildMultipart3gppSmsDeliverPdus("919876543210", listOf("Canary"), 0x61)
            val smsIntent =
                Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION)
                    .putExtra("pdus", pdus)
                    .putExtra("format", "3gpp")
            val smsMessages = Telephony.Sms.Intents.getMessagesFromIntent(smsIntent)!!
            val mmsBytes =
                MmsNotificationIndParser.encode(
                    MmsNotificationInd(
                        transactionId = "tx-fail-closed",
                        fromAddress = "+919876543210",
                        subject = "Canary MMS",
                        contentLocation = "http://mmsc.example/mms/tx-fail-closed",
                        messageSize = 1024L,
                        expiryEpochSeconds = 1_796_571_720L,
                        messageId = "<fail-closed@example>",
                        dateSent = EpochMillis(1_796_485_320_000L),
                    ),
                )

            for (filter in listOf(null, MessageNotificationPrivacyFilter(throwingDao))) {
                InboundSmsPersistenceHandler(context, recordingDispatcher, sorter, notificationPrivacyFilter = filter)
                    .persistInboundSmsSuspend(smsMessages, subId = 1, receivedAtEpochMs = 1_730_000_005_000L)
                InboundMmsPersistenceHandler(
                    context = context,
                    smsTransportGateway = AndroidSmsTransportGateway(context),
                    mobileDataChecker = SystemMobileDataAvailabilityChecker(context),
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = context,
                            notificationDispatcher = recordingDispatcher,
                            backgroundInboxSorter = sorter,
                            notificationPrivacyFilter = filter,
                        ),
                ).persistAndDownloadInboundMmsSuspend(mmsBytes, subId = 1, receivedAtEpochMs = 1_730_000_005_000L)
            }

            assertEquals("Inbound SMS handler must suppress notifications on null or throwing filter", 0, recordingDispatcher.smsCount)
            assertEquals("Inbound MMS handler must suppress notifications on null or throwing filter", 0, recordingDispatcher.mmsCount)
        }

    private class CountingNotificationDispatcher : com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher {
        var smsCount: Int = 0
        var mmsCount: Int = 0

        override fun ensureChannelsRegistered() = Unit

        override fun notifyIncomingSms(
            messageUri: Uri?,
            sender: String,
            body: String,
            subId: Int,
            threadId: Long?,
        ) {
            smsCount += 1
        }

        override fun notifyIncomingMms(
            mmsUri: Uri?,
            sender: String?,
            subject: String?,
            retryableDownloadPending: Boolean,
            subId: Int,
            threadId: Long?,
        ) {
            mmsCount += 1
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) = Unit
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `WapPushDeliverReceiver routed via DefaultMmsTransportCoordinator persists MMS during Loading and Incomplete states and rejects without ROLE_SMS`() =
        runTest {
            val pausedDispatcher = StandardTestDispatcher(testScheduler)
            val dsScope = CoroutineScope(SupervisorJob() + pausedDispatcher)
            val dataStore =
                PreferenceDataStoreFactory.create(
                    scope = dsScope,
                    produceFile = { File(tempFolder.newFolder("wap_coord_prefs"), "mysms_onboarding_prefs.preferences_pb") },
                )
            val realStore = DataStoreOnboardingStateStore(dataStore = dataStore, ioDispatcher = pausedDispatcher)
            val roleController = FakeSmsRoleController(roleHeld = true)
            val fixture = SmsDeliverPduTestFactory.createCoordinatorFixture(context, TelephonyAccessGuard(realStore, roleController))
            try {
                // Phase A: Cold wakeup (Loading) -> persists NotificationInd, downloads, and persists RetrieveConf via PendingIntent
                assertEquals(OnboardingCompletionState.Loading, realStore.completionStateSync())
                SmsDeliverPduTestFactory.deliverAndVerifyDownload(fixture, "cold-wap-1")
                assertEquals(1, mmsProvider.mmsRows.size)
                assertEquals(
                    MmsMessageType.RETRIEVE_CONF.wireOctet,
                    mmsProvider.mmsRows.values
                        .last()
                        .getAsInteger(Telephony.Mms.MESSAGE_TYPE),
                )

                // Phase B: Step 5 (Incomplete with ROLE_SMS held) -> persists without throwing IllegalStateException
                pausedDispatcher.scheduler.advanceUntilIdle()
                assertEquals(
                    OnboardingCompletionState.Incomplete,
                    realStore.completionState.first { it != OnboardingCompletionState.Loading },
                )
                SmsDeliverPduTestFactory.deliverAndVerifyDownload(fixture, "step5-wap-2")
                assertEquals(2, mmsProvider.mmsRows.size)

                // Phase C: ROLE_SMS revoked -> zero additional Telephony.Mms writes
                roleController.roleHeld = false
                fixture.receiver.onReceive(context, SmsDeliverPduTestFactory.buildWapIntent("revoked-wap-3"))
                assertEquals(2, mmsProvider.mmsRows.size)
                assertEquals(2, fixture.gateway.downloadCalls.size)
            } finally {
                MmsTransferResultReceiver.testCoordinatorOverride = null
                fixture.stagingStore
                    .stagingDirectory()
                    .listFiles()
                    ?.forEach { it.delete() }
                dsScope.cancel()
            }
        }

    private data class WapPushCoordinatorFixture(
        val context: Context,
        val receiver: WapPushDeliverReceiver,
        val coordinator: DefaultMmsTransportCoordinator,
        val gateway: RecordingMmsCoordinatorGateway,
        val stagingStore: MmsPduStagingStore,
    )

    private object SmsDeliverPduTestFactory {
        fun createCoordinatorFixture(
            context: Context,
            guard: TelephonyAccessGuard,
        ): WapPushCoordinatorFixture {
            val providerInfo =
                ProviderInfo().apply {
                    authority = MmsPduFileProvider.authorityFor(context)
                    exported = false
                    grantUriPermissions = true
                }
            Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)
            val stagingStore =
                MmsPduStagingStore(
                    context = context,
                    uriResolver = { ctx, file -> FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file) },
                    clockEpochMs = { 1_796_800_123_456L },
                )
            val gateway = RecordingMmsCoordinatorGateway()
            val coordinator =
                DefaultMmsTransportCoordinator(
                    context = context,
                    accessGuard = guard,
                    carrierConfigResolver = AndroidMmsCarrierConfigResolver(gateway),
                    attachmentPreparer = MmsAttachmentPreparer(),
                    stagingStore = stagingStore,
                    pruneScheduler =
                        object : MmsStagedFilePruneScheduler {
                            override fun scheduleOrphanPrune(
                                initialDelayMinutes: Long,
                                maxAgeMillis: Long,
                            ) = Unit
                        },
                    persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, guard),
                    smsManagerGateway = gateway,
                    logger = NoOpAuditLogger,
                    clockEpochMs = { 1_796_800_123_456L },
                )
            MmsTransferResultReceiver.testCoordinatorOverride = coordinator
            val receiver =
                WapPushDeliverReceiver().also {
                    it.accessGuard = guard
                    it.mmsTransportCoordinator = coordinator
                }
            return WapPushCoordinatorFixture(context, receiver, coordinator, gateway, stagingStore)
        }

        fun buildWapIntent(txId: String): Intent {
            val bytes =
                MmsPduCodec.encode(
                    NotificationIndPdu(
                        transactionId = txId,
                        from = MmsAddress("+919876543210"),
                        subject = MmsEncodedText("MMS custody"),
                        messageSizeBytes = 1024L,
                        expirySeconds = 86_400L,
                        contentLocation = "http://10.40.1.9/mms/$txId",
                    ),
                )
            return Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = WapPushDeliverReceiver.MMS_WAP_PUSH_MIME_TYPE
                putExtra(WapPushDeliverReceiver.EXTRA_WAP_PUSH_DATA, bytes)
                putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
            }
        }

        fun deliverAndVerifyDownload(
            fixture: WapPushCoordinatorFixture,
            txId: String,
        ) {
            fixture.receiver.onReceive(fixture.context, buildWapIntent(txId))
            val dl = fixture.gateway.downloadCalls.last()
            val state =
                fixture.coordinator.transferStates.value.values
                    .last() as MmsTransferState.Downloading
            val retrieve =
                RetrieveConfPdu(
                    transactionId = txId,
                    messageId = "msg-$txId",
                    dateEpochSeconds = 1_796_800_120L,
                    from = MmsAddress("+919876543210"),
                    to = listOf(MmsAddress("+919800000001")),
                    contentType =
                        WspContentType(
                            mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                            typeParam = WspContentTypeCodec.MIME_SMIL,
                            startParam = "<smil>",
                        ),
                    parts = SmilDocumentBuilder.assembleMultipartRelatedParts(textBody = "Custody body", attachments = emptyList()),
                )
            fixture.context.contentResolver
                .openOutputStream(dl.second)!!
                .use { it.write(MmsPduCodec.encode(retrieve)) }
            dl.third!!.send(fixture.context, Activity.RESULT_OK, Intent())
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { MmsTransferResultReceiver.lastDispatchedJob?.join() }
            assertFalse(fixture.stagingStore.exists(state.slotId))
        }

        /**
         * Builds valid 3GPP TS 23.040 `SMS-DELIVER` PDUs with UCS-2 (`DCS = 0x08`) and 8-bit UDH
         * concatenated reference headers so AOSP `Telephony.Sms.Intents.getMessagesFromIntent` decodes
         * real `SmsMessage` instances.
         */
        fun buildMultipart3gppSmsDeliverPdus(
            e164Digits: String,
            parts: List<String>,
            refNumber: Int,
        ): Array<Any> {
            val bcdAddr = encodeBcdSemiOctets(e164Digits)
            // 2026-12-07 10:15:30 UTC in semi-octet swapped BCD
            val scts = byteArrayOf(0x62, 0x21, 0x70, 0x01, 0x51, 0x03, 0x00)

            return parts
                .mapIndexed { idx, partText ->
                    val out = ByteArrayOutputStream()
                    // SMSC length = 0
                    out.write(0x00)
                    // First octet: SMS-DELIVER (0x00) + MMS (0x04) + UDHI (0x40 when multipart)
                    val hasUdh = parts.size > 1
                    out.write(if (hasUdh) 0x44 else 0x04)
                    // TP-OA: digit count, international E.164 (0x91), BCD digits
                    out.write(e164Digits.length)
                    out.write(0x91)
                    out.write(bcdAddr)
                    // TP-PID = 0x00, TP-DCS = 0x08 (UCS-2 UTF-16BE)
                    out.write(0x00)
                    out.write(0x08)
                    // TP-SCTS (7 bytes)
                    out.write(scts)

                    val textBytes = partText.toByteArray(StandardCharsets.UTF_16BE)
                    if (hasUdh) {
                        val udh =
                            byteArrayOf(
                                0x05,
                                0x00,
                                0x03,
                                (refNumber and 0xFF).toByte(),
                                parts.size.toByte(),
                                (idx + 1).toByte(),
                            )
                        out.write(udh.size + textBytes.size)
                        out.write(udh)
                        out.write(textBytes)
                    } else {
                        out.write(textBytes.size)
                        out.write(textBytes)
                    }
                    out.toByteArray() as Any
                }.toTypedArray()
        }

        private fun encodeBcdSemiOctets(digits: String): ByteArray {
            val padded = if (digits.length % 2 == 0) digits else "${digits}F"
            val result = ByteArray(padded.length / 2)
            for (i in result.indices) {
                val low = Character.digit(padded[i * 2], 16)
                val high = if (padded[i * 2 + 1] == 'F') 0x0F else Character.digit(padded[i * 2 + 1], 16)
                result[i] = ((high shl 4) or low).toByte()
            }
            return result
        }
    }

    private class RecordingMmsCoordinatorGateway : MmsSmsManagerGateway {
        val downloadCalls = mutableListOf<Triple<String, Uri, PendingIntent?>>()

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
            downloadCalls += Triple(locationUrl, contentUri, downloadedIntent)
        }
    }

    private object NoOpAuditLogger : AppLogger {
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

    class FakeSmsContentProvider : ContentProvider() {
        private var nextId = 1L
        val allRows = ArrayList<ContentValues>()
        val inboxRows = ArrayList<ContentValues>()
        val sentRows = ArrayList<ContentValues>()
        val outboxRows = ArrayList<ContentValues>()
        val failedRows = ArrayList<ContentValues>()

        fun rowsOfType(type: Int): List<ContentValues> = allRows.filter { it.getAsInteger(Telephony.Sms.TYPE) == type }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = nextId++
            val pathSegment = uri.lastPathSegment.orEmpty()
            val inferredType =
                when (pathSegment) {
                    "inbox" -> Telephony.Sms.MESSAGE_TYPE_INBOX
                    "sent" -> Telephony.Sms.MESSAGE_TYPE_SENT
                    "outbox" -> Telephony.Sms.MESSAGE_TYPE_OUTBOX
                    "failed" -> Telephony.Sms.MESSAGE_TYPE_FAILED
                    else -> values?.getAsInteger(Telephony.Sms.TYPE) ?: Telephony.Sms.MESSAGE_TYPE_INBOX
                }
            val row =
                ContentValues(values ?: ContentValues()).apply {
                    put(Telephony.Sms._ID, id)
                    if (!containsKey(Telephony.Sms.TYPE)) {
                        put(Telephony.Sms.TYPE, inferredType)
                    }
                }
            allRows += row
            when (row.getAsInteger(Telephony.Sms.TYPE)) {
                Telephony.Sms.MESSAGE_TYPE_INBOX -> inboxRows += row
                Telephony.Sms.MESSAGE_TYPE_SENT -> sentRows += row
                Telephony.Sms.MESSAGE_TYPE_OUTBOX -> outboxRows += row
                Telephony.Sms.MESSAGE_TYPE_FAILED -> failedRows += row
            }
            return ContentUris.withAppendedId(uri, id)
        }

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
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.READ,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
            val targetId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
            val matchingRows =
                if (targetId != null) {
                    allRows.filter { it.getAsLong(Telephony.Sms._ID) == targetId }
                } else {
                    allRows
                }
            val cursor = MatrixCursor(cols)
            for (row in matchingRows) {
                cursor.addRow(cols.map { row.get(it) }.toTypedArray())
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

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
            if (values == null) return 0
            val targetId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
            val targets =
                if (targetId != null) {
                    allRows.filter { it.getAsLong(Telephony.Sms._ID) == targetId }
                } else if (selection != null && selectionArgs != null && selection.contains(Telephony.Sms.THREAD_ID)) {
                    val tid = selectionArgs.firstOrNull()?.toLongOrNull()
                    allRows.filter { row ->
                        val matchTid = tid == null || row.getAsLong(Telephony.Sms.THREAD_ID) == tid
                        val matchUnread =
                            !selection.contains("${Telephony.Sms.READ} = 0") ||
                                row.getAsInteger(Telephony.Sms.READ) == 0
                        val matchInbox =
                            !selection.contains("${Telephony.Sms.TYPE} = ?") ||
                                row.getAsInteger(Telephony.Sms.TYPE) == Telephony.Sms.MESSAGE_TYPE_INBOX
                        matchTid && matchUnread && matchInbox
                    }
                } else {
                    emptyList()
                }
            for (row in targets) {
                row.putAll(values)
            }
            return targets.size
        }
    }

    class FakeMmsWithAddrAndPartProvider : ContentProvider() {
        private var nextMmsId = 1L
        private var nextChildId = 100L
        val mmsRows = LinkedHashMap<Long, ContentValues>()
        val addrRowsByMms = LinkedHashMap<Long, MutableList<ContentValues>>()
        val partRowsByMms = LinkedHashMap<Long, MutableList<ContentValues>>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val segments = uri.pathSegments
            return when {
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    val childId = nextChildId++
                    val row =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, childId)
                            put(Telephony.Mms.Addr.MSG_ID, mmsId)
                        }
                    addrRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
                    ContentUris.withAppendedId(uri, childId)
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    val childId = nextChildId++
                    val row =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, childId)
                            put(Telephony.Mms.Part.MSG_ID, mmsId)
                        }
                    partRowsByMms.getOrPut(mmsId) { ArrayList() }.add(row)
                    ContentUris.withAppendedId(uri, childId)
                }
                else -> {
                    val mmsId = nextMmsId++
                    val row =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, mmsId)
                        }
                    mmsRows[mmsId] = row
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

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            return when {
                segments.isEmpty() ->
                    buildCursor(
                        projection ?: DEFAULT_MMS_COLS,
                        mmsRows.values.toList(),
                    )
                segments.size == 1 && segments[0].all { it.isDigit() } ->
                    buildCursor(
                        projection ?: DEFAULT_MMS_COLS,
                        listOfNotNull(mmsRows[segments[0].toLong()]),
                    )
                segments.size == 2 && segments[1] == "addr" ->
                    buildCursor(
                        projection ?: arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
                        addrRowsByMms[segments[0].toLong()].orEmpty(),
                    )
                segments.size == 2 && segments[1] == "part" ->
                    buildCursor(
                        projection ?: arrayOf(
                            BaseColumns._ID,
                            Telephony.Mms.Part.SEQ,
                            Telephony.Mms.Part.CONTENT_TYPE,
                            Telephony.Mms.Part.TEXT,
                        ),
                        partRowsByMms[segments[0].toLong()].orEmpty(),
                    )
                else -> MatrixCursor(projection ?: emptyArray())
            }
        }

        private fun buildCursor(
            cols: Array<out String>,
            rows: List<ContentValues>,
        ): Cursor {
            val cursor = MatrixCursor(cols)
            for (row in rows) {
                cursor.addRow(cols.map { row.get(it) }.toTypedArray())
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
            return if (mmsRows.remove(id) != null) 1 else 0
        }

        companion object {
            private val DEFAULT_MMS_COLS =
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.THREAD_ID,
                    Telephony.Mms.DATE,
                    Telephony.Mms.DATE_SENT,
                    Telephony.Mms.READ,
                    Telephony.Mms.MESSAGE_BOX,
                    Telephony.Mms.MESSAGE_TYPE,
                    Telephony.Mms.SUBJECT,
                    Telephony.Mms.MESSAGE_SIZE,
                    Telephony.Mms.STATUS,
                    Telephony.Mms.SUBSCRIPTION_ID,
                )
        }
    }

    private class CompletedTestOnboardingStore : OnboardingStateStore {
        private val flow = kotlinx.coroutines.flow.MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState = flow

        override fun completionStateSync() = OnboardingCompletionState.Completed

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private class FakeSmsRoleController(
        var roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    }
}
