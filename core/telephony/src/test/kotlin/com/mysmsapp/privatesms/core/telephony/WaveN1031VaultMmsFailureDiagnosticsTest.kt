package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.custody.VaultMmsUriContract
import com.mysmsapp.privatesms.core.telephony.custody.VaultSmsUriContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStaleStorageErrorPolicy
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStaleTransferReconciler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.NoOpMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1031VaultMmsFailureDiagnosticsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var attachmentCrypto: TinkStreamingAttachmentCrypto
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var transferJournal: SharedPreferencesMmsTransferJournal
    private lateinit var trackerStore: SharedPreferencesOutboundSmsTrackerStore
    private lateinit var mmsGateway: StubVaultMmsGateway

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

        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        vaultDao = database.vaultTrashDao()
        attachmentCrypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("vault_mms_diag_crypto"),
                EphemeralAesGcmKeyWrapper(),
            )
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = { System.currentTimeMillis() },
            )
        transferJournal = SharedPreferencesMmsTransferJournal(context)
        trackerStore = SharedPreferencesOutboundSmsTrackerStore(context)
        transferJournal.clearAll()
        stagingStore.clearAllStagedAndExportedFiles()
        trackerStore.clearAll()
        mmsGateway = StubVaultMmsGateway()
    }

    @After
    fun tearDown() {
        transferJournal.clearAll()
        stagingStore.clearAllStagedAndExportedFiles()
        trackerStore.clearAll()
        database.close()
    }

    @Test
    fun `trackerStore persists PII-free MMS error codes across restarts and clears on data erasure`() {
        val uri1 = VaultMmsUriContract.buildUri(11L).toString()
        val uri2 = VaultMmsUriContract.buildUri(12L).toString()
        val uri3 = VaultMmsUriContract.buildUri(13L).toString()
        val smsUri = VaultSmsUriContract.buildUri(14L).toString()

        trackerStore.saveMmsSendFailure(
            uri1,
            MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, httpStatusCode = 503),
        )
        trackerStore.saveMmsSendFailure(
            uri2,
            MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, httpStatusCode = 413),
        )
        trackerStore.saveMmsSendFailure(
            uri3,
            MmsErrorMapper.recipientLimitExceeded(recipientCount = 25, maxRecipients = 10),
        )
        trackerStore.saveSendFailure(
            smsUri,
            SmsSendFailureDetails(reason = SmsSendFailureReason.NO_SERVICE, resultCode = SmsManager.RESULT_ERROR_NO_SERVICE),
        )

        // Verify raw SharedPreferences values contain only PII-free codes and integers
        val failurePrefs =
            context.getSharedPreferences(SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals("MMSC_HTTP_ERROR|1|503", failurePrefs.getString("mms_fail_$uri1", null))
        assertEquals("PAYLOAD_TOO_LARGE|0|413", failurePrefs.getString("mms_fail_$uri2", null))
        assertEquals("RECIPIENT_LIMIT_EXCEEDED|0|0", failurePrefs.getString("mms_fail_$uri3", null))

        // Simulate process restart with a fresh SharedPreferencesOutboundSmsTrackerStore instance
        val restartedStore = SharedPreferencesOutboundSmsTrackerStore(context)
        val restored1 = restartedStore.loadMmsSendFailure(uri1)
        assertNotNull(restored1)
        assertEquals(MmsErrorCode.MMSC_HTTP_ERROR, restored1!!.code)
        assertTrue(restored1.canRetry)
        assertEquals(503, restored1.httpStatusCode)
        assertTrue(restored1.resolveMessage(context).contains("503"))

        val restored2 = restartedStore.loadMmsSendFailure(uri2)
        assertNotNull(restored2)
        assertEquals(MmsErrorCode.PAYLOAD_TOO_LARGE, restored2!!.code)
        assertFalse(restored2.canRetry)
        assertEquals(413, restored2.httpStatusCode)
        assertTrue(restored2.resolveMessage(context).isNotBlank())

        val restored3 = restartedStore.loadMmsSendFailure(uri3)
        assertNotNull(restored3)
        assertEquals(MmsErrorCode.RECIPIENT_LIMIT_EXCEEDED, restored3!!.code)
        assertFalse(restored3.canRetry)
        assertEquals(
            context.getString(R.string.mms_error_recipient_limit_generic_message),
            restored3.resolveMessage(context),
        )

        // Verify DatabaseDataErasureNotifier clears both SMS and MMS failure entries
        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        assertNull(restartedStore.loadMmsSendFailure(uri1))
        assertNull(restartedStore.loadMmsSendFailure(uri2))
        assertNull(restartedStore.loadMmsSendFailure(uri3))
        assertNull(restartedStore.loadSendFailure(smsUri))
    }

    @Test
    fun `dispatchVaultOutboundMmsSuspend persists submission error on Rejected and exposes via custody lookup`() =
        runTest {
            val rejectedError = MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_DATA_DISABLED)
            val rejectingCoordinator =
                object : MmsTransportCoordinator {
                    override val transferStates:
                        StateFlow<Map<String, com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState>> =
                        MutableStateFlow(emptyMap())

                    override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult =
                        MmsSubmissionResult.Rejected(rejectedError)

                    override fun handleInboundWapPush(
                        rawPduBytes: ByteArray,
                        subscriptionId: Int,
                        autoDownload: Boolean,
                    ) = error("unused")

                    override fun retryDownloadNotification(
                        notificationMmsId: Long,
                        contentLocation: String,
                        transactionId: String,
                        subscriptionId: Int,
                    ) = error("unused")

                    override fun retryFailedOutboundMms(
                        mmsId: Long,
                        subscriptionIdOverride: Int?,
                    ) = error("unused")

                    override suspend fun dispatchVaultOutboundPduSuspend(
                        messageMetaId: Long,
                        subscriptionId: Int,
                        transactionId: String,
                        encodedBytes: ByteArray,
                        partCount: Int,
                    ): MmsSubmissionResult = MmsSubmissionResult.Rejected(rejectedError)

                    override fun onPendingIntentResult(
                        transferId: String,
                        resultCode: Int,
                        responseData: ByteArray?,
                        httpStatusCode: Int,
                    ) = Unit
                }

            val handler = createHandler(coordinator = rejectingCoordinator)
            val result =
                handler.sendVaultMmsSuspend(
                    threadId = 42L,
                    recipient = "+15551234567",
                    displayTitle = "Alex",
                    textBody = "Secret photo",
                    attachments = listOf(MmsAttachmentInput("application/pdf", "%PDF-1.4\n%%EOF".toByteArray(), "doc.pdf")),
                    subId = 1,
                )

            assertTrue(result is OutboundSmsResult.Failed)
            val failedUri = (result as OutboundSmsResult.Failed).failedUris.single()
            val metaId = VaultMmsUriContract.parseMessageMetaId(failedUri)!!
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)!!.msgBox)

            val recorded = handler.getRecordedVaultMmsSendFailure(failedUri)
            assertNotNull(recorded)
            assertEquals(MmsErrorCode.MOBILE_DATA_DISABLED, recorded!!.code)
            assertTrue(recorded.canRetry)
            assertEquals(
                context.getString(R.string.mms_error_mobile_data_disabled_message),
                recorded.resolveMessage(context),
            )
            // Non-vault MMS URI must return null
            assertNull(handler.getRecordedVaultMmsSendFailure(VaultSmsUriContract.buildUri(metaId)))
        }

    @Test
    fun `handleVaultSendCompletion persists SmsManager, HTTP, and SendConf failures and clears on retry and success`() =
        runTest {
            val coordinator = createCoordinator()
            val handler = createHandler(coordinator = coordinator)

            // 1. SmsManager HTTP 503 failure
            val uri1 = sendTestVaultMms(handler)
            val metaId = VaultMmsUriContract.parseMessageMetaId(uri1)!!
            completeLatestTransfer(coordinator, MmsErrorMapper.MMS_ERROR_HTTP_FAILURE, responseData = null, httpStatusCode = 503)

            val recordedHttp = handler.getRecordedVaultMmsSendFailure(uri1)
            assertNotNull(recordedHttp)
            assertEquals(MmsErrorCode.MMSC_HTTP_ERROR, recordedHttp!!.code)
            assertEquals(503, recordedHttp.httpStatusCode)
            assertTrue(recordedHttp.canRetry)

            // Retry resets and clears persisted failure
            assertTrue(handler.retryVaultMmsSuspend(metaId) is OutboundSmsResult.Sent)
            assertNull(handler.getRecordedVaultMmsSendFailure(uri1))

            // 2. SendConf permanent carrier rejection
            val deniedBytes =
                MmsPduCodec.encode(
                    SendConfPdu(transactionId = "tx-denied", responseStatus = MmsResponseStatus.ERR_PERMANENT_SERVICE_DENIED),
                )
            completeLatestTransfer(coordinator, Activity.RESULT_OK, responseData = deniedBytes, httpStatusCode = 200)

            val recordedDenied = handler.getRecordedVaultMmsSendFailure(uri1)
            assertNotNull(recordedDenied)
            assertEquals(MmsErrorCode.SERVICE_DENIED_BY_CARRIER, recordedDenied!!.code)
            assertFalse(recordedDenied.canRetry)
            assertEquals(
                MmsResponseStatus.ERR_PERMANENT_SERVICE_DENIED.wireOctet,
                vaultDao.getArchivedMmsPdu(metaId)!!.responseStatus,
            )

            // 3. Retry and complete with SendConf OK -> clears persisted failure
            assertTrue(handler.retryVaultMmsSuspend(metaId) is OutboundSmsResult.Sent)
            trackerStore.saveMmsSendFailure(uri1.toString(), MmsErrorMapper.mapSmsManagerError(MmsErrorMapper.MMS_ERROR_IO_ERROR))
            val okBytes =
                MmsPduCodec.encode(
                    SendConfPdu(transactionId = "tx-ok", responseStatus = MmsResponseStatus.OK, messageId = "srv-msg-1"),
                )
            completeLatestTransfer(coordinator, Activity.RESULT_OK, responseData = okBytes, httpStatusCode = 200)

            assertNull(handler.getRecordedVaultMmsSendFailure(uri1))
            assertEquals(Telephony.Mms.MESSAGE_BOX_SENT, vaultDao.getArchivedMmsPdu(metaId)!!.msgBox)
        }

    @Test
    fun `reconcileVaultOutboundTransfer persists interrupted-transfer diagnostic with retry enabled`() =
        runTest {
            val nowMs = 2_000_000_000L
            val createdMs = nowMs - 120_000L
            val metaId = insertStaleVaultOutboundMms(createdMs)
            val staleEntry =
                MmsTransferMetadata(
                    transferId = "tx-stale-vault",
                    kind = MmsTransferKind.VAULT_OUTBOUND_SEND,
                    slotId = "slot-stale-vault",
                    mmsId = metaId,
                    subscriptionId = 1,
                    sendAckOnDownload = false,
                    createdAtEpochMs = createdMs,
                )
            transferJournal.record(staleEntry)

            val accessGuard =
                TelephonyAccessGuard(
                    onboardingStateStore = StaticDiagOnboardingStore(),
                    smsRoleController = StaticDiagRoleController(context.packageName),
                )
            val reconciler =
                MmsStaleTransferReconciler(
                    transferJournal = transferJournal,
                    deleteStagedSlot = {},
                    accessGuard = accessGuard,
                    persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard),
                    lifecycleHooks = NoOpMmsTransferLifecycleHooks,
                    vaultTrashDaoProvider = { vaultDao },
                    trackerStore = trackerStore,
                )

            val summary =
                reconciler.reconcileStaleEntries(
                    staleEntries = listOf(staleEntry),
                    nowEpochMs = nowMs,
                    storageErrorPolicy = MmsStaleStorageErrorPolicy.BEST_EFFORT,
                )

            assertEquals(1, summary.reconciledOutboundCount)
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, vaultDao.getArchivedMmsPdu(metaId)!!.msgBox)

            val recorded = trackerStore.loadMmsSendFailure(VaultMmsUriContract.buildUri(metaId).toString())
            assertNotNull(recorded)
            assertEquals(MmsErrorCode.TRANSIENT_IO_OR_RETRY, recorded!!.code)
            assertTrue(recorded.canRetry)
            assertEquals(
                context.getString(R.string.mms_error_transient_retry_message),
                recorded.resolveMessage(context),
            )
        }

    private suspend fun sendTestVaultMms(handler: OutboundSmsCustodyHandler): android.net.Uri {
        val send =
            handler.sendVaultMmsSuspend(
                threadId = 50L,
                recipient = "+15551234567",
                displayTitle = "Alex",
                textBody = "Attachment 1",
                attachments = listOf(MmsAttachmentInput("application/pdf", "%PDF-1.4\n1\n%%EOF".toByteArray(), "a.pdf")),
                subId = 1,
            )
        return (send as OutboundSmsResult.Sent).messageUris.single()
    }

    private suspend fun completeLatestTransfer(
        coordinator: DefaultMmsTransportCoordinator,
        resultCode: Int,
        responseData: ByteArray?,
        httpStatusCode: Int,
    ) {
        val transfer = transferJournal.listAll().single()
        coordinator.onPendingIntentResultSuspend(
            transferId = transfer.transferId,
            resultCode = resultCode,
            responseData = responseData,
            httpStatusCode = httpStatusCode,
        )
    }

    private suspend fun insertStaleVaultOutboundMms(createdMs: Long): Long =
        vaultDao.insertVaultOutboundMmsAtomic(
            meta =
                MessageMetaEntity(
                    threadId = 77L,
                    address = "+15551234567",
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = createdMs,
                    isRead = true,
                    displayTitle = "Alex",
                    previewSummary = "Photo",
                    attachmentCount = 1,
                    mmsPhotoCount = 1,
                    createdAtMillis = createdMs,
                    updatedAtMillis = createdMs,
                    subscriptionId = 1,
                    simSlot = 0,
                    normalizedAddress = "+15551234567",
                    isOutbound = true,
                ),
            pdu = staleVaultPdu(createdMs),
            addrs = emptyList(),
            parts = emptyList(),
        )

    private fun staleVaultPdu(createdMs: Long): ArchivedMmsPduEntity =
        ArchivedMmsPduEntity(
            messageMetaId = 0L,
            originalPduId = 0L,
            originalThreadId = 77L,
            msgBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
            dateSeconds = createdMs / 1_000L,
            dateSentSeconds = createdMs / 1_000L,
            read = true,
            seen = true,
            messageIdHeader = null,
            subject = null,
            subjectCharset = null,
            contentType = "application/vnd.wap.multipart.related",
            contentLocation = null,
            expiry = null,
            messageClass = "personal",
            pduMessageType = 128,
            mmsVersion = 18,
            messageSize = 128L,
            priority = 129,
            readReport = 129,
            reportAllowed = null,
            responseStatus = null,
            status = null,
            transactionId = "tx-stale-vault",
            retrieveStatus = null,
            retrieveText = null,
            retrieveTextCharset = null,
            readStatus = null,
            contentClass = null,
            responseText = null,
            deliveryTime = null,
            deliveryReport = 129,
            locked = false,
            subId = 1,
            textOnly = false,
            creator = context.packageName,
        )

    private fun createCoordinator(): DefaultMmsTransportCoordinator {
        val accessGuard =
            TelephonyAccessGuard(
                onboardingStateStore = StaticDiagOnboardingStore(),
                smsRoleController = StaticDiagRoleController(context.packageName),
            )
        return DefaultMmsTransportCoordinator(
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
            smsManagerGateway = mmsGateway,
            logger = DiagNoOpLogger,
            transferJournal = transferJournal,
            lifecycleHooks = NoOpMmsTransferLifecycleHooks,
            vaultTrashDaoProvider = { vaultDao },
            trackerStore = trackerStore,
        )
    }

    private fun createHandler(coordinator: MmsTransportCoordinator): OutboundSmsCustodyHandler =
        OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = DiagNoOpSmsTransportGateway(),
            notificationDispatcher = DiagNoOpNotificationDispatcher(),
            providerStore =
                TelephonySmsProviderStore(
                    context,
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit
                    },
                ),
            trackerStore = trackerStore,
            vaultTrashDaoProvider = { vaultDao },
            mmsTransportCoordinatorProvider = { coordinator },
            attachmentCryptoProvider = { attachmentCrypto },
            mmsCarrierConfigResolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                        MmsCarrierConfig(subscriptionId = subscriptionId)
                },
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
        )
}

private class StubVaultMmsGateway : MmsSmsManagerGateway {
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
    ) = Unit
}

private class StaticDiagOnboardingStore : OnboardingStateStore {
    override val completionState: StateFlow<OnboardingCompletionState> =
        MutableStateFlow(OnboardingCompletionState.Completed)

    override suspend fun markOnboardingCompleted() = Unit
}

private class StaticDiagRoleController(
    override val packageName: String,
) : SmsRoleController {
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

private class DiagNoOpSmsTransportGateway : SmsTransportGateway {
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
}

private class DiagNoOpNotificationDispatcher : SmsNotificationDispatcher {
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

    override fun cancelThreadNotification(notificationId: Int) = Unit
}

private object DiagNoOpLogger : AppLogger {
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
