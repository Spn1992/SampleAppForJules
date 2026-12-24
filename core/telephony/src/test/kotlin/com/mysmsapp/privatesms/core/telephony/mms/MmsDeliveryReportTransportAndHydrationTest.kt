package com.mysmsapp.privatesms.core.telephony.mms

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
import android.os.UserManager
import android.provider.BaseColumns
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsDeliveryReportTransportAndHydrationTest {
    private lateinit var context: Context
    private lateinit var mmsContentProvider: InMemoryMmsThreadProvider
    private lateinit var accessGuard: TelephonyAccessGuard
    private lateinit var smsGateway: CapturingMmsGateway
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var persistenceAdapter: AndroidMmsProviderPersistenceAdapter
    private lateinit var capturingLogger: CapturingLogger

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val providerInfo =
            ProviderInfo().apply {
                authority = MmsPduFileProvider.authorityFor(context)
                exported = false
                grantUriPermissions = true
            }
        Robolectric.buildContentProvider(MmsPduFileProvider::class.java).create(providerInfo)
        mmsContentProvider = Robolectric.setupContentProvider(InMemoryMmsThreadProvider::class.java, "mms")
        mmsContentProvider.reset(context.cacheDir)

        accessGuard = TelephonyAccessGuard(CompletedOnboardingStore(), HeldRoleController())
        smsGateway = CapturingMmsGateway(context)
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = { 1_796_800_123_456L },
            )
        persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        capturingLogger = CapturingLogger()
    }

    @After
    fun tearDown() {
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
        mmsContentProvider.reset(context.cacheDir)
    }

    @Test
    fun `initial send resolves preference centrally and logs zero PII`() =
        runTest {
            val enabledCoordinator = createCoordinator(deliveryReportsEnabled = true)
            val defaultFromPref =
                enabledCoordinator.sendMultimediaMessageSuspend(
                    OutboundMmsRequest(
                        recipients = listOf("+919811100001"),
                        textBody = "Secret photo caption",
                        subscriptionId = 1,
                    ),
                ) as MmsSubmissionResult.InFlight
            val prefPdu = decodeLastSentPdu()
            assertTrue("Expected deliveryReport=true when preference enabled", prefPdu.deliveryReport)
            assertEquals(
                Wap209Headers.BOOL_YES,
                mmsContentProvider.getRawMmsRow(defaultFromPref.mmsId)?.getAsInteger(Telephony.Mms.DELIVERY_REPORT),
            )

            val disabledCoordinator = createCoordinator(deliveryReportsEnabled = false)
            val disabledResult =
                disabledCoordinator.sendMultimediaMessageSuspend(
                    OutboundMmsRequest(
                        recipients = listOf("+919811100003"),
                        textBody = "Disabled pref",
                        subscriptionId = 1,
                    ),
                ) as MmsSubmissionResult.InFlight
            val disabledPdu = decodeLastSentPdu()
            assertFalse("Expected deliveryReport=false when preference and carrier default disabled", disabledPdu.deliveryReport)
            assertEquals(
                Wap209Headers.BOOL_NO,
                mmsContentProvider.getRawMmsRow(disabledResult.mmsId)?.getAsInteger(Telephony.Mms.DELIVERY_REPORT),
            )

            capturingLogger.assertZeroPii(
                listOf("+919811100001", "Secret photo caption", prefPdu.transactionId, disabledPdu.transactionId),
            )
        }

    @Test
    fun `initial send preserves explicit per-request overrides and carrier configuration defaults`() =
        runTest {
            val enabledCoordinator = createCoordinator(deliveryReportsEnabled = true)
            val explicitFalse =
                enabledCoordinator.sendMultimediaMessage(
                    OutboundMmsRequest(
                        recipients = listOf("+919811100002"),
                        textBody = "Override off",
                        subscriptionId = 1,
                        requestDeliveryReport = false,
                    ),
                ) as MmsSubmissionResult.InFlight
            assertFalse("Explicit requestDeliveryReport=false must override user preference", decodeLastSentPdu().deliveryReport)
            assertEquals(
                Wap209Headers.BOOL_NO,
                mmsContentProvider.getRawMmsRow(explicitFalse.mmsId)?.getAsInteger(Telephony.Mms.DELIVERY_REPORT),
            )

            val disabledCoordinator = createCoordinator(deliveryReportsEnabled = false)
            disabledCoordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919811100004"),
                    textBody = "Override on",
                    subscriptionId = 1,
                    requestDeliveryReport = true,
                ),
            ) as MmsSubmissionResult.InFlight
            assertTrue("Explicit requestDeliveryReport=true must override disabled preference", decodeLastSentPdu().deliveryReport)

            smsGateway.carrierConfigs[2] =
                Bundle().apply {
                    putBoolean(SmsManager.MMS_CONFIG_MMS_DELIVERY_REPORT_ENABLED, true)
                }
            disabledCoordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf("+919811100005"),
                    textBody = "Carrier default on",
                    subscriptionId = 2,
                ),
            ) as MmsSubmissionResult.InFlight
            assertTrue("Carrier default deliveryReportsEnabled=true must be preserved", decodeLastSentPdu().deliveryReport)
        }

    @Test
    fun `retryFailedOutboundMms and retryFailedOutboundMmsSuspend apply user preference and carrier config defaults`() =
        runTest {
            val disabledCoordinator = createCoordinator(deliveryReportsEnabled = false)
            val initial =
                disabledCoordinator.sendMultimediaMessage(
                    OutboundMmsRequest(
                        recipients = listOf("+919811100010"),
                        textBody = "Retry me",
                        subscriptionId = 1,
                    ),
                ) as MmsSubmissionResult.InFlight
            assertFalse(decodeLastSentPdu().deliveryReport)
            assertEquals(
                Wap209Headers.BOOL_NO,
                mmsContentProvider.getRawMmsRow(initial.mmsId)?.getAsInteger(Telephony.Mms.DELIVERY_REPORT),
            )
            persistenceAdapter.markOutboundFailed(initial.mmsId, MmsResponseStatus.ERR_TRANSIENT_FAILURE)

            // User enables delivery reports before retrying (sync path)
            val enabledCoordinator = createCoordinator(deliveryReportsEnabled = true)
            val syncRetry = enabledCoordinator.retryFailedOutboundMms(initial.mmsId) as MmsSubmissionResult.InFlight
            assertEquals(initial.mmsId, syncRetry.mmsId)
            assertTrue("Sync retry must enable deliveryReport when preference enabled", decodeLastSentPdu().deliveryReport)
            assertEquals(
                Wap209Headers.BOOL_YES,
                mmsContentProvider.getRawMmsRow(initial.mmsId)?.getAsInteger(Telephony.Mms.DELIVERY_REPORT),
            )

            // Mark failed again and retry via suspend path with preference enabled
            persistenceAdapter.markOutboundFailed(initial.mmsId, MmsResponseStatus.ERR_TRANSIENT_FAILURE)
            enabledCoordinator.retryFailedOutboundMmsSuspend(initial.mmsId) as MmsSubmissionResult.InFlight
            assertTrue("Suspend retry must enable deliveryReport when preference enabled", decodeLastSentPdu().deliveryReport)

            // Mark failed again and retry with preference disabled + carrier default enabled
            persistenceAdapter.markOutboundFailed(initial.mmsId, MmsResponseStatus.ERR_TRANSIENT_FAILURE)
            smsGateway.carrierConfigs[2] =
                Bundle().apply {
                    putBoolean(SmsManager.MMS_CONFIG_MMS_DELIVERY_REPORT_ENABLED, true)
                }
            disabledCoordinator.retryFailedOutboundMmsSuspend(
                mmsId = initial.mmsId,
                subscriptionIdOverride = 2,
            ) as MmsSubmissionResult.InFlight
            assertTrue("Retry must preserve carrier deliveryReportsEnabled default", decodeLastSentPdu().deliveryReport)
        }

    @Test
    fun `TelephonyMetadataPreferenceReader synchronous isSmsDeliveryReportsEnabled fails closed under Direct Boot lock and DB errors`() =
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
                assertFalse(reader.isSmsDeliveryReportsEnabled())

                dao.upsert(
                    AppMetadataEntity(
                        metadataKey = TelephonyMetadataPreferenceReader.KEY_SMS_DELIVERY_REPORTS_ENABLED,
                        metadataValue = "true",
                        createdAtEpochMillis = 1000L,
                        updatedAtEpochMillis = 1000L,
                    ),
                )
                assertTrue(reader.isSmsDeliveryReportsEnabled())

                val userManager = context.getSystemService(UserManager::class.java)
                if (userManager != null) {
                    shadowOf(userManager).setUserUnlocked(false)
                    assertFalse(
                        "Direct Boot locked read must fail closed to false",
                        reader.isSmsDeliveryReportsEnabled(),
                    )
                    shadowOf(userManager).setUserUnlocked(true)
                }

                val throwingDao =
                    object : AppMetadataDao {
                        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = emptyFlow()

                        override suspend fun getByKey(key: String): AppMetadataEntity? = error("Locked")

                        override suspend fun upsert(entity: AppMetadataEntity) = Unit

                        override suspend fun deleteByKey(key: String) = Unit
                    }
                val failingReader = TelephonyMetadataPreferenceReader(context = context, appMetadataDao = throwingDao)
                assertFalse(failingReader.isSmsDeliveryReportsEnabled())
            } finally {
                db.close()
            }
        }

    @Test
    fun `ThreadSmsRecord maps all WAP-209 outbound MMS delivery statuses and keeps inbound MMS at NONE`() {
        fun outboundMmsRecord(
            status: Int = 0,
            deliveryReport: Int = Wap209Headers.BOOL_YES,
            smsType: Int = Telephony.Sms.MESSAGE_TYPE_SENT,
        ): ThreadSmsRecord =
            ThreadSmsRecord(
                providerId = 10L,
                threadId = 42L,
                address = "+919876543210",
                body = "Photo",
                timestampEpochMs = 1_730_000_000_000L,
                smsType = smsType,
                subId = 1,
                isRead = true,
                isMms = true,
                mmsStatus = status,
                mmsDeliveryReport = deliveryReport,
            )

        assertEquals(SmsDeliveryReportStatus.DELIVERED, outboundMmsRecord(MmsDeliveryStatus.RETRIEVED.wireOctet).deliveryReportStatus)
        assertEquals(SmsDeliveryReportStatus.DELIVERED, outboundMmsRecord(MmsDeliveryStatus.FORWARDED.wireOctet).deliveryReportStatus)
        assertEquals(SmsDeliveryReportStatus.FAILED, outboundMmsRecord(MmsDeliveryStatus.EXPIRED.wireOctet).deliveryReportStatus)
        assertEquals(SmsDeliveryReportStatus.FAILED, outboundMmsRecord(MmsDeliveryStatus.REJECTED.wireOctet).deliveryReportStatus)
        assertEquals(SmsDeliveryReportStatus.FAILED, outboundMmsRecord(MmsDeliveryStatus.UNRECOGNISED.wireOctet).deliveryReportStatus)
        assertEquals(SmsDeliveryReportStatus.FAILED, outboundMmsRecord(MmsDeliveryStatus.UNREACHABLE.wireOctet).deliveryReportStatus)
        assertEquals(SmsDeliveryReportStatus.PENDING, outboundMmsRecord(MmsDeliveryStatus.DEFERRED.wireOctet).deliveryReportStatus)
        assertEquals(SmsDeliveryReportStatus.PENDING, outboundMmsRecord(MmsDeliveryStatus.INDETERMINATE.wireOctet).deliveryReportStatus)
        assertEquals(
            SmsDeliveryReportStatus.PENDING,
            outboundMmsRecord(status = 0, deliveryReport = Wap209Headers.BOOL_YES).deliveryReportStatus,
        )
        assertEquals(
            SmsDeliveryReportStatus.NONE,
            outboundMmsRecord(status = 0, deliveryReport = Wap209Headers.BOOL_NO).deliveryReportStatus,
        )
        assertEquals(
            SmsDeliveryReportStatus.NONE,
            outboundMmsRecord(status = 0, deliveryReport = 0).deliveryReportStatus,
        )
        assertEquals(
            SmsDeliveryReportStatus.FAILED,
            outboundMmsRecord(status = 0, deliveryReport = Wap209Headers.BOOL_NO, smsType = Telephony.Sms.MESSAGE_TYPE_FAILED)
                .deliveryReportStatus,
        )

        // Inbound MMS must always return NONE regardless of STATUS or DELIVERY_REPORT
        val inboundMms =
            outboundMmsRecord(
                status = MmsDeliveryStatus.RETRIEVED.wireOctet,
                deliveryReport = Wap209Headers.BOOL_YES,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
        assertEquals(SmsDeliveryReportStatus.NONE, inboundMms.deliveryReportStatus)
    }

    @Test
    fun `thread repository hydrates outbound MMS delivery status and invalidates signature on Delivery_ind`() =
        runTest {
            val threadId = 77L
            val sent = sendAndMarkOutboundMms(threadId = threadId, serverMessageId = "mmsc-msg-467")
            val inboundMmsId = insertInboundNotificationRow(threadId = threadId)
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = accessGuard,
                    backgroundInboxSorter = NoOpInboxSorter(),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            val beforeRecords = repo.loadMessagesForThread(threadId = threadId)
            val outboundBefore = beforeRecords.first { it.providerId == sent.mmsId }
            val inboundBefore = beforeRecords.first { it.providerId == inboundMmsId }

            assertEquals(Wap209Headers.BOOL_YES, outboundBefore.mmsDeliveryReport)
            assertEquals(0, outboundBefore.mmsStatus)
            assertEquals(SmsDeliveryReportStatus.PENDING, outboundBefore.deliveryReportStatus)
            assertEquals(SmsDeliveryReportStatus.NONE, inboundBefore.deliveryReportStatus)
            assertEquals(MmsDownloadState.RETRYABLE_FAILURE, inboundBefore.mmsDownloadState)

            val pendingSignature = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            val updated =
                persistenceAdapter.applyDeliveryReport(
                    DeliveryIndPdu(
                        messageId = "mmsc-msg-467",
                        to = emptyList(),
                        status = MmsDeliveryStatus.RETRIEVED,
                        dateEpochSeconds = 1_796_800_130L,
                    ),
                )
            assertEquals(1, updated)

            val deliveredSignature = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            assertNotEquals(pendingSignature.latestMmsStatusHash, deliveredSignature.latestMmsStatusHash)

            val outboundAfter = repo.loadMessagesForThread(threadId = threadId).first { it.providerId == sent.mmsId }
            assertEquals(MmsDeliveryStatus.RETRIEVED.wireOctet, outboundAfter.mmsStatus)
            assertEquals(SmsDeliveryReportStatus.DELIVERED, outboundAfter.deliveryReportStatus)
        }

    private suspend fun sendAndMarkOutboundMms(
        threadId: Long,
        serverMessageId: String,
    ): MmsSubmissionResult.InFlight {
        val coordinator = createCoordinator(deliveryReportsEnabled = true)
        val sent =
            coordinator.sendMultimediaMessageSuspend(
                OutboundMmsRequest(
                    recipients = listOf("+919876543211"),
                    textBody = "Outbound MMS report test",
                    subscriptionId = 1,
                ),
            ) as MmsSubmissionResult.InFlight
        mmsContentProvider.getRawMmsRow(sent.mmsId)!!.put(Telephony.Mms.THREAD_ID, threadId)
        persistenceAdapter.markOutboundSent(
            mmsId = sent.mmsId,
            serverMessageId = serverMessageId,
            responseStatus = MmsResponseStatus.OK,
            sentAt = EpochMillis(1_796_800_125_000L),
        )
        return sent
    }

    private fun insertInboundNotificationRow(threadId: Long): Long =
        ContentUris.parseId(
            mmsContentProvider.insert(
                Telephony.Mms.CONTENT_URI,
                ContentValues().apply {
                    put(Telephony.Mms.THREAD_ID, threadId)
                    put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                    put(Telephony.Mms.MESSAGE_TYPE, MmsMessageType.NOTIFICATION_IND.wireOctet)
                    put(Telephony.Mms.STATUS, TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE)
                    put(Telephony.Mms.DELIVERY_REPORT, Wap209Headers.BOOL_YES)
                    put(Telephony.Mms.CONTENT_LOCATION, "http://mmsc.carrier.test/mms/1")
                    put(Telephony.Mms.DATE, 1_796_800_120L)
                    put(Telephony.Mms.READ, 0)
                    put(Telephony.Mms.SUBSCRIPTION_ID, 1)
                },
            ),
        )

    private fun createCoordinator(deliveryReportsEnabled: Boolean): DefaultMmsTransportCoordinator =
        DefaultMmsTransportCoordinator(
            context = context,
            accessGuard = accessGuard,
            carrierConfigResolver = AndroidMmsCarrierConfigResolver(smsGateway),
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler = NoOpPruneScheduler(),
            persistenceAdapter = persistenceAdapter,
            smsManagerGateway = smsGateway,
            logger = capturingLogger,
            clockEpochMs = { 1_796_800_123_456L },
            preferenceReader =
                TelephonyMetadataPreferenceReader.fixed(
                    smsDeliveryReportsEnabled = deliveryReportsEnabled,
                ),
        )

    private fun decodeLastSentPdu(): SendReqPdu {
        val lastCall = smsGateway.sentCalls.last()
        return (MmsPduCodec.decode(lastCall.capturedPduBytes) as MmsDecodeResult.Success).pdu as SendReqPdu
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

    private class NoOpPruneScheduler : MmsStagedFilePruneScheduler {
        override fun scheduleOrphanPrune(
            initialDelayMinutes: Long,
            maxAgeMillis: Long,
        ) = Unit
    }

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class CapturingLogger : AppLogger {
        private val lines = mutableListOf<String>()

        override fun info(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) {
            lines += "I/$tag: event=${event.code} ${attributes.entries.joinToString(" ") { "${it.key}=${it.value.render()}" }}"
        }

        override fun warn(
            tag: String,
            event: LogEvent,
            attributes: Map<String, LogAttributeValue>,
        ) {
            lines += "W/$tag: event=${event.code} ${attributes.entries.joinToString(" ") { "${it.key}=${it.value.render()}" }}"
        }

        override fun error(
            tag: String,
            event: LogEvent,
            throwable: Throwable?,
            attributes: Map<String, LogAttributeValue>,
        ) {
            lines += "E/$tag: event=${event.code} ${attributes.entries.joinToString(" ") { "${it.key}=${it.value.render()}" }}"
        }

        override fun info(
            tag: String,
            event: String,
        ) {
            lines += "I/$tag: $event"
        }

        override fun warn(
            tag: String,
            event: String,
        ) {
            lines += "W/$tag: $event"
        }

        override fun error(
            tag: String,
            event: String,
            throwableClass: String?,
        ) {
            lines += "E/$tag: $event"
        }

        fun assertZeroPii(forbiddenSubstrings: List<String>) {
            for (line in lines) {
                for (secret in forbiddenSubstrings) {
                    assertFalse("PII '$secret' leaked into log line: $line", line.contains(secret, ignoreCase = true))
                }
            }
        }
    }

    private class CapturingMmsGateway(
        private val context: Context,
    ) : MmsSmsManagerGateway {
        data class SentCall(
            val subscriptionId: Int,
            val capturedPduBytes: ByteArray,
        )

        val carrierConfigs = mutableMapOf<Int, Bundle>()
        val sentCalls = mutableListOf<SentCall>()

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle = carrierConfigs[subscriptionId] ?: Bundle()

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            val bytes = context.contentResolver.openInputStream(contentUri)?.use { it.readBytes() } ?: ByteArray(0)
            sentCalls += SentCall(subscriptionId = subscriptionId, capturedPduBytes = bytes)
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    class InMemoryMmsThreadProvider : ContentProvider() {
        private var nextMmsId = 100L
        private var nextPartId = 500L
        private val mmsRows = linkedMapOf<Long, ContentValues>()
        private val addrRows = linkedMapOf<Long, MutableList<ContentValues>>()
        private val partRows = linkedMapOf<Long, ContentValues>()
        private var blobDir: File? = null

        fun reset(cacheDir: File) {
            nextMmsId = 100L
            nextPartId = 500L
            mmsRows.clear()
            addrRows.clear()
            partRows.clear()
            blobDir =
                File(cacheDir, "test_mms_delivery_blobs").apply {
                    mkdirs()
                    listFiles()?.forEach { it.delete() }
                }
        }

        fun getRawMmsRow(mmsId: Long): ContentValues? = mmsRows[mmsId]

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
                    val list = addrRows.getOrPut(mmsId) { mutableListOf() }
                    list += ContentValues(values ?: ContentValues())
                    Uri.withAppendedPath(uri, list.size.toString())
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val partId = nextPartId++
                    partRows[partId] =
                        ContentValues(values ?: ContentValues()).apply {
                            put(BaseColumns._ID, partId)
                            put(Telephony.Mms.Part.MSG_ID, segments[0].toLong())
                        }
                    Uri.parse("content://mms/part/$partId")
                }
                else -> error("Unsupported insert URI: $uri")
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val segments = uri.pathSegments
            if (segments.size == 1) {
                val id = segments[0].toLong()
                val existing = mmsRows[id] ?: return 0
                if (values != null) existing.putAll(values)
                return 1
            }
            if (segments.isEmpty() && selection == "${Telephony.Mms.MESSAGE_ID} = ?" && !selectionArgs.isNullOrEmpty()) {
                return updateRowsByMessageId(selectionArgs[0], values)
            }
            return 0
        }

        private fun updateRowsByMessageId(
            targetMsgId: String,
            values: ContentValues?,
        ): Int {
            var count = 0
            for (row in mmsRows.values) {
                if (row.getAsString(Telephony.Mms.MESSAGE_ID) == targetMsgId) {
                    if (values != null) row.putAll(values)
                    count++
                }
            }
            return count
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            val cols = projection ?: arrayOf(BaseColumns._ID)
            val cursor = MatrixCursor(cols)
            when {
                segments.isEmpty() -> {
                    for (row in mmsRows.values) {
                        cursor.addRow(cols.map { row.get(it) }.toTypedArray())
                    }
                }
                segments.size == 1 -> {
                    val id = segments[0].toLong()
                    mmsRows[id]?.let { row ->
                        cursor.addRow(cols.map { row.get(it) }.toTypedArray())
                    }
                }
                segments.size == 2 && segments[1] == "addr" -> {
                    val mmsId = segments[0].toLong()
                    for (row in addrRows[mmsId].orEmpty()) {
                        cursor.addRow(cols.map { row.get(it) }.toTypedArray())
                    }
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val mmsId = segments[0].toLong()
                    for (row in partRows.values.filter { it.getAsLong(Telephony.Mms.Part.MSG_ID) == mmsId }) {
                        cursor.addRow(cols.map { row.get(it) }.toTypedArray())
                    }
                }
            }
            return cursor
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            val partId = uri.lastPathSegment!!.toLong()
            val dir = blobDir ?: File(System.getProperty("java.io.tmpdir"), "mms_delivery_blobs").apply { mkdirs() }
            val file = File(dir, "part_$partId.bin")
            val pfdMode =
                if (mode.contains("w")) {
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE
                } else {
                    ParcelFileDescriptor.MODE_READ_ONLY
                }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun getType(uri: Uri): String? = null
    }
}
