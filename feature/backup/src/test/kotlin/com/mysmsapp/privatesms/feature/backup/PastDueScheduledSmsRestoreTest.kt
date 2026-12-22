package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PastDueScheduledSmsRestoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fixedNow = 1_800_500_000_000L

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var filesDir: File
    private lateinit var attachmentCrypto: TinkStreamingAttachmentCrypto
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var smsSendCount: AtomicInteger
    private lateinit var mmsTransport: RecordingMmsTransport
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var restoreStore: PersistentSmsRestoreStore

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        application
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        filesDir = tempFolder.newFolder("restore_files")
        attachmentCrypto = TinkStreamingAttachmentCrypto(filesDir, PassThroughKeyWrapper)
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = application,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        smsSendCount = AtomicInteger(0)
        mmsTransport = RecordingMmsTransport()
        coordinator = buildCoordinator()
        restoreStore =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = PrivacySafeLogger(),
                scheduleCoordinatorProvider = Provider { coordinator },
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                providerGateway = null,
                attachmentCrypto = attachmentCrypto,
                externalPreferencesContributors = emptySet(),
                clockMillis = { fixedNow },
            )
    }

    @After
    fun tearDown() {
        if (database.isOpen) database.close()
    }

    @Test
    fun pastDueSmsWithAndWithoutParts_heldInNeedsAttentionWithoutRadioDispatch() =
        runBlocking {
            val withPartsUuid = UUID.randomUUID().toString().lowercase()
            val emptyPartsUuid = UUID.randomUUID().toString().lowercase()
            val result =
                restoreStore.restorePendingScheduledSmsBatch(
                    records =
                        listOf(
                            smsRecord(uuid = withPartsUuid, scheduledFor = fixedNow - 60_000L, includePart = true),
                            smsRecord(uuid = emptyPartsUuid, scheduledFor = fixedNow, includePart = false),
                        ),
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )

            assertEquals(2, result.restoredCount)
            assertEquals(2, result.warnings.size)
            assertEquals(0, smsSendCount.get())
            assertTrue(directBootIndexStore.readEntries().isEmpty())

            val dao = database.scheduledMessageLedgerDao()
            for (uuid in listOf(withPartsUuid, emptyPartsUuid)) {
                val restored = dao.getWithParts(uuid)
                assertNotNull(restored)
                assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, restored!!.message.state)
                assertEquals(1, restored.orderedParts.size)
                val part = restored.orderedParts.single()
                assertEquals(ScheduledMessagePartState.FAILED.name, part.state)
                assertEquals(ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE, part.failureReason)
            }
        }

    @Test
    fun pastDueMmsWithAttachments_heldInNeedsAttentionAndPreservesStagedAttachmentsOnDisk() =
        runBlocking {
            val mmsUuid = UUID.randomUUID().toString().lowercase()
            val payload = "PAST-DUE-MMS-PHOTO-BYTES".encodeToByteArray()
            val (blobTable, blobSource, sha) = createEncryptedBlob(payload)
            val record =
                PendingScheduledSmsBackupRecord(
                    scheduleUuid = mmsUuid,
                    conversationId = 22L,
                    recipientAddress = "+15550004444",
                    recipientDisplayName = "Dana",
                    bodyText = "Photo from yesterday",
                    scheduledForEpochMillis = fixedNow - 120_000L,
                    createdAtEpochMillis = fixedNow - 300_000L,
                    updatedAtEpochMillis = fixedNow - 300_000L,
                    isMms = true,
                    mmsSubject = "Trip",
                    groupRecipients = listOf("+15550004444"),
                    attachmentCount = 1,
                    attachments =
                        listOf(
                            PendingScheduledMmsAttachmentBackupRecord(
                                sortOrder = 0,
                                contentType = "image/jpeg",
                                displayName = "photo.jpg",
                                blobSha256 = sha,
                            ),
                        ),
                )

            val result =
                restoreStore.restorePendingScheduledSmsBatch(
                    records = listOf(record),
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = blobTable,
                    blobSource = blobSource,
                )

            assertEquals(1, result.restoredCount)
            assertEquals(1, result.attachmentsRestored)
            assertEquals(0, result.missingAttachments)
            assertEquals(1, result.warnings.size)
            assertTrue(mmsTransport.requests.isEmpty())

            val restored = database.scheduledMessageLedgerDao().getWithParts(mmsUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, restored.message.state)
            assertEquals(1, restored.orderedParts.size)
            assertEquals(ScheduledMessagePartState.FAILED.name, restored.orderedParts.single().state)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
                restored.orderedParts.single().failureReason,
            )
            assertEquals(1, restored.orderedAttachments.size)
            val stagedFile = File(filesDir, restored.orderedAttachments.single().relativeFilePath)
            assertTrue("Staged attachment file must remain on disk for manual retry", stagedFile.exists())
        }

    @Test
    fun pastDueMmsWithMissingAttachments_remainsFailedWithStagedAttachmentUnavailable() =
        runBlocking {
            val mmsUuid = UUID.randomUUID().toString().lowercase()
            val record =
                PendingScheduledSmsBackupRecord(
                    scheduleUuid = mmsUuid,
                    conversationId = 23L,
                    recipientAddress = "+15550005555",
                    recipientDisplayName = "Eve",
                    bodyText = "Missing media",
                    scheduledForEpochMillis = fixedNow - 120_000L,
                    createdAtEpochMillis = fixedNow - 300_000L,
                    updatedAtEpochMillis = fixedNow - 300_000L,
                    isMms = true,
                    attachmentCount = 1,
                    attachments =
                        listOf(
                            PendingScheduledMmsAttachmentBackupRecord(
                                sortOrder = 0,
                                contentType = "image/jpeg",
                                displayName = "missing.jpg",
                                blobSha256 = "f".repeat(64),
                            ),
                        ),
                )

            val result =
                restoreStore.restorePendingScheduledSmsBatch(
                    records = listOf(record),
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )

            assertEquals(1, result.restoredCount)
            assertEquals(0, result.attachmentsRestored)
            assertEquals(1, result.missingAttachments)
            assertEquals(1, result.warnings.size)
            assertTrue(mmsTransport.requests.isEmpty())

            val restored = database.scheduledMessageLedgerDao().getWithParts(mmsUuid)!!
            assertEquals(ScheduledMessageState.FAILED.name, restored.message.state)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE,
                restored.orderedParts.single().failureReason,
            )
            assertTrue(restored.orderedAttachments.isEmpty())
        }

    @Test
    fun recurringPastDueAndFutureDueBatch_holdsPastDueWithoutNextOccurrenceAndArmsFuture() =
        runBlocking {
            val recurringUuid = UUID.randomUUID().toString().lowercase()
            val futureUuid = UUID.randomUUID().toString().lowercase()
            val recurringRecord =
                smsRecord(
                    uuid = recurringUuid,
                    scheduledFor = fixedNow - 3_600_000L,
                    includePart = true,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                )
            val futureRecord =
                smsRecord(
                    uuid = futureUuid,
                    scheduledFor = fixedNow + 3_600_000L,
                    includePart = true,
                )

            val result =
                restoreStore.restorePendingScheduledSmsBatch(
                    records = listOf(recurringRecord, futureRecord),
                    resolveThreadIdByNormalizedAddress = { null },
                    blobTable = emptyMap(),
                    blobSource = null,
                )

            assertEquals(2, result.restoredCount)
            assertEquals(1, result.warnings.size)
            assertEquals(0, smsSendCount.get())

            val dao = database.scheduledMessageLedgerDao()
            assertEquals(2, dao.getAllWithParts().size)

            val heldRecurring = dao.getWithParts(recurringUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, heldRecurring.message.state)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, heldRecurring.message.recurrenceRule)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_RESTORED_PAST_DUE,
                heldRecurring.orderedParts.single().failureReason,
            )

            val armedFuture = dao.getWithParts(futureUuid)!!
            assertEquals(ScheduledMessageState.SCHEDULED.name, armedFuture.message.state)
            assertEquals(ScheduledMessagePartState.QUEUED.name, armedFuture.orderedParts.single().state)

            val armedEntries = directBootIndexStore.readEntries()
            assertEquals(listOf(futureUuid), armedEntries.map { it.scheduleUuid })
        }

    private fun smsRecord(
        uuid: String,
        scheduledFor: Long,
        includePart: Boolean,
        recurrenceRule: String? = null,
    ): PendingScheduledSmsBackupRecord =
        PendingScheduledSmsBackupRecord(
            scheduleUuid = uuid,
            conversationId = 10L,
            recipientAddress = "+15550001234",
            recipientDisplayName = "Alice",
            bodyText = "Scheduled test body",
            subId = 1,
            simLabel = "SIM 1",
            scheduledForEpochMillis = scheduledFor,
            createdAtEpochMillis = fixedNow - 600_000L,
            updatedAtEpochMillis = fixedNow - 600_000L,
            recurrenceRule = recurrenceRule,
            parts =
                if (includePart) {
                    listOf(
                        PendingScheduledSmsPartBackupRecord(
                            partIndex = 0,
                            totalParts = 1,
                            charStartOffset = 0,
                            charEndOffset = "Scheduled test body".length,
                            state = ScheduledMessagePartState.QUEUED.name,
                            requestCode = 42,
                            createdAtEpochMillis = fixedNow - 600_000L,
                            updatedAtEpochMillis = fixedNow - 600_000L,
                        ),
                    )
                } else {
                    emptyList()
                },
        )

    private fun createEncryptedBlob(payload: ByteArray): Triple<Map<String, SidecarBlobReference>, SidecarBlobSource, String> {
        val sha =
            MessageDigest
                .getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }
        val backupId = UUID.randomUUID()
        val ciphertextOut = ByteArrayOutputStream()
        val encrypted =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(payload),
                ciphertextOutput = ciphertextOut,
                expectedSha256Hex = sha,
                backupId = backupId,
            )
        val ciphertextBytes = ciphertextOut.toByteArray()
        val blobRef =
            SidecarBlobReference(
                sha256Hex = encrypted.sha256Hex,
                keyBase64 = encrypted.keyBase64,
                originBackupId = encrypted.originBackupId.toString(),
                plaintextSizeBytes = encrypted.plaintextSizeBytes,
                encryptedSizeBytes = encrypted.encryptedSizeBytes,
                contentType = "image/jpeg",
            )
        val source =
            object : SidecarBlobSource {
                override fun blobExists(sha256Hex: String): Boolean = sha256Hex == sha

                override fun openBlobInputStream(sha256Hex: String): InputStream = ByteArrayInputStream(ciphertextBytes)
            }
        return Triple(mapOf(sha to blobRef), source, sha)
    }

    private fun buildCoordinator(): DirectBootScheduleCoordinator {
        val exactAlarm =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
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
                context = application,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(application),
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

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = application,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(application),
                exactAlarmCapability = exactAlarm,
                smsRadioTransport = smsRadioTransport,
                providerStore = TelephonySmsProviderStore(application, inboxSorter),
                smsRoleController = AlwaysDefaultSmsRoleController,
                coordinatorProvider = Provider { coord },
                ioDispatcher = Dispatchers.Unconfined,
                mmsTransportCoordinatorProvider = Provider { mmsTransport },
                scheduledMmsAttachmentStore = ScheduledMmsAttachmentStore(attachmentCrypto),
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
        private val nextMmsId = AtomicLong(900L)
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
