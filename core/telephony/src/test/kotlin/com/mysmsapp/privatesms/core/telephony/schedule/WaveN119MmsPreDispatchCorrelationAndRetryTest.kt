package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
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
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.NormalizedMessageTimestamps
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.codec.DeliveryIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsCharset
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsMessageType
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsPduCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.NotificationIndPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.RetrieveConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendConfPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.SendReqPdu
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsAddress
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.persistence.PersistedMmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsCompletedEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN119MmsPreDispatchCorrelationAndRetryTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var filesRoot: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var attachmentStore: ScheduledMmsAttachmentStore
    private lateinit var stagingStore: MmsPduStagingStore
    private lateinit var persistenceAdapter: InMemoryMmsPersistenceAdapter
    private lateinit var smsGateway: CallbackAwareMmsSmsManagerGateway
    private lateinit var inboxSorter: CountingInboxSorter
    private lateinit var mmsCoordinator: DefaultMmsTransportCoordinator
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var hookScope: CoroutineScope

    private val smsRoleHeld = AtomicBoolean(true)
    private val failCorrelationWrite = AtomicBoolean(false)
    private val outcomeJobs = mutableListOf<Job>()
    private val nowBase = 1_750_000_000_000L

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        filesRoot = File(context.filesDir, "wave_n119_test_${UUID.randomUUID()}").apply { mkdirs() }
        dbFile = File(context.cacheDir, "wave_n119_test_${UUID.randomUUID()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val attachmentCrypto =
            TinkStreamingAttachmentCrypto(
                appFilesDir = filesRoot,
                keyWrapper = PassThroughMasterKeyWrapper(),
            )
        attachmentStore = ScheduledMmsAttachmentStore(attachmentCrypto)
        stagingStore =
            MmsPduStagingStore(
                context = context,
                uriResolver = { _, file -> Uri.fromFile(file) },
                clockEpochMs = { nowBase },
            )
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
        persistenceAdapter = InMemoryMmsPersistenceAdapter()
        smsGateway = CallbackAwareMmsSmsManagerGateway()
        inboxSorter = CountingInboxSorter()
        hookScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        outcomeJobs.clear()
        smsRoleHeld.set(true)
        failCorrelationWrite.set(false)

        val smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = smsRoleHeld.get()

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val onboardingStore =
            object : OnboardingStateStore {
                private val state = MutableStateFlow(OnboardingCompletionState.Completed)
                override val completionState: StateFlow<OnboardingCompletionState> = state

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val accessGuard = TelephonyAccessGuard(onboardingStore, smsRoleController)
        val lifecycleHooks =
            object : MmsTransferLifecycleHooks {
                override fun onOutboundMmsCompleted(event: OutboundMmsCompletedEvent) {
                    outcomeJobs +=
                        hookScope.launch {
                            dispatcher.onMmsTransferOutcome(
                                mmsId = event.mmsId,
                                succeeded = true,
                                nowEpochMillis = event.completedAtEpochMs,
                            )
                        }
                }
            }

        mmsCoordinator =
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
                logger = NoOpAppLogger,
                clockEpochMs = { nowBase + 60_000L },
                lifecycleHooks = lifecycleHooks,
            )

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val notificationHelper = ScheduleNotificationHelper(context)
        val providerStore = TelephonySmsProviderStore(context, inboxSorter)
        val smsRadioTransport =
            object : SmsRadioTransport {
                override fun sendSinglePart(
                    subId: Int?,
                    recipientAddress: String,
                    text: String,
                    sentIntent: PendingIntent,
                ) = Unit

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) = Unit
            }

        val daoProvider =
            Provider<ScheduledMessageLedgerDao> {
                InterceptingLedgerDao(
                    delegate = database.scheduledMessageLedgerDao(),
                    failCorrelationWrite = failCorrelationWrite,
                )
            }

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = daoProvider,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                mmsTransportCoordinatorProvider = Provider { mmsCoordinator },
                scheduledMmsAttachmentStore = attachmentStore,
                mmsProviderPersistenceAdapterProvider = Provider { persistenceAdapter },
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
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
                ledgerDaoProvider = daoProvider,
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        hookScope.cancel()
        stagingStore.stagingDirectory().listFiles()?.forEach { it.delete() }
        database.close()
        dbFile.delete()
        filesRoot.deleteRecursively()
    }

    @Test
    fun fastSynchronousActionMmsSentMarksSentSchedulesRecurringOccurrenceAndDeletesStagedAttachments() =
        runTest {
            val due = nowBase + 60_000L
            val bundle =
                scheduleTestMms(
                    dueEpochMillis = due,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                )
            val stagedFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)
            assertTrue(stagedFile.exists())

            var observedCorrelationBeforeRadioSend: Long? = null
            smsGateway.onSend = { _, _, sentIntent ->
                // Verify providerMmsId is already committed in SQLCipher before radio dispatch.
                val inFlightRow =
                    runBlocking {
                        database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
                    }
                observedCorrelationBeforeRadioSend = inFlightRow.message.providerMmsId

                // Fire ACTION_MMS_SENT synchronously inside smsManagerGateway.sendMultimediaMessage.
                val intent = Shadows.shadowOf(sentIntent).savedIntent
                val transferId = intent.getStringExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_ID)!!
                val sendConfBytes =
                    MmsPduCodec.encode(
                        SendConfPdu(
                            transactionId = "tx-fast",
                            responseStatus = MmsResponseStatus.OK,
                            messageId = "msg-fast-1",
                        ),
                    )
                mmsCoordinator.onPendingIntentResult(
                    transferId = transferId,
                    resultCode = Activity.RESULT_OK,
                    responseData = sendConfBytes,
                    httpStatusCode = 200,
                )
            }

            val dispatched = dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due)
            assertTrue(dispatched)
            outcomeJobs.forEach { it.join() }

            assertNotNull("providerMmsId must be persisted before radio dispatch", observedCorrelationBeforeRadioSend)
            val completed = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENT.name, completed.message.state)
            assertFalse("Staged attachment must be deleted after fast SENT outcome", stagedFile.exists())

            val allScheduled = database.scheduledMessageLedgerDao().getAllWithParts()
            val recurringNext =
                allScheduled.filter {
                    it.message.scheduleUuid != bundle.message.scheduleUuid &&
                        it.message.state == ScheduledMessageState.SCHEDULED.name
                }
            assertEquals("Recurring next MMS occurrence must be scheduled", 1, recurringNext.size)
            assertTrue(recurringNext.single().message.isMms)
            assertEquals(1, recurringNext.single().orderedAttachments.size)
        }

    @Test
    fun correlationPersistenceFailureSkipsSmsManagerCleansStagedSlotAndMarksMmsOutboxRowFailed() =
        runTest {
            val due = nowBase + 60_000L
            val bundle = scheduleTestMms(dueEpochMillis = due)
            val stagedAttachmentFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)
            failCorrelationWrite.set(true)

            val dispatched = dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due)
            assertFalse(dispatched)

            assertEquals("SmsManager must NOT be called when correlation write fails", 0, smsGateway.sentCalls.size)
            val remainingStagedPdus = stagingStore.stagingDirectory().listFiles().orEmpty()
            assertTrue("Staged PDU slot must be cleaned up on correlation failure", remainingStagedPdus.isEmpty())
            assertEquals(1, persistenceAdapter.insertCount.get())
            val persistedRow = persistenceAdapter.rows.values.single()
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, persistedRow.messageBox)
            assertTrue(persistenceAdapter.markOutboundFailedCalls.contains(persistedRow.mmsId))

            val updated = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, updated.message.state)
            assertNull(updated.message.providerMmsId)
            assertTrue("Encrypted attachment must remain for user retry", stagedAttachmentFile.exists())
        }

    @Test
    fun reconcileInFlightRadioMessagesMarksLinkedMmsOutboxRowFailedOnTimeoutAndReboot() =
        runTest {
            val due = nowBase + 60_000L
            val timedOutBundle = scheduleTestMms(dueEpochMillis = due, recipient = "+15550001111")

            assertTrue(dispatcher.dispatchDueMessage(timedOutBundle.message.scheduleUuid, nowEpochMillis = due))
            val timedOutMmsId =
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(timedOutBundle.message.scheduleUuid)!!
                    .message.providerMmsId!!
            assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, persistenceAdapter.rows[timedOutMmsId]!!.messageBox)

            val refreshesBeforeTimeout = inboxSorter.refreshCount.get()
            coordinator.reconcileAll(
                reason = ReconcileReason.APP_STARTUP,
                nowEpochMillis = due + DirectBootScheduleCoordinator.RADIO_CALLBACK_GRACE_WINDOW_MILLIS + 1_000L,
            )
            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(timedOutBundle.message.scheduleUuid)!!
                    .message.state,
            )
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, persistenceAdapter.rows[timedOutMmsId]!!.messageBox)
            assertTrue(inboxSorter.refreshCount.get() > refreshesBeforeTimeout)

            val rebootDue = due + DirectBootScheduleCoordinator.RADIO_CALLBACK_GRACE_WINDOW_MILLIS + 10_000L
            val rebootBundle = scheduleTestMms(dueEpochMillis = rebootDue, recipient = "+15550002222")
            assertTrue(dispatcher.dispatchDueMessage(rebootBundle.message.scheduleUuid, nowEpochMillis = rebootDue))
            val rebootMmsId =
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(rebootBundle.message.scheduleUuid)!!
                    .message.providerMmsId!!
            assertEquals(Telephony.Mms.MESSAGE_BOX_OUTBOX, persistenceAdapter.rows[rebootMmsId]!!.messageBox)

            val refreshesBeforeReboot = inboxSorter.refreshCount.get()
            coordinator.reconcileAll(
                reason = ReconcileReason.BOOT_COMPLETED,
                nowEpochMillis = rebootDue + 5_000L,
            )
            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(rebootBundle.message.scheduleUuid)!!
                    .message.state,
            )
            assertEquals(Telephony.Mms.MESSAGE_BOX_FAILED, persistenceAdapter.rows[rebootMmsId]!!.messageBox)
            assertTrue(inboxSorter.refreshCount.get() > refreshesBeforeReboot)
        }

    @Test
    fun retryFailedMmsReusesExistingProviderMmsIdAndPersistsNewTransferIdBeforeRadioDispatch() =
        runTest {
            val due = nowBase + 60_000L
            val bundle = scheduleTestMms(dueEpochMillis = due)
            val stagedFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)

            assertTrue(dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due))
            val initialRow = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            val originalMmsId = initialRow.message.providerMmsId!!
            val originalTransferId = initialRow.message.mmsTransferId!!
            assertEquals(1, persistenceAdapter.insertCount.get())

            // Simulate carrier failure.
            persistenceAdapter.markOutboundFailed(originalMmsId)
            dispatcher.onMmsTransferOutcome(mmsId = originalMmsId, succeeded = false, nowEpochMillis = due + 1_000L)

            var observedTransferIdBeforeRetryDispatch: String? = null
            var expectedTransferIdFromPendingIntent: String? = null
            smsGateway.onSend = { _, _, sentIntent ->
                val intent = Shadows.shadowOf(sentIntent).savedIntent
                expectedTransferIdFromPendingIntent = intent.getStringExtra(MmsTransferResultReceiver.EXTRA_TRANSFER_ID)
                observedTransferIdBeforeRetryDispatch =
                    runBlocking {
                        database
                            .scheduledMessageLedgerDao()
                            .getWithParts(bundle.message.scheduleUuid)!!
                            .message.mmsTransferId
                    }
            }

            val retriedCount = dispatcher.retryFailedParts(bundle.message.scheduleUuid, nowEpochMillis = due + 2_000L)
            assertEquals(1, retriedCount)
            assertEquals("Retry must NOT insert a second Telephony.Mms row", 1, persistenceAdapter.insertCount.get())
            assertEquals(listOf(originalMmsId), persistenceAdapter.resetToOutboxCalls)
            assertNotNull(expectedTransferIdFromPendingIntent)
            assertEquals(expectedTransferIdFromPendingIntent, observedTransferIdBeforeRetryDispatch)
            assertNotEquals(originalTransferId, observedTransferIdBeforeRetryDispatch)

            val retriedRow = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(originalMmsId, retriedRow.message.providerMmsId)
            assertEquals(expectedTransferIdFromPendingIntent, retriedRow.message.mmsTransferId)

            dispatcher.onMmsTransferOutcome(mmsId = originalMmsId, succeeded = true, nowEpochMillis = due + 3_000L)
            assertFalse("Staged file should be deleted after retry succeeds", stagedFile.exists())
        }

    @Test
    fun retryFailedMmsWithNullProviderMmsIdFallsBackToSubmitClaimedMmsAndCreatesSingleRow() =
        runTest {
            val due = nowBase + 60_000L
            val bundle = scheduleTestMms(dueEpochMillis = due)

            // Initial dispatch fails before provider persistence because SMS role is not held.
            smsRoleHeld.set(false)
            assertFalse(dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due))
            val failedRow = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, failedRow.message.state)
            assertNull(failedRow.message.providerMmsId)
            assertEquals(0, persistenceAdapter.insertCount.get())

            // Restore SMS role and retry; should fall back to submitClaimedMmsLocked and create 1 provider row.
            smsRoleHeld.set(true)
            var persistedMmsIdBeforeDispatch: Long? = null
            smsGateway.onSend = { _, _, _ ->
                persistedMmsIdBeforeDispatch =
                    runBlocking {
                        database
                            .scheduledMessageLedgerDao()
                            .getWithParts(bundle.message.scheduleUuid)!!
                            .message.providerMmsId
                    }
            }

            val retriedCount = dispatcher.retryFailedParts(bundle.message.scheduleUuid, nowEpochMillis = due + 2_000L)
            assertEquals(1, retriedCount)
            assertEquals(1, persistenceAdapter.insertCount.get())
            assertTrue(persistenceAdapter.resetToOutboxCalls.isEmpty())
            assertNotNull(persistedMmsIdBeforeDispatch)

            val retriedRow = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(persistedMmsIdBeforeDispatch, retriedRow.message.providerMmsId)
            assertNotNull(retriedRow.message.mmsTransferId)
        }

    private suspend fun scheduleTestMms(
        dueEpochMillis: Long,
        recipient: String = "+15550009999",
        recurrenceRule: String? = null,
    ) = dispatcher.scheduleMmsMessage(
        conversationId = 200L,
        recipientAddresses = listOf(recipient),
        recipientDisplayName = "Test Contact",
        bodyText = "Scheduled MMS payload",
        mmsSubject = "Subject",
        attachments =
            listOf(
                DraftMmsAttachment(
                    uri = "content://picker/n119",
                    contentType = "text/plain",
                    displayName = "note.txt",
                    sizeBytes = 12L,
                ),
            ),
        attachmentUriLoader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "text/plain",
                        bytes = "hello-n119!!".encodeToByteArray(),
                        filename = "note.txt",
                    )
            },
        scheduledForEpochMillis = dueEpochMillis,
        nowEpochMillis = nowBase,
        recurrenceRule = recurrenceRule,
    )

    private class PassThroughMasterKeyWrapper : MasterKeyWrapper {
        override fun wrap(
            plaintextKey: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = plaintextKey.copyOf()

        override fun unwrap(
            wrappedBlob: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = wrappedBlob.copyOf()
    }

    private class CountingInboxSorter : BackgroundInboxSorter {
        val refreshCount = AtomicInteger(0)
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() {
            refreshCount.incrementAndGet()
        }
    }

    private class InterceptingLedgerDao(
        private val delegate: ScheduledMessageLedgerDao,
        private val failCorrelationWrite: AtomicBoolean,
    ) : ScheduledMessageLedgerDao by delegate {
        override suspend fun updateMmsTransferCorrelation(
            scheduleUuid: String,
            mmsTransferId: String?,
            providerMmsId: Long?,
            updatedAtEpochMillis: Long,
        ) {
            if (failCorrelationWrite.get()) {
                throw IllegalStateException("Simulated correlation persistence failure")
            }
            delegate.updateMmsTransferCorrelation(
                scheduleUuid = scheduleUuid,
                mmsTransferId = mmsTransferId,
                providerMmsId = providerMmsId,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
    }

    private class CallbackAwareMmsSmsManagerGateway : MmsSmsManagerGateway {
        val sentCalls = mutableListOf<Uri>()
        var onSend: ((Int, Uri, PendingIntent?) -> Unit)? = null

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle = Bundle()

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            sentCalls += contentUri
            onSend?.invoke(subscriptionId, contentUri, sentIntent)
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class InMemoryMmsPersistenceAdapter : MmsProviderPersistenceAdapter {
        private val idSeq = AtomicLong(1_000L)
        val insertCount = AtomicInteger(0)
        val markOutboundFailedCalls = mutableListOf<Long>()
        val resetToOutboxCalls = mutableListOf<Long>()
        val rows = LinkedHashMap<Long, MutableMmsRow>()

        data class MutableMmsRow(
            val mmsId: Long,
            var messageBox: Int,
            val pdu: SendReqPdu,
            var subscriptionId: Int,
            var transactionId: String?,
            var now: EpochMillis,
        )

        override fun persistOutboundSendReq(
            pdu: SendReqPdu,
            encodedSizeBytes: Int,
            subscriptionId: Int,
            now: EpochMillis,
        ): Long {
            val id = idSeq.incrementAndGet()
            insertCount.incrementAndGet()
            rows[id] =
                MutableMmsRow(
                    mmsId = id,
                    messageBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
                    pdu = pdu,
                    subscriptionId = subscriptionId,
                    transactionId = pdu.transactionId,
                    now = now,
                )
            return id
        }

        override fun markOutboundSent(
            mmsId: Long,
            serverMessageId: String?,
            responseStatus: MmsResponseStatus,
            sentAt: EpochMillis,
        ): Boolean {
            val row = rows[mmsId] ?: return false
            row.messageBox = Telephony.Mms.MESSAGE_BOX_SENT
            return true
        }

        override fun markOutboundFailed(
            mmsId: Long,
            responseStatus: MmsResponseStatus?,
        ): Boolean {
            markOutboundFailedCalls += mmsId
            val row = rows[mmsId] ?: return false
            row.messageBox = Telephony.Mms.MESSAGE_BOX_FAILED
            return true
        }

        override fun resetOutboundToOutbox(
            mmsId: Long,
            subscriptionId: Int,
            transactionId: String,
            encodedSizeBytes: Int,
            now: EpochMillis,
        ): Boolean {
            resetToOutboxCalls += mmsId
            val row = rows[mmsId] ?: return false
            row.messageBox = Telephony.Mms.MESSAGE_BOX_OUTBOX
            row.subscriptionId = subscriptionId
            row.transactionId = transactionId
            row.now = now
            return true
        }

        override fun persistNotificationInd(
            pdu: NotificationIndPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
        ): Long = 0L

        override fun persistRetrievedMms(
            pdu: RetrieveConfPdu,
            subscriptionId: Int,
            receivedAt: EpochMillis,
            supersededNotificationMmsId: Long?,
        ): Long = 0L

        override fun applyDeliveryReport(pdu: DeliveryIndPdu): Int = 0

        override fun readPersistedMessage(mmsId: Long): PersistedMmsRecord? {
            val row = rows[mmsId] ?: return null
            val addresses =
                buildList {
                    row.pdu.to.forEach { add(PersistedMmsAddress(it.address, Wap209Headers.TO, it.charsetMibEnum)) }
                    row.pdu.cc.forEach { add(PersistedMmsAddress(it.address, Wap209Headers.CC, it.charsetMibEnum)) }
                    row.pdu.bcc.forEach { add(PersistedMmsAddress(it.address, Wap209Headers.BCC, it.charsetMibEnum)) }
                }
            val parts =
                row.pdu.parts.mapIndexed { idx, part ->
                    PersistedMmsPart(
                        partId = idx.toLong() + 1L,
                        contentType = part.contentType,
                        charsetMibEnum = part.charsetMibEnum,
                        contentId = part.contentId,
                        contentLocation = part.contentLocation,
                        name = part.name,
                        filename = part.filename,
                        text = null,
                        binaryBytes = part.payload,
                    )
                }
            return PersistedMmsRecord(
                mmsId = row.mmsId,
                messageBox = row.messageBox,
                messageType = MmsMessageType.SEND_REQ.wireOctet,
                subscriptionId = row.subscriptionId,
                threadId = 1L,
                transactionId = row.transactionId,
                messageId = null,
                contentLocation = null,
                subject = row.pdu.subject?.text,
                subjectCharset = row.pdu.subject?.charsetMibEnum ?: MmsCharset.MIB_UTF_8,
                deliveryStatus = null,
                responseStatus = null,
                timestamps = NormalizedMessageTimestamps(row.now, row.now),
                addresses = addresses,
                parts = parts,
            )
        }
    }

    private object NoOpAppLogger : AppLogger {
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
}
