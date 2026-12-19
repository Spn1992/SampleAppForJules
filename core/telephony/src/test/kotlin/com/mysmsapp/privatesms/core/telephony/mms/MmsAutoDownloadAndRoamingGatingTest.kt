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
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.CellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.InboundMmsPersistenceHandler
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.SystemCellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.manifest.WapPushDeliverReceiver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotifyRespIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MmsAutoDownloadAndRoamingGatingTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var mmsProvider: RecordingMmsProvider
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var smsGateway: RecordingMmsGateway
    private lateinit var coordinator: DefaultMmsTransportCoordinator
    private lateinit var accessGuard: TelephonyAccessGuard

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        mmsProvider = Robolectric.setupContentProvider(RecordingMmsProvider::class.java, "mms")
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = { 1_796_800_000_000L },
            )
        smsGateway = RecordingMmsGateway(stagingStore)
        accessGuard = createGrantedAccessGuard()
        coordinator =
            DefaultMmsTransportCoordinator(
                context = context,
                accessGuard = accessGuard,
                carrierConfigResolver =
                    object : MmsCarrierConfigResolver {
                        override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                            MmsCarrierConfig(subscriptionId = subscriptionId)
                    },
                attachmentPreparer = MmsAttachmentPreparer(),
                stagingStore = stagingStore,
                pruneScheduler =
                    object : MmsStagedFilePruneScheduler {
                        override fun scheduleOrphanPrune(
                            initialDelayMinutes: Long,
                            maxAgeMillis: Long,
                        ) = Unit
                    },
                persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard),
                smsManagerGateway = smsGateway,
                logger = PrivacySafeLogger(),
                clockEpochMs = { 1_796_800_000_000L },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `preference reader defaults home to true, roaming to false, and fails closed on Direct Boot`() =
        runTest {
            val dao = database.appMetadataDao()
            val reader = TelephonyMetadataPreferenceReader(context = context, appMetadataDao = dao)

            assertTrue(reader.isMmsAutoDownloadEnabled())
            assertTrue(reader.isMmsAutoDownloadEnabledSuspend())
            assertFalse(reader.isMmsAutoDownloadRoamingEnabled())
            assertFalse(reader.isMmsAutoDownloadRoamingEnabledSuspend())
            assertTrue(reader.shouldAutoDownloadMms(isRoaming = false))
            assertFalse(reader.shouldAutoDownloadMms(isRoaming = true))

            dao.upsert(
                AppMetadataEntity(
                    metadataKey = TelephonyMetadataPreferenceReader.KEY_MMS_AUTO_DOWNLOAD_ROAMING_ENABLED,
                    metadataValue = "true",
                    createdAtEpochMillis = 1000L,
                    updatedAtEpochMillis = 1000L,
                ),
            )
            assertTrue(reader.isMmsAutoDownloadRoamingEnabled())
            assertTrue(reader.shouldAutoDownloadMms(isRoaming = true))

            val userManager = context.getSystemService(UserManager::class.java)
            assertNotNull(userManager)
            shadowOf(userManager).setUserUnlocked(false)
            try {
                assertFalse(reader.isMmsAutoDownloadRoamingEnabled())
                assertFalse(reader.isMmsAutoDownloadRoamingEnabledSuspend())
                assertFalse(reader.shouldAutoDownloadMms(isRoaming = true))
            } finally {
                shadowOf(userManager).setUserUnlocked(true)
            }
        }

    @Test
    fun `CellularRoamingChecker handles per-subscription roaming, invalid subId, and SecurityException fallback`() {
        val defaultTm = context.getSystemService(TelephonyManager::class.java)!!
        shadowOf(defaultTm).setIsNetworkRoaming(true)

        val checker = SystemCellularRoamingChecker(context)
        assertTrue(checker.isNetworkRoaming(SubscriptionManager.INVALID_SUBSCRIPTION_ID))
        assertTrue(checker.isNetworkRoaming(-1))

        val fallbackOnSecurityException =
            SystemCellularRoamingChecker(
                context = context,
                perSubRoamingQuery = { _, _ -> throw SecurityException("READ_PHONE_STATE denied") },
            )
        assertTrue(fallbackOnSecurityException.isNetworkRoaming(subId = 2))
    }

    @Test
    fun `WapPushDeliverReceiver downloads on home network when enabled and defers when disabled`() {
        val enabledReceiver = createReceiver(autoDownload = true, roamingAutoDownload = false, isRoaming = false)
        enabledReceiver.onReceive(context, createWapPushIntent("tx-home-enabled"))
        assertEquals(1, smsGateway.downloadCalls.size)
        assertEquals(1, mmsProvider.insertedRows.size)

        val disabledReceiver = createReceiver(autoDownload = false, roamingAutoDownload = true, isRoaming = false)
        disabledReceiver.onReceive(context, createWapPushIntent("tx-home-disabled"))
        assertEquals(1, smsGateway.downloadCalls.size)
        assertEquals(2, mmsProvider.insertedRows.size)
        val deferredAck = smsGateway.sentPduStatuses.single()
        assertEquals(MmsDeliveryStatus.DEFERRED, deferredAck)
    }

    @Test
    fun `WapPushDeliverReceiver gates roaming downloads by both auto-download and roaming preferences`() {
        // Roaming with roaming auto-download disabled -> deferred
        val blockedRoaming = createReceiver(autoDownload = true, roamingAutoDownload = false, isRoaming = true)
        blockedRoaming.onReceive(context, createWapPushIntent("tx-roaming-blocked"))
        assertEquals(0, smsGateway.downloadCalls.size)
        assertEquals(1, mmsProvider.insertedRows.size)
        assertEquals(MmsDeliveryStatus.DEFERRED, smsGateway.sentPduStatuses.single())

        // Roaming with home auto-download disabled even if roaming toggle is true -> deferred
        val masterOffRoaming = createReceiver(autoDownload = false, roamingAutoDownload = true, isRoaming = true)
        masterOffRoaming.onReceive(context, createWapPushIntent("tx-roaming-master-off"))
        assertEquals(0, smsGateway.downloadCalls.size)
        assertEquals(2, mmsProvider.insertedRows.size)

        // Roaming with both enabled -> download starts
        val allowedRoaming = createReceiver(autoDownload = true, roamingAutoDownload = true, isRoaming = true)
        allowedRoaming.onReceive(context, createWapPushIntent("tx-roaming-allowed"))
        assertEquals(1, smsGateway.downloadCalls.size)
        assertEquals(3, mmsProvider.insertedRows.size)
    }

    @Test
    fun `fallback InboundMmsPersistenceHandler defers download when autoDownload is false`() =
        runTest {
            var gatewayDownloads = 0
            val gateway =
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
                    ) {
                        gatewayDownloads += 1
                    }
                }
            val handler =
                InboundMmsPersistenceHandler(
                    context = context,
                    smsTransportGateway = gateway,
                    mobileDataChecker =
                        object : MobileDataAvailabilityChecker {
                            override fun isMobileDataAvailable(): Boolean = true
                        },
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = context,
                            notificationDispatcher = NoOpNotificationDispatcher,
                            backgroundInboxSorter = NoOpBackgroundInboxSorter,
                        ),
                )
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val receiver =
                WapPushDeliverReceiver(
                    accessGuardOverride = accessGuard,
                    persistenceHandlerOverride = handler,
                    asyncDispatcher = dispatcher,
                    preferenceReaderOverride =
                        TelephonyMetadataPreferenceReader.fixed(
                            mmsAutoDownloadEnabled = true,
                            mmsAutoDownloadRoamingEnabled = false,
                        ),
                    roamingCheckerOverride = CellularRoamingChecker { true },
                )

            receiver.onReceive(context, createWapPushIntent("tx-fallback-deferred"))
            receiver.lastAsyncJob?.join()

            assertEquals(0, gatewayDownloads)
            assertEquals(1, mmsProvider.insertedRows.size)
            assertEquals(
                TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                mmsProvider.insertedRows.single().getAsInteger(Telephony.Mms.STATUS),
            )
        }

    private fun createReceiver(
        autoDownload: Boolean,
        roamingAutoDownload: Boolean,
        isRoaming: Boolean,
    ): WapPushDeliverReceiver =
        WapPushDeliverReceiver().also {
            it.accessGuard = accessGuard
            it.mmsTransportCoordinator = coordinator
            it.preferenceReader =
                TelephonyMetadataPreferenceReader.fixed(
                    mmsAutoDownloadEnabled = autoDownload,
                    mmsAutoDownloadRoamingEnabled = roamingAutoDownload,
                )
            it.roamingChecker = CellularRoamingChecker { isRoaming }
        }

    private fun createWapPushIntent(txId: String): Intent {
        val bytes =
            MmsPduCodec.encode(
                NotificationIndPdu(
                    transactionId = txId,
                    from = MmsAddress("+919820144120"),
                    subject = MmsEncodedText.utf8("Photo"),
                    messageSizeBytes = 1024L,
                    expirySeconds = 3600L,
                    contentLocation = "http://10.0.0.1/mms/$txId",
                ),
            )
        return Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
            type = WapPushDeliverReceiver.MMS_WAP_PUSH_MIME_TYPE
            putExtra(WapPushDeliverReceiver.EXTRA_WAP_PUSH_DATA, bytes)
            putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 1)
        }
    }

    private fun createGrantedAccessGuard(): TelephonyAccessGuard {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        return TelephonyAccessGuard(onboardingStore, roleController)
    }

    private class RecordingMmsGateway(
        private val stagingStore: MmsPduStagingStore,
    ) : MmsSmsManagerGateway {
        val downloadCalls = mutableListOf<String>()
        val sentPduStatuses = mutableListOf<MmsDeliveryStatus>()

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            val filePath = contentUri.path ?: return
            val bytes = runCatching { java.io.File(filePath).readBytes() }.getOrNull() ?: return
            val decoded = MmsPduCodec.decode(bytes)
            val notifyResp = (decoded as? MmsDecodeResult.Success)?.pdu as? NotifyRespIndPdu ?: return
            sentPduStatuses += notifyResp.status
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) {
            downloadCalls += locationUrl
        }
    }

    class RecordingMmsProvider : ContentProvider() {
        private val idGen = AtomicLong(100L)
        val insertedRows = mutableListOf<ContentValues>()

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri {
            val id = idGen.incrementAndGet()
            if (uri == Telephony.Mms.CONTENT_URI && values != null) {
                insertedRows += ContentValues(values)
            }
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf("_id"))

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 1

        override fun getType(uri: Uri): String? = null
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

        override fun appendInlineReply(
            notificationId: Int,
            sender: String,
            replyText: String,
            threadId: Long?,
            subId: Int,
            senderDisplayName: String?,
        ) = Unit

        override fun cancelThreadNotification(notificationId: Int) = Unit
    }

    private object NoOpBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() = Unit
    }
}
