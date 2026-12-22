package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BackupRestoredPastDueReconcileTest {
    private val fixedNow = 1_800_600_000_000L

    private lateinit var context: Context
    private lateinit var filesRoot: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var attachmentStore: ScheduledMmsAttachmentStore
    private lateinit var cancelledFallbackKeys: MutableList<String>
    private lateinit var smsSendCount: AtomicInteger
    private lateinit var mmsTransport: RecordingMmsTransport
    private lateinit var coordinator: DirectBootScheduleCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        filesRoot = File(context.filesDir, "backup_restored_reconcile_${UUID.randomUUID()}").apply { mkdirs() }
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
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
        val crypto = TinkStreamingAttachmentCrypto(filesRoot, PassThroughKeyWrapper)
        attachmentStore = ScheduledMmsAttachmentStore(crypto)
        cancelledFallbackKeys = mutableListOf()
        smsSendCount = AtomicInteger(0)
        mmsTransport = RecordingMmsTransport()
        coordinator = buildCoordinator()
    }

    @After
    fun tearDown() {
        if (database.isOpen) database.close()
        filesRoot.deleteRecursively()
    }

    @Test
    fun reconcileBackupRestored_holdsPastDueSmsAndCancelsFallbackWithoutDispatch() =
        runTest {
            val smsUuid = UUID.randomUUID().toString().lowercase()
            seedScheduledMessage(uuid = smsUuid, dueEpochMillis = fixedNow - 60_000L)

            coordinator.reconcileAll(ReconcileReason.BACKUP_RESTORED, nowEpochMillis = fixedNow)

            assertEquals(0, smsSendCount.get())
            assertTrue(
                cancelledFallbackKeys.contains("${DirectBootItemType.SCHEDULED_SMS.name}:$smsUuid"),
            )
            assertTrue(directBootIndexStore.readEntries().isEmpty())

            val updated = database.scheduledMessageLedgerDao().getWithParts(smsUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, updated.message.state)
            assertEquals(ScheduledMessagePartState.FAILED.name, updated.orderedParts.single().state)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
                updated.orderedParts.single().failureReason,
            )
        }

    @Test
    fun reconcileBackupRestored_holdsPastDueMmsAndPreservesStagedAttachments() =
        runTest {
            val mmsUuid = UUID.randomUUID().toString().lowercase()
            val staged =
                attachmentStore.stageAttachmentInputs(
                    scheduleUuid = mmsUuid,
                    inputs =
                        listOf(
                            MmsAttachmentInput(
                                contentType = "image/jpeg",
                                bytes = "MMS-RESTORED-BYTES".encodeToByteArray(),
                                filename = "restored.jpg",
                            ),
                        ),
                    nowEpochMillis = fixedNow - 120_000L,
                )
            seedScheduledMessage(
                uuid = mmsUuid,
                dueEpochMillis = fixedNow - 30_000L,
                isMms = true,
                attachments = staged,
            )

            coordinator.reconcileAll(ReconcileReason.BACKUP_RESTORED, nowEpochMillis = fixedNow)

            assertTrue(mmsTransport.requests.isEmpty())
            assertTrue(
                cancelledFallbackKeys.contains("${DirectBootItemType.SCHEDULED_SMS.name}:$mmsUuid"),
            )

            val updated = database.scheduledMessageLedgerDao().getWithParts(mmsUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, updated.message.state)
            assertEquals(ScheduledMessagePartState.FAILED.name, updated.orderedParts.single().state)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
                updated.orderedParts.single().failureReason,
            )
            assertEquals(1, updated.orderedAttachments.size)
            assertTrue(File(filesRoot, updated.orderedAttachments.single().relativeFilePath).exists())
        }

    @Test
    fun reconcileBackupRestored_holdsRecurringPastDueAndArmsFutureDueNormally() =
        runTest {
            val recurringUuid = UUID.randomUUID().toString().lowercase()
            val futureUuid = UUID.randomUUID().toString().lowercase()
            seedScheduledMessage(
                uuid = recurringUuid,
                dueEpochMillis = fixedNow - 3_600_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
            )
            seedScheduledMessage(
                uuid = futureUuid,
                dueEpochMillis = fixedNow + 3_600_000L,
            )

            coordinator.reconcileAll(ReconcileReason.BACKUP_RESTORED, nowEpochMillis = fixedNow)

            assertEquals(0, smsSendCount.get())
            val dao = database.scheduledMessageLedgerDao()
            assertEquals(2, dao.getAllWithParts().size)

            val heldRecurring = dao.getWithParts(recurringUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, heldRecurring.message.state)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
                heldRecurring.orderedParts.single().failureReason,
            )

            val armedFuture = dao.getWithParts(futureUuid)!!
            assertEquals(ScheduledMessageState.SCHEDULED.name, armedFuture.message.state)
            assertEquals(ScheduledMessagePartState.QUEUED.name, armedFuture.orderedParts.single().state)
            assertEquals(listOf(futureUuid), directBootIndexStore.readEntries().map { it.scheduleUuid })
        }

    @Test
    fun reconcileAppStartup_stillDispatchesPastDueScheduledMessage() =
        runTest {
            val smsUuid = UUID.randomUUID().toString().lowercase()
            seedScheduledMessage(uuid = smsUuid, dueEpochMillis = fixedNow - 60_000L)

            coordinator.reconcileAll(ReconcileReason.APP_STARTUP, nowEpochMillis = fixedNow)

            assertEquals(1, smsSendCount.get())
            val updated = database.scheduledMessageLedgerDao().getWithParts(smsUuid)!!
            assertEquals(ScheduledMessageState.SENDING.name, updated.message.state)
        }

    private suspend fun seedScheduledMessage(
        uuid: String,
        dueEpochMillis: Long,
        isMms: Boolean = false,
        recurrenceRule: String? = null,
        attachments: List<ScheduledMessageAttachmentEntity> = emptyList(),
    ) {
        val createdAt = fixedNow - 600_000L
        val body = "Scheduled reconciliation test"
        database.scheduledMessageLedgerDao().replaceScheduledMessageWithPartsAndAttachments(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = uuid,
                    conversationId = 15L,
                    recipientAddress = "+15550007777",
                    recipientDisplayName = "Frank",
                    bodyText = body,
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = dueEpochMillis,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = createdAt,
                    recurrenceRule = recurrenceRule,
                    isMms = isMms,
                    groupRecipientsJson = if (isMms) ScheduledMessageRecipientsCodec.encode(listOf("+15550007777")) else null,
                    attachmentCount = attachments.size,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = uuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = body.length,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = 99,
                        attemptCount = 0,
                        createdAtEpochMillis = createdAt,
                        updatedAtEpochMillis = createdAt,
                    ),
                ),
            attachments = attachments,
        )
    }

    private fun buildCoordinator(): DirectBootScheduleCoordinator {
        val exactAlarm =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val smsRadioTransport =
            object : SmsRadioTransport {
                override fun sendSinglePart(
                    subId: Int?,
                    recipientAddress: String,
                    text: String,
                    sentIntent: PendingIntent,
                ) {
                    smsSendCount.incrementAndGet()
                }

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) {
                    smsSendCount.incrementAndGet()
                }
            }
        lateinit var dispatcher: ScheduledSmsRadioDispatcher
        val coord =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarm,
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

                        override fun cancelInexactFallbackWork(uniqueKey: String) {
                            cancelledFallbackKeys += uniqueKey
                        }
                    },
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarm,
                smsRadioTransport = smsRadioTransport,
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coord },
                ioDispatcher = Dispatchers.Unconfined,
                mmsTransportCoordinatorProvider = Provider { mmsTransport },
                scheduledMmsAttachmentStore = attachmentStore,
            )
        return coord
    }

    private object PassThroughKeyWrapper : MasterKeyWrapper {
        override fun wrap(
            plaintextKey: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = plaintextKey.copyOf()

        override fun unwrap(
            wrappedBlob: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = wrappedBlob.copyOf()
    }

    private class RecordingMmsTransport : MmsTransportCoordinator {
        private val nextMmsId = AtomicLong(700L)
        val requests = mutableListOf<OutboundMmsRequest>()
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            requests += request
            val id = nextMmsId.incrementAndGet()
            return MmsSubmissionResult.InFlight(
                transferId = "tx-$id",
                mmsId = id,
                stagedContentUri = Uri.parse("content://mms/staged/$id"),
                slotId = "slot-0",
            )
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = InboundWapPushOutcome.Rejected(unusedError())

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = MmsSubmissionResult.Rejected(unusedError())

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = MmsSubmissionResult.Rejected(unusedError())

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit

        private fun unusedError(): MmsUiErrorState =
            MmsUiErrorState(
                code = MmsErrorCode.UNSPECIFIED_FAILURE,
                title = "Unused",
                userMessage = "unused",
                canRetry = false,
                recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
            )
    }
}
