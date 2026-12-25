package com.mysmsapp.privatesms.core.telephony.mms

import android.app.Activity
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
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.OtpNotificationMetadata
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorMapper
import com.mysmsapp.privatesms.core.telephony.mms.codec.AcknowledgeIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeResult
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsEncodedText
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SmilDocumentBuilder
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentType
import com.mysmsapp.privatesms.core.telephony.mms.codec.WspContentTypeCodec
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneWorker
import com.mysmsapp.privatesms.core.telephony.mms.staging.WorkManagerMmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsCompletedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferKind
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferMetadata
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.NoOpMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsFailedEvent
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsTransportResilienceRobolectricTest {
    private lateinit var context: Context
    private lateinit var provider: ResilienceFakeMmsProvider
    private lateinit var accessGuard: TelephonyAccessGuard
    private lateinit var smsGateway: ResilienceRecordingGateway
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var persistenceAdapter: AndroidMmsProviderPersistenceAdapter
    private lateinit var journal: SharedPreferencesMmsTransferJournal
    private var fakeClockMs: Long = 1_796_900_000_000L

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
        provider = Robolectric.setupContentProvider(ResilienceFakeMmsProvider::class.java, "mms")
        provider.reset(context.cacheDir)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)

        accessGuard =
            TelephonyAccessGuard(
                onboardingStateStore = StaticOnboardingStore(OnboardingCompletionState.Completed),
                smsRoleController = StaticRoleController(holdsRole = true),
            )
        smsGateway = ResilienceRecordingGateway(context)
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { ctx, file ->
                    FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
                },
                clockEpochMs = { fakeClockMs },
            )
        persistenceAdapter = AndroidMmsProviderPersistenceAdapter(context, accessGuard)
        journal = SharedPreferencesMmsTransferJournal(context)
        clearJournalAndStaging()
    }

    @After
    fun tearDown() {
        MmsTransferResultReceiver.testCoordinatorOverride = null
        MmsTransferResultReceiver.testDispatcherOverride = null
        MmsStagedFilePruneWorker.testAccessGuardOverride = null
        MmsStagedFilePruneWorker.testPersistenceAdapterOverride = null
        MmsStagedFilePruneWorker.testLifecycleHooksOverride = null
        MmsStagedFilePruneWorker.testTransferJournalOverride = null
        MmsStagedFilePruneWorker.testClockEpochMsOverride = null
        clearJournalAndStaging()
        provider.reset(context.cacheDir)
    }

    @Test
    fun `outbound send survives cold process restart via PendingIntent and journal without PII`() {
        val originalCoordinator = createCoordinator()
        val sensitivePhone = "+919876543210"
        val sensitiveBody = "Confidential outbound body"
        val submission =
            originalCoordinator.sendMultimediaMessage(
                OutboundMmsRequest(
                    recipients = listOf(sensitivePhone),
                    textBody = sensitiveBody,
                    subscriptionId = 2,
                ),
            ) as MmsSubmissionResult.InFlight

        val sentCall = smsGateway.sentCalls.single()
        assertPendingIntentHasNoPii(sentCall.sentIntent!!, listOf(sensitivePhone, sensitiveBody))
        assertJournalHasNoPii(listOf(sensitivePhone, sensitiveBody))

        // Simulate process death: brand new coordinator with empty activeTransfers
        val coldCoordinator = createCoordinator()
        MmsTransferResultReceiver.testCoordinatorOverride = coldCoordinator

        val sendConfBytes =
            MmsPduCodec.encode(
                SendConfPdu(
                    transactionId = "tx-cold-send",
                    responseStatus = MmsResponseStatus.OK,
                    messageId = "srv-cold-101",
                ),
            )
        sentCall.sentIntent.send(context, Activity.RESULT_OK, Intent().putExtra(SmsManager.EXTRA_MMS_DATA, sendConfBytes))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        runBlocking { MmsTransferResultReceiver.lastDispatchedJob?.join() }

        assertFalse("Staged file must be deleted on cold-start completion", stagingStore.exists(submission.slotId))
        assertNull("Journal entry must be removed after completion", journal.find(submission.transferId))
        val record = persistenceAdapter.readPersistedMessage(submission.mmsId)!!
        assertEquals(Telephony.Mms.MESSAGE_BOX_SENT, record.messageBox)
        assertEquals("srv-cold-101", record.messageId)
        assertTrue(coldCoordinator.transferStates.value[submission.transferId] is MmsTransferState.Sent)
    }

    @Test
    fun `inbound download survives cold process restart, persists RetrieveConf, sends Ack from Telephony lookup, and cleans up`() {
        val sender = "+919900112233"
        val contentUrl = "http://10.50.2.8/mms/secret-dl-77"
        val txId = "carrier-tx-secret-77"
        val notifBytes = encodeNotificationInd(txId = txId, sender = sender, contentLocation = contentUrl)

        val originalCoordinator = createCoordinator()
        val outcome = originalCoordinator.handleInboundWapPush(notifBytes, subscriptionId = 3) as InboundWapPushOutcome.DownloadStarted
        val dlCall = smsGateway.downloadCalls.single()

        assertPendingIntentHasNoPii(dlCall.downloadedIntent!!, listOf(sender, contentUrl, txId))
        assertJournalHasNoPii(listOf(sender, contentUrl, txId))

        // Write RetrieveConf WITHOUT transactionId to verify cold lookup from Telephony.Mms before superseding
        val retrievePdu = buildRetrieveConf(txId = null, sender = sender, bodyText = "Cold process inbound text")
        context.contentResolver.openOutputStream(dlCall.contentUri)!!.use { it.write(MmsPduCodec.encode(retrievePdu)) }

        // Simulate process death: fresh coordinator with empty in-memory map + direct onPendingIntentResult call
        val recordingHooks = RecordingLifecycleHooks()
        val coldCoordinator = createCoordinator(hooks = recordingHooks)
        coldCoordinator.onPendingIntentResult(transferId = outcome.transferId, resultCode = Activity.RESULT_OK)

        assertFalse("Download staged file must be deleted", stagingStore.exists(outcome.slotId))
        assertNull("Journal entry must be cleared", journal.find(outcome.transferId))
        assertNull("Notification row must be superseded", persistenceAdapter.readPersistedMessage(outcome.notificationMmsId))

        val downloadedState = coldCoordinator.transferStates.value[outcome.transferId] as MmsTransferState.Downloaded
        val persisted = persistenceAdapter.readPersistedMessage(downloadedState.mmsId)!!
        assertEquals(MmsMessageType.RETRIEVE_CONF.wireOctet, persisted.messageType)
        assertEquals(3, persisted.subscriptionId)

        // Verify Acknowledge.ind was dispatched with txId & contentLocation recovered from Telephony.Mms
        assertEquals(1, smsGateway.sentCalls.size)
        val ackCall = smsGateway.sentCalls.single()
        assertEquals(contentUrl, ackCall.locationUrl)
        val decodedAck = (MmsPduCodec.decode(ackCall.capturedPduBytes) as MmsDecodeResult.Success).pdu as AcknowledgeIndPdu
        assertEquals(txId, decodedAck.transactionId)

        assertEquals(1, recordingHooks.completedEvents.size)
        assertEquals(downloadedState.mmsId, recordingHooks.completedEvents.single().mmsId)
    }

    @Test
    fun `persists retryable and permanent Telephony Mms STATUS on download failures and invokes failure hooks`() {
        val hooks = RecordingLifecycleHooks()
        val coordinator = createCoordinator(hooks = hooks)

        // 1. Non-OK SmsManager resultCode -> transient retryable status + staged file deleted
        val dl1 =
            coordinator.handleInboundWapPush(
                encodeNotificationInd("tx-fail-1", "+919800001111", "http://10.1.1.1/1"),
                subscriptionId = 1,
            ) as InboundWapPushOutcome.DownloadStarted
        coordinator.onPendingIntentResult(dl1.transferId, MmsErrorMapper.MMS_ERROR_NO_DATA_NETWORK)

        assertFalse(stagingStore.exists(dl1.slotId))
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
            persistenceAdapter.readPersistedMessage(dl1.notificationMmsId)!!.deliveryStatus,
        )

        // 2. Corrupt downloaded PDU bytes -> transient retryable status
        val dl2 =
            coordinator.handleInboundWapPush(
                encodeNotificationInd("tx-fail-2", "+919800002222", "http://10.1.1.1/2"),
                subscriptionId = 1,
            ) as InboundWapPushOutcome.DownloadStarted
        context.contentResolver.openOutputStream(dl2.stagedContentUri)!!.use { it.write(byteArrayOf(0x01, 0x02)) }
        coordinator.onPendingIntentResult(dl2.transferId, Activity.RESULT_OK)
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
            persistenceAdapter.readPersistedMessage(dl2.notificationMmsId)!!.deliveryStatus,
        )

        // 3. Permanent RetrieveConf status -> permanent failure status
        val dl3 =
            coordinator.handleInboundWapPush(
                encodeNotificationInd("tx-fail-3", "+919800003333", "http://10.1.1.1/3"),
                subscriptionId = 1,
            ) as InboundWapPushOutcome.DownloadStarted
        val permanentFailPdu =
            buildRetrieveConf(
                txId = "tx-fail-3",
                sender = "+919800003333",
                bodyText = "",
                retrieveStatus = MmsRetrieveStatus.ERR_PERMANENT_MESSAGE_NOT_FOUND,
            )
        context.contentResolver.openOutputStream(dl3.stagedContentUri)!!.use { it.write(MmsPduCodec.encode(permanentFailPdu)) }
        coordinator.onPendingIntentResult(dl3.transferId, Activity.RESULT_OK)
        assertEquals(
            TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE,
            persistenceAdapter.readPersistedMessage(dl3.notificationMmsId)!!.deliveryStatus,
        )

        // 4. Dispatch exception -> transient retryable status
        smsGateway.throwOnNextDownload = true
        val rejected =
            coordinator.handleInboundWapPush(
                encodeNotificationInd("tx-fail-4", "+919800004444", "http://10.1.1.1/4"),
                subscriptionId = 1,
            )
        assertTrue(rejected is InboundWapPushOutcome.Rejected)
        assertEquals(4, hooks.inboundFailedEvents.size)
    }

    @Test
    fun `MmsStagedFilePruneWorker reconciles abandoned outbound and inbound transfers while preserving fresh ones`() =
        runBlocking {
            val coordinator = createCoordinator()
            val staleOutbound =
                coordinator.sendMultimediaMessage(
                    OutboundMmsRequest(recipients = listOf("+919811111111"), textBody = "Stale outbound", subscriptionId = 1),
                ) as MmsSubmissionResult.InFlight
            val staleInbound =
                coordinator.handleInboundWapPush(
                    encodeNotificationInd("tx-stale-in", "+919822222222", "http://10.1.1.1/stale"),
                    subscriptionId = 1,
                ) as InboundWapPushOutcome.DownloadStarted

            // Advance clock 45 minutes so previous transfers are stale, then start a fresh transfer
            fakeClockMs += 45L * 60L * 1_000L
            val freshOutbound =
                coordinator.sendMultimediaMessage(
                    OutboundMmsRequest(recipients = listOf("+919833333333"), textBody = "Fresh outbound", subscriptionId = 1),
                ) as MmsSubmissionResult.InFlight

            val workerHooks = RecordingLifecycleHooks()
            val result = runPruneWorker(hooks = workerHooks)

            assertEquals(2, result.outputData.getInt(MmsStagedFilePruneWorker.KEY_RECONCILED_COUNT, -1))
            assertFalse(stagingStore.exists(staleOutbound.slotId))
            assertFalse(stagingStore.exists(staleInbound.slotId))
            assertTrue(stagingStore.exists(freshOutbound.slotId))
            assertNull(journal.find(staleOutbound.transferId))
            assertNull(journal.find(staleInbound.transferId))
            assertNotNull(journal.find(freshOutbound.transferId))

            assertEquals(1, workerHooks.suspendOutboundFailedCalls)
            assertEquals(staleOutbound.mmsId, workerHooks.outboundFailedEvents.single().mmsId)
            assertEquals("+919811111111", workerHooks.outboundFailedEvents.single().recipientSummary)
            assertEquals(1, workerHooks.suspendInboundFailedCalls)
            assertEquals(staleInbound.notificationMmsId, workerHooks.inboundFailedEvents.single().mmsId)
            assertEquals("+919822222222", workerHooks.inboundFailedEvents.single().senderAddress)
            assertEquals("MMS Subject", workerHooks.inboundFailedEvents.single().subject)

            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, persistenceAdapter.readPersistedMessage(staleOutbound.mmsId)!!.messageBox)
            assertEquals(
                TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                persistenceAdapter.readPersistedMessage(staleInbound.notificationMmsId)!!.deliveryStatus,
            )
            assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, persistenceAdapter.readPersistedMessage(freshOutbound.mmsId)!!.messageBox)

            // Verify WorkManager scheduled data contains zero PII
            val scheduler = WorkManagerMmsStagedFilePruneScheduler(context)
            scheduler.scheduleOrphanPrune()
            val workInfo =
                WorkManager
                    .getInstance(context)
                    .getWorkInfosForUniqueWork(MmsStagedFilePruneWorker.UNIQUE_WORK_NAME)
                    .get()
                    .single()
            assertEquals(
                setOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS),
                workInfo.outputData.keyValueMap.keys
                    .ifEmpty { setOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS) },
            )
        }

    @Test
    fun `MmsStagedFilePruneWorker retains journal entries without custody and reconciles once custody returns`() =
        runBlocking {
            val coordinator = createCoordinator()
            val staleOutbound =
                coordinator.sendMultimediaMessage(
                    OutboundMmsRequest(recipients = listOf("+919811111111"), textBody = "Custody outbound", subscriptionId = 1),
                ) as MmsSubmissionResult.InFlight
            val staleInbound =
                coordinator.handleInboundWapPush(
                    encodeNotificationInd("tx-custody-in", "+919822222222", "http://10.1.1.1/custody"),
                    subscriptionId = 2,
                ) as InboundWapPushOutcome.DownloadStarted
            val initialInboundStatus = persistenceAdapter.readPersistedMessage(staleInbound.notificationMmsId)!!.deliveryStatus
            journal.record(MmsTransferMetadata("tx-stale-ack", MmsTransferKind.OUTBOUND_ACK, "ack-slot", 999L, 1, false, fakeClockMs))
            journal.record(MmsTransferMetadata("tx-stale-no-mms", MmsTransferKind.OUTBOUND_SEND, "no-mms-slot", 0L, 1, false, fakeClockMs))

            fakeClockMs += 45L * 60L * 1_000L

            val noCustodyGuard =
                TelephonyAccessGuard(
                    onboardingStateStore = StaticOnboardingStore(OnboardingCompletionState.Completed),
                    smsRoleController = StaticRoleController(holdsRole = false),
                )
            val workerHooks = RecordingLifecycleHooks()
            val noCustodyResult = runPruneWorker(guard = noCustodyGuard, hooks = workerHooks)

            assertEquals(0, noCustodyResult.outputData.getInt(MmsStagedFilePruneWorker.KEY_RECONCILED_COUNT, -1))
            assertTrue(workerHooks.outboundFailedEvents.isEmpty())
            assertTrue(workerHooks.inboundFailedEvents.isEmpty())
            assertNotNull("Outbound entry must be retained without custody", journal.find(staleOutbound.transferId))
            assertNotNull("Inbound entry must be retained without custody", journal.find(staleInbound.transferId))
            assertNull("OUTBOUND_ACK does not require provider reconciliation", journal.find("tx-stale-ack"))
            assertNull("Entry with mmsId <= 0 does not require provider reconciliation", journal.find("tx-stale-no-mms"))
            assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, persistenceAdapter.readPersistedMessage(staleOutbound.mmsId)!!.messageBox)
            assertEquals(initialInboundStatus, persistenceAdapter.readPersistedMessage(staleInbound.notificationMmsId)!!.deliveryStatus)

            // Restore custody and run worker again
            val custodyResult = runPruneWorker(guard = accessGuard, hooks = workerHooks)

            assertEquals(2, custodyResult.outputData.getInt(MmsStagedFilePruneWorker.KEY_RECONCILED_COUNT, -1))
            assertNull(journal.find(staleOutbound.transferId))
            assertNull(journal.find(staleInbound.transferId))
            assertEquals(1, workerHooks.outboundFailedEvents.size)
            assertEquals(1, workerHooks.inboundFailedEvents.size)
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, persistenceAdapter.readPersistedMessage(staleOutbound.mmsId)!!.messageBox)
            assertEquals(
                TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE,
                persistenceAdapter.readPersistedMessage(staleInbound.notificationMmsId)!!.deliveryStatus,
            )
        }

    @Test
    fun `MmsStagedFilePruneWorker retains journal entry when reconciliation throws and removes when already resolved`() =
        runBlocking {
            val coordinator = createCoordinator()
            val staleOutbound =
                coordinator.sendMultimediaMessage(
                    OutboundMmsRequest(recipients = listOf("+919811111111"), textBody = "Throwing outbound", subscriptionId = 1),
                ) as MmsSubmissionResult.InFlight

            fakeClockMs += 45L * 60L * 1_000L

            var shouldThrow = true
            var forceAlreadyResolved = false
            val flakyAdapter =
                object : MmsProviderPersistenceAdapter by persistenceAdapter {
                    override fun reconcileAbandonedTransfer(
                        mmsId: Long,
                        isOutbound: Boolean,
                    ): Boolean {
                        if (shouldThrow) {
                            throw IllegalStateException("Transient provider failure")
                        }
                        if (forceAlreadyResolved) {
                            return false
                        }
                        return persistenceAdapter.reconcileAbandonedTransfer(mmsId, isOutbound)
                    }
                }
            val workerHooks = RecordingLifecycleHooks()
            val throwingResult = runPruneWorker(adapter = flakyAdapter, hooks = workerHooks)

            assertEquals(0, throwingResult.outputData.getInt(MmsStagedFilePruneWorker.KEY_RECONCILED_COUNT, -1))
            assertTrue(workerHooks.outboundFailedEvents.isEmpty())
            assertNotNull("Journal entry must be retained when reconciliation throws", journal.find(staleOutbound.transferId))

            // When reconciliation returns false without throwing (already completed/deleted), entry is removed
            shouldThrow = false
            forceAlreadyResolved = true
            val resolvedResult = runPruneWorker(adapter = flakyAdapter, hooks = workerHooks)

            assertEquals(0, resolvedResult.outputData.getInt(MmsStagedFilePruneWorker.KEY_RECONCILED_COUNT, -1))
            assertTrue(workerHooks.outboundFailedEvents.isEmpty())
            assertNull("Journal entry must be removed when row is already resolved", journal.find(staleOutbound.transferId))
        }

    @Test
    fun `DefaultMmsTransferLifecycleHooks enforces privacy filter, dispatches notifications, and refreshes inbox`() =
        kotlinx.coroutines.test.runTest {
            val notifications = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            var allowNotification = false
            val hooks =
                DefaultMmsTransferLifecycleHooks(
                    notificationDispatcher = notifications,
                    backgroundInboxSorter = sorter,
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = null,
                            notificationDispatcher = notifications,
                            backgroundInboxSorter = sorter,
                            notificationAllowPredicate = { _, _, _ -> allowNotification },
                            isUserUnlocked = { true },
                        ),
                )
            val coordinator = createCoordinator(hooks = hooks)

            // Vaulted/filtered inbound MMS -> notification suppressed, inbox still refreshed
            val dl =
                coordinator.handleInboundWapPushSuspend(
                    encodeNotificationInd("tx-hook-1", "+919844444444", "http://10.1.1.1/hook"),
                    subscriptionId = 1,
                ) as InboundWapPushOutcome.DownloadStarted
            context.contentResolver.openOutputStream(dl.stagedContentUri)!!.use {
                it.write(MmsPduCodec.encode(buildRetrieveConf("tx-hook-1", "+919844444444", "Private MMS")))
            }
            coordinator.onPendingIntentResultSuspend(dl.transferId, Activity.RESULT_OK)
            assertEquals(0, notifications.incomingMmsCalls.size)
            assertEquals(1, sorter.refreshCalls)

            // Allowed inbound MMS -> notification posted
            allowNotification = true
            val dlAllowed =
                coordinator.handleInboundWapPushSuspend(
                    encodeNotificationInd("tx-hook-2", "+919855555555", "http://10.1.1.1/hook2"),
                    subscriptionId = 2,
                ) as InboundWapPushOutcome.DownloadStarted
            context.contentResolver.openOutputStream(dlAllowed.stagedContentUri)!!.use {
                it.write(MmsPduCodec.encode(buildRetrieveConf("tx-hook-2", "+919855555555", "Public MMS")))
            }
            coordinator.onPendingIntentResultSuspend(dlAllowed.transferId, Activity.RESULT_OK)
            assertEquals(1, notifications.incomingMmsCalls.size)
            assertEquals(2, sorter.refreshCalls)

            // Outbound send failure -> failed-message notification posted
            val out =
                coordinator.sendMultimediaMessage(
                    OutboundMmsRequest(recipients = listOf("+919866666666"), textBody = "Fail test", subscriptionId = 1),
                ) as MmsSubmissionResult.InFlight
            coordinator.onPendingIntentResultSuspend(out.transferId, MmsErrorMapper.MMS_ERROR_UNABLE_CONNECT_MMS)
            assertEquals(1, notifications.failedMessageCalls.size)
            assertEquals("+919866666666", notifications.failedMessageCalls.single().second)
            assertEquals(3, sorter.refreshCalls)
        }

    @Test
    fun `deferred inbound MMS triggers lifecycle hook, privacy-filtered notification with OTP metadata, and inbox refresh`() =
        kotlinx.coroutines.test.runTest {
            val notifications = RecordingNotificationDispatcher()
            val sorter = RecordingInboxSorter()
            val observedDeferredEvents = mutableListOf<com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDeferredEvent>()
            var allowNotification = true
            val defaultHooks =
                DefaultMmsTransferLifecycleHooks(
                    notificationDispatcher = notifications,
                    backgroundInboxSorter = sorter,
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = null,
                            notificationDispatcher = notifications,
                            backgroundInboxSorter = sorter,
                            notificationAllowPredicate = { _, _, _ -> allowNotification },
                            preferenceReader = TelephonyMetadataPreferenceReader.fixed(otpClipboardAutoClearSeconds = 60),
                            isUserUnlocked = { true },
                        ),
                )
            val observingHooks =
                object : MmsTransferLifecycleHooks by defaultHooks {
                    override fun onInboundMmsDeferred(
                        event: com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDeferredEvent,
                    ) {
                        observedDeferredEvents += event
                        defaultHooks.onInboundMmsDeferred(event)
                    }

                    override suspend fun onInboundMmsDeferredSuspend(
                        event: com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDeferredEvent,
                    ) {
                        observedDeferredEvents += event
                        defaultHooks.onInboundMmsDeferredSuspend(event)
                    }
                }
            val coordinator = createCoordinator(hooks = observingHooks)

            // 1. Deferred inbound MMS (autoDownload = false) when allowed -> hook invoked, notification posted, inbox refreshed
            val deferred =
                coordinator.handleInboundWapPushSuspend(
                    rawPduBytes = encodeNotificationInd("tx-deferred-1", "+919877771111", "http://10.1.1.1/deferred1"),
                    subscriptionId = 1,
                    autoDownload = false,
                ) as InboundWapPushOutcome.DownloadStarted

            val expectedUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, deferred.notificationMmsId)
            assertEquals(1, observedDeferredEvents.size)
            assertEquals(expectedUri, observedDeferredEvents.single().mmsUri)
            assertEquals("+919877771111", observedDeferredEvents.single().senderAddress)
            assertEquals(1, notifications.incomingMmsCalls.size)
            assertEquals(expectedUri, notifications.incomingMmsCalls.single().first)
            assertTrue(
                "Deferred inbound MMS notification must set retryableDownloadPending = true",
                notifications.incomingMmsCalls.single().second,
            )
            assertEquals(60, notifications.capturedOtpMetadata.single().clipboardAutoClearSeconds)
            assertEquals(1, sorter.refreshCalls)

            // 2. Deferred inbound MMS when suppressed by Vault privacy filter -> hook & inbox refresh still run, no notification
            allowNotification = false
            val deferredVaulted =
                coordinator.handleInboundWapPushSuspend(
                    rawPduBytes = encodeNotificationInd("tx-deferred-2", "+919877772222", "http://10.1.1.1/deferred2"),
                    subscriptionId = 2,
                    autoDownload = false,
                ) as InboundWapPushOutcome.DownloadStarted

            val expectedVaultedUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, deferredVaulted.notificationMmsId)
            assertEquals(2, observedDeferredEvents.size)
            assertEquals(expectedVaultedUri, observedDeferredEvents.last().mmsUri)
            assertEquals(1, notifications.incomingMmsCalls.size)
            assertEquals(2, sorter.refreshCalls)
        }

    private suspend fun runPruneWorker(
        guard: TelephonyAccessGuard = accessGuard,
        adapter: MmsProviderPersistenceAdapter = persistenceAdapter,
        hooks: MmsTransferLifecycleHooks = NoOpMmsTransferLifecycleHooks,
    ): ListenableWorker.Result.Success {
        MmsStagedFilePruneWorker.testAccessGuardOverride = guard
        MmsStagedFilePruneWorker.testPersistenceAdapterOverride = adapter
        MmsStagedFilePruneWorker.testLifecycleHooksOverride = hooks
        MmsStagedFilePruneWorker.testTransferJournalOverride = journal
        MmsStagedFilePruneWorker.testClockEpochMsOverride = { fakeClockMs }
        val worker =
            TestListenableWorkerBuilder<MmsStagedFilePruneWorker>(context)
                .setInputData(workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS))
                .build()
        return worker.doWork() as ListenableWorker.Result.Success
    }

    private fun createCoordinator(hooks: MmsTransferLifecycleHooks = NoOpMmsTransferLifecycleHooks): DefaultMmsTransportCoordinator =
        DefaultMmsTransportCoordinator(
            context = context,
            accessGuard = accessGuard,
            carrierConfigResolver = AndroidMmsCarrierConfigResolver(smsGateway),
            attachmentPreparer = MmsAttachmentPreparer(),
            stagingStore = stagingStore,
            pruneScheduler =
                object : MmsStagedFilePruneScheduler {
                    override fun scheduleOrphanPrune(
                        initialDelayMinutes: Long,
                        maxAgeMillis: Long,
                    ) = Unit
                },
            persistenceAdapter = persistenceAdapter,
            smsManagerGateway = smsGateway,
            logger = PrivacySafeLogger(),
            clockEpochMs = { fakeClockMs },
            transferJournal = journal,
            lifecycleHooks = hooks,
        )

    private fun clearJournalAndStaging() {
        context
            .getSharedPreferences(SharedPreferencesMmsTransferJournal.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
    }

    private fun assertPendingIntentHasNoPii(
        pendingIntent: PendingIntent,
        forbiddenValues: List<String>,
    ) {
        val savedIntent = Shadows.shadowOf(pendingIntent).savedIntent
        assertNotNull(savedIntent)
        val extrasDump =
            savedIntent.extras
                ?.keySet()
                ?.joinToString(" ") { key -> "$key=${savedIntent.extras?.get(key)}" }
                .orEmpty()
        val dataString = savedIntent.dataString.orEmpty()
        for (forbidden in forbiddenValues) {
            assertFalse("PendingIntent extras leaked PII: $forbidden", extrasDump.contains(forbidden, ignoreCase = true))
            assertFalse("PendingIntent data URI leaked PII: $forbidden", dataString.contains(forbidden, ignoreCase = true))
        }
    }

    private fun assertJournalHasNoPii(forbiddenValues: List<String>) {
        val allRaw =
            context
                .getSharedPreferences(SharedPreferencesMmsTransferJournal.PREFS_NAME, Context.MODE_PRIVATE)
                .all
                .entries
                .joinToString(" ") { "${it.key}=${it.value}" }
        for (forbidden in forbiddenValues) {
            assertFalse("Transfer journal leaked PII: $forbidden", allRaw.contains(forbidden, ignoreCase = true))
        }
    }

    private fun encodeNotificationInd(
        txId: String,
        sender: String,
        contentLocation: String,
    ): ByteArray =
        MmsPduCodec.encode(
            NotificationIndPdu(
                transactionId = txId,
                from = MmsAddress(sender),
                subject = MmsEncodedText("MMS Subject"),
                messageSizeBytes = 1024L,
                expirySeconds = 86_400L,
                contentLocation = contentLocation,
            ),
        )

    private fun buildRetrieveConf(
        txId: String?,
        sender: String,
        bodyText: String,
        retrieveStatus: MmsRetrieveStatus = MmsRetrieveStatus.OK,
    ): RetrieveConfPdu =
        RetrieveConfPdu(
            transactionId = txId,
            messageId = "msg-${txId ?: "cold"}",
            dateEpochSeconds = fakeClockMs / 1000L,
            from = MmsAddress(sender),
            to = listOf(MmsAddress("+919899001122")),
            subject = MmsEncodedText("MMS Subject"),
            retrieveStatus = retrieveStatus,
            contentType =
                WspContentType(
                    mimeType = WspContentTypeCodec.MIME_MULTIPART_RELATED,
                    typeParam = WspContentTypeCodec.MIME_SMIL,
                    startParam = "<smil>",
                ),
            parts = SmilDocumentBuilder.assembleMultipartRelatedParts(textBody = bodyText, attachments = emptyList()),
        )

    private class RecordingLifecycleHooks : MmsTransferLifecycleHooks {
        val completedEvents = mutableListOf<InboundMmsCompletedEvent>()
        val inboundFailedEvents = mutableListOf<InboundMmsDownloadFailedEvent>()
        val outboundFailedEvents = mutableListOf<OutboundMmsFailedEvent>()
        var suspendInboundFailedCalls = 0
        var suspendOutboundFailedCalls = 0

        override fun onInboundMmsCompleted(event: InboundMmsCompletedEvent) {
            completedEvents += event
        }

        override fun onInboundMmsDownloadFailed(event: InboundMmsDownloadFailedEvent) {
            inboundFailedEvents += event
        }

        override suspend fun onInboundMmsDownloadFailedSuspend(event: InboundMmsDownloadFailedEvent) {
            suspendInboundFailedCalls++
            inboundFailedEvents += event
        }

        override fun onOutboundMmsFailed(event: OutboundMmsFailedEvent) {
            outboundFailedEvents += event
        }

        override suspend fun onOutboundMmsFailedSuspend(event: OutboundMmsFailedEvent) {
            suspendOutboundFailedCalls++
            outboundFailedEvents += event
        }
    }

    private class RecordingNotificationDispatcher : SmsNotificationDispatcher {
        val incomingMmsCalls = mutableListOf<Pair<Uri?, Boolean>>()
        val capturedOtpMetadata = mutableListOf<OtpNotificationMetadata>()
        val failedMessageCalls = mutableListOf<Pair<Uri?, String>>()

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
        ) {
            incomingMmsCalls += mmsUri to retryableDownloadPending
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
        ) {
            incomingMmsCalls += mmsUri to retryableDownloadPending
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
        ) {
            incomingMmsCalls += mmsUri to retryableDownloadPending
            capturedOtpMetadata += otpMetadata
        }

        override fun notifyFailedMessage(
            messageUri: Uri?,
            recipient: String,
        ) {
            failedMessageCalls += messageUri to recipient
        }
    }

    private class RecordingInboxSorter : BackgroundInboxSorter {
        var refreshCalls = 0
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow<InboxSortingState>(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() {
            refreshCalls++
        }
    }

    private class StaticOnboardingStore(
        initial: OnboardingCompletionState,
    ) : OnboardingStateStore {
        private val flow = MutableStateFlow(initial)
        override val completionState: StateFlow<OnboardingCompletionState> = flow

        override fun completionStateSync(): OnboardingCompletionState = flow.value

        override suspend fun markOnboardingCompleted() {
            flow.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() {
            flow.value = OnboardingCompletionState.Incomplete
        }
    }

    private class StaticRoleController(
        private val holdsRole: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = holdsRole

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.SETTINGS")
    }

    private class ResilienceRecordingGateway(
        private val context: Context,
    ) : MmsSmsManagerGateway {
        data class SentCall(
            val subscriptionId: Int,
            val contentUri: Uri,
            val locationUrl: String?,
            val capturedPduBytes: ByteArray,
            val sentIntent: PendingIntent?,
        )

        data class DownloadCall(
            val subscriptionId: Int,
            val locationUrl: String,
            val contentUri: Uri,
            val downloadedIntent: PendingIntent?,
        )

        val sentCalls = mutableListOf<SentCall>()
        val downloadCalls = mutableListOf<DownloadCall>()
        var throwOnNextDownload = false

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle = Bundle()

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            val bytes = context.contentResolver.openInputStream(contentUri)!!.use { it.readBytes() }
            sentCalls += SentCall(subscriptionId, contentUri, locationUrl, bytes, sentIntent)
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) {
            if (throwOnNextDownload) {
                throwOnNextDownload = false
                error("Simulated download dispatch failure")
            }
            downloadCalls += DownloadCall(subscriptionId, locationUrl, contentUri, downloadedIntent)
        }
    }

    class ResilienceFakeMmsProvider : ContentProvider() {
        private val mmsRows = LinkedHashMap<Long, ContentValues>()
        private val addrRows = mutableListOf<ContentValues>()
        private val partRows = LinkedHashMap<Long, ContentValues>()
        private val partFiles = LinkedHashMap<Long, File>()
        private var nextMmsId = 100L
        private var nextPartId = 500L
        private var blobDir: File? = null

        fun reset(cacheDir: File) {
            mmsRows.clear()
            addrRows.clear()
            partRows.clear()
            partFiles.values.forEach { it.delete() }
            partFiles.clear()
            nextMmsId = 100L
            nextPartId = 500L
            blobDir = File(cacheDir, "fake_resilience_mms_parts").apply { mkdirs() }
        }

        override fun onCreate(): Boolean = true

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? {
            val copy = ContentValues(values ?: ContentValues())
            val segments = uri.pathSegments
            return when {
                segments.isEmpty() -> {
                    val id = nextMmsId++
                    copy.put(BaseColumns._ID, id)
                    mmsRows[id] = copy
                    ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, id)
                }
                segments.size == 2 && segments[1] == "addr" -> {
                    addrRows += copy
                    uri
                }
                segments.size == 2 && segments[1] == "part" -> {
                    val partId = nextPartId++
                    copy.put(BaseColumns._ID, partId)
                    partRows[partId] = copy
                    partFiles[partId] = File(blobDir ?: context!!.cacheDir, "part_$partId.bin")
                    Uri.parse("content://mms/part/$partId")
                }
                else -> null
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val updates = values ?: return 0
            val id = uri.pathSegments.singleOrNull()?.toLongOrNull() ?: return 0
            val row = mmsRows[id] ?: return 0
            row.putAll(updates)
            return 1
        }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val id = uri.pathSegments.singleOrNull()?.toLongOrNull() ?: return 0
            return if (mmsRows.remove(id) != null) 1 else 0
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val segments = uri.pathSegments
            val rows =
                when {
                    segments.size == 1 && segments[0].toLongOrNull() != null ->
                        listOfNotNull(mmsRows[segments[0].toLong()])
                    segments.size == 2 && segments[1] == "addr" ->
                        addrRows.filter { it.getAsLong(Telephony.Mms.Addr.MSG_ID) == segments[0].toLong() }
                    segments.size == 2 && segments[1] == "part" ->
                        partRows.values.filter { it.getAsLong(Telephony.Mms.Part.MSG_ID) == segments[0].toLong() }
                    else -> emptyList()
                }
            val cols = projection ?: arrayOf(BaseColumns._ID)
            val cursor = MatrixCursor(cols)
            for (row in rows) {
                cursor.addRow(cols.map { col -> row.get(col) }.toTypedArray())
            }
            return cursor
        }

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? {
            val partId = uri.lastPathSegment?.toLongOrNull() ?: return null
            val file = partFiles[partId] ?: return null
            if (!file.exists()) file.createNewFile()
            val pfdMode =
                if (mode.contains('w')) {
                    ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
                } else {
                    ParcelFileDescriptor.MODE_READ_ONLY
                }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun getType(uri: Uri): String? = null
    }
}
