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
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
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
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN128ScheduledMmsBackupRoundTripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase
    private lateinit var sourceFilesDir: File
    private lateinit var targetFilesDir: File
    private lateinit var sourceCrypto: TinkStreamingAttachmentCrypto
    private lateinit var targetCrypto: TinkStreamingAttachmentCrypto

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
        sourceFilesDir = tempFolder.newFolder("source_files")
        targetFilesDir = tempFolder.newFolder("target_files")
        sourceCrypto = TinkStreamingAttachmentCrypto(sourceFilesDir, PassThroughMasterKeyWrapper)
        targetCrypto = TinkStreamingAttachmentCrypto(targetFilesDir, PassThroughMasterKeyWrapper)
    }

    @After
    fun tearDown() {
        if (sourceDb.isOpen) sourceDb.close()
        if (targetDb.isOpen) targetDb.close()
    }

    @Test
    @Suppress("LongMethod")
    fun roundTripScheduledGroupMmsWithBinaryAttachments_restoresMetadataRemapsGroupThreadAndDispatchesMms() =
        runBlocking {
            val now = 1_800_000_000_000L
            val due = now + 120_000L
            val scheduleUuid = UUID.randomUUID().toString().lowercase()
            val payload1 = ByteArray(18_000) { idx -> ((idx * 31) and 0xFF).toByte() }
            val payload2 = "SECOND-ATTACHMENT-PNG-DATA".encodeToByteArray()

            val sourceStore = ScheduledMmsAttachmentStore(sourceCrypto)
            val staged =
                sourceStore.stageAttachmentInputs(
                    scheduleUuid = scheduleUuid,
                    inputs =
                        listOf(
                            MmsAttachmentInput(contentType = "image/jpeg", bytes = payload1, filename = "secret_trip_photo.jpg"),
                            MmsAttachmentInput(contentType = "image/png", bytes = payload2, filename = "secret_map.png"),
                        ),
                    nowEpochMillis = now,
                )
            seedScheduledMms(
                db = sourceDb,
                scheduleUuid = scheduleUuid,
                conversationId = 10L,
                recipients = listOf("+15550002222", "+15550001111"),
                displayName = "Bob, Alice",
                bodyText = "See you at the trailhead",
                subject = "Weekend Hike",
                due = due,
                now = now,
                attachments = staged,
            )

            val safRoot = tempFolder.newFolder("saf_roundtrip")
            val harness =
                createCountingBackupHarness(
                    safRoot = safRoot,
                    passphraseText = "wave-n128-passphrase!",
                    keepLastN = 2,
                    argon2Config = fastArgon2,
                ) { ts ->
                    StreamingDeviceBackupDataSource(
                        context = application,
                        database = sourceDb,
                        providerGateway = null,
                        attachmentCrypto = sourceCrypto,
                        createdAtEpochMs = ts,
                    )
                }

            val backupReport = harness.orchestrator.runBackupNow(nowEpochMs = now)
            assertEquals(2, backupReport.newBlobsEncrypted)

            val targetRestoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                    attachmentCrypto = targetCrypto,
                )
            val restoreManager = BackupRestoreManager(targetRestoreStore, PrivacySafeLogger())
            val archiveEntry = backupReport.safResult.writtenEntry
            val blobSource = SafSidecarBlobSource(harness.safStorage, harness.treeUri)

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = {
                        harness.countingGateway.openArchiveInputStream(harness.treeUri, archiveEntry.name)
                    },
                    credential = BackupUnlockCredential.Passphrase(harness.passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = blobSource,
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(2, outcome.summary.attachmentsRestored)
            assertEquals(0, outcome.summary.missingAttachments)
            assertTrue(outcome.summary.warnings.isEmpty())

            val restored = targetDb.scheduledMessageLedgerDao().getWithParts(scheduleUuid)
            assertNotNull(restored)
            assertTrue(restored!!.message.isMms)
            assertEquals("Weekend Hike", restored.message.mmsSubject)
            assertEquals(
                listOf("+15550002222", "+15550001111"),
                ScheduledMessageRecipientsCodec.decode(restored.message.groupRecipientsJson),
            )
            assertEquals(2, restored.message.attachmentCount)
            assertEquals(ScheduledMessageState.SCHEDULED.name, restored.message.state)
            assertEquals(2, restored.orderedAttachments.size)

            // Verify staged .tink filenames contain no PII / original filenames.
            for (att in restored.orderedAttachments) {
                assertTrue(att.relativeFilePath.startsWith("scheduled_mms_attachments/sched_"))
                assertFalse(att.relativeFilePath.contains("secret_trip_photo"))
                assertFalse(att.relativeFilePath.contains("15550001111"))
            }

            // Verify group conversationId remapping via canonicalMmsThreadAddressKey.
            val remappedResult =
                targetRestoreStore.restorePendingScheduledSmsBatch(
                    records =
                        listOf(
                            PendingScheduledSmsBackupRecord(
                                scheduleUuid = "sched-remap-group",
                                conversationId = 10L,
                                recipientAddress = "+15550002222",
                                recipientDisplayName = "Bob, Alice",
                                bodyText = "Remap check",
                                scheduledForEpochMillis = due,
                                createdAtEpochMillis = now,
                                updatedAtEpochMillis = now,
                                isMms = true,
                                mmsSubject = "Group",
                                groupRecipients = listOf("+15550002222", "+15550001111"),
                                attachmentCount = 0,
                            ),
                        ),
                    resolveThreadIdByNormalizedAddress = { key ->
                        if (key == "+15550001111,+15550002222") 999L else null
                    },
                    blobTable = emptyMap(),
                    blobSource = null,
                )
            assertEquals(1, remappedResult.restoredCount)
            assertEquals(
                999L,
                targetDb
                    .scheduledMessageLedgerDao()
                    .getWithParts("sched-remap-group")
                    ?.message
                    ?.conversationId,
            )

            // Dispatch restored scheduled MMS via ScheduledSmsRadioDispatcher and verify dispatchDueMmsLocked().
            val fakeMmsTransport = RecordingMmsTransportCoordinator()
            val dispatcher = createDispatcher(targetDb, targetCrypto, fakeMmsTransport)
            val dispatched = dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = due)
            assertTrue("Expected restored scheduled MMS to dispatch via MmsTransportCoordinator", dispatched)
            assertEquals(1, fakeMmsTransport.requests.size)
            val sent = fakeMmsTransport.requests.single()
            assertEquals(listOf("+15550002222", "+15550001111"), sent.recipients)
            assertEquals("Weekend Hike", sent.subject)
            assertEquals("See you at the trailhead", sent.textBody)
            assertEquals(2, sent.attachments.size)
            assertArrayEquals(payload1, sent.attachments[0].bytes)
            assertArrayEquals(payload2, sent.attachments[1].bytes)
        }

    @Test
    @Suppress("LongMethod")
    fun safMarkAndSweepGc_retainsSidecarBlobsReferencedOnlyByPendingScheduledMms() =
        runBlocking {
            val now = 1_800_100_000_000L
            val scheduleUuid = UUID.randomUUID().toString().lowercase()
            val mediaBytes = "ONLY-REFERENCED-BY-SCHEDULED-MMS".encodeToByteArray()
            val staged =
                ScheduledMmsAttachmentStore(sourceCrypto).stageAttachmentInputs(
                    scheduleUuid = scheduleUuid,
                    inputs = listOf(MmsAttachmentInput(contentType = "image/jpeg", bytes = mediaBytes, filename = "gc.jpg")),
                    nowEpochMillis = now,
                )
            val expectedSha = staged.single().plaintextSha256.lowercase()
            seedScheduledMms(
                db = sourceDb,
                scheduleUuid = scheduleUuid,
                conversationId = 20L,
                recipients = listOf("+15550003333"),
                displayName = "Carol",
                bodyText = "GC retention",
                subject = null,
                due = now + 60_000L,
                now = now,
                attachments = staged,
            )

            val safRoot = tempFolder.newFolder("saf_gc")
            val harness =
                createCountingBackupHarness(
                    safRoot = safRoot,
                    passphraseText = "wave-n128-gc-pass!",
                    keepLastN = 1,
                    argon2Config = fastArgon2,
                ) { ts ->
                    StreamingDeviceBackupDataSource(
                        context = application,
                        database = sourceDb,
                        providerGateway = null,
                        attachmentCrypto = sourceCrypto,
                        createdAtEpochMs = ts,
                    )
                }

            // Plant an unreferenced orphan blob before running backup + GC.
            val orphanSha = "a".repeat(64)
            harness.safStorage.openBlobIndex(harness.treeUri).writeBlobStream(orphanSha) { out ->
                out.write("orphan".encodeToByteArray())
            }
            assertTrue(harness.safStorage.openBlobIndex(harness.treeUri).contains(orphanSha))

            val report = harness.orchestrator.runBackupNow(nowEpochMs = now)
            assertEquals(1, report.newBlobsEncrypted)

            val blobIndexAfterGc = harness.safStorage.openBlobIndex(harness.treeUri)
            assertTrue(
                "Scheduled MMS blob must be retained by mark-and-sweep GC",
                blobIndexAfterGc.listBlobs().any {
                    com.mysmsapp.privatesms.core.security.SidecarBlobCipher
                        .extractPlaintextSha256(it) == expectedSha
                },
            )
            assertFalse(
                "Unreferenced orphan blob must be swept by mark-and-sweep GC",
                blobIndexAfterGc.contains(orphanSha),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun standaloneArchiveWithoutBlobs_failsMediaMmsWithWarningAndKeepsTextOnlyGroupMmsScheduled() =
        runBlocking {
            val now = 1_800_200_000_000L
            val due = now + 180_000L
            val mediaUuid = UUID.randomUUID().toString().lowercase()
            val textOnlyGroupUuid = UUID.randomUUID().toString().lowercase()

            val staged =
                ScheduledMmsAttachmentStore(sourceCrypto).stageAttachmentInputs(
                    scheduleUuid = mediaUuid,
                    inputs =
                        listOf(
                            MmsAttachmentInput(
                                contentType = "image/jpeg",
                                bytes = "BYTES".encodeToByteArray(),
                                filename = "missing.jpg",
                            ),
                        ),
                    nowEpochMillis = now,
                )
            seedScheduledMms(
                db = sourceDb,
                scheduleUuid = mediaUuid,
                conversationId = 30L,
                recipients = listOf("+15550004444", "+15550005555"),
                displayName = "Dan, Eve",
                bodyText = "With photo",
                subject = "Media Subject",
                due = due,
                now = now,
                attachments = staged,
            )
            seedScheduledMms(
                db = sourceDb,
                scheduleUuid = textOnlyGroupUuid,
                conversationId = 31L,
                recipients = listOf("+15550004444", "+15550006666"),
                displayName = "Dan, Frank",
                bodyText = "Text-only group MMS",
                subject = "Text Group",
                due = due + 60_000L,
                now = now,
                attachments = emptyList(),
            )

            val safRoot = tempFolder.newFolder("saf_standalone")
            val harness =
                createCountingBackupHarness(
                    safRoot = safRoot,
                    passphraseText = "wave-n128-standalone!",
                    keepLastN = 2,
                    argon2Config = fastArgon2,
                ) { ts ->
                    StreamingDeviceBackupDataSource(
                        context = application,
                        database = sourceDb,
                        providerGateway = null,
                        attachmentCrypto = sourceCrypto,
                        createdAtEpochMs = ts,
                    )
                }
            val backupReport = harness.orchestrator.runBackupNow(nowEpochMs = now)

            val dpDir = application.createDeviceProtectedStorageContext().noBackupFilesDir
            dpDir.listFiles()?.forEach { it.deleteRecursively() }
            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val directBootStore =
                DirectBootTriggerIndexStore(
                    context = application,
                    wrappingKeyProvider =
                        object : DirectBootWrappingKeyProvider {
                            override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                        },
                )
            val coordinator = createCoordinator(targetDb, directBootStore)
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    scheduleCoordinatorProvider = Provider { coordinator },
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                    providerGateway = null,
                    attachmentCrypto = targetCrypto,
                    externalPreferencesContributors = emptySet(),
                )
            val restoreManager = BackupRestoreManager(restoreStore, PrivacySafeLogger())

            // Restore WITHOUT blobSource (simulating standalone .psmsbak without sibling blobs/ folder).
            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = {
                        harness.countingGateway.openArchiveInputStream(
                            harness.treeUri,
                            backupReport.safResult.writtenEntry.name,
                        )
                    },
                    credential = BackupUnlockCredential.Passphrase(harness.passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = null,
                ) as RestoreOutcome.Completed

            assertEquals(2, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertEquals(1, outcome.summary.missingAttachments)
            assertTrue("Expected restore warning for missing scheduled MMS attachment", outcome.summary.warnings.isNotEmpty())

            val mediaRow = targetDb.scheduledMessageLedgerDao().getWithParts(mediaUuid)!!
            assertEquals(ScheduledMessageState.FAILED.name, mediaRow.message.state)
            assertTrue(mediaRow.message.isMms)
            assertEquals("Media Subject", mediaRow.message.mmsSubject)
            assertEquals(1, mediaRow.message.attachmentCount)
            assertTrue(mediaRow.orderedAttachments.isEmpty())
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE,
                mediaRow.orderedParts.single().failureReason,
            )

            val textGroupRow = targetDb.scheduledMessageLedgerDao().getWithParts(textOnlyGroupUuid)!!
            assertEquals(ScheduledMessageState.SCHEDULED.name, textGroupRow.message.state)
            assertTrue(textGroupRow.message.isMms)
            assertEquals("Text Group", textGroupRow.message.mmsSubject)

            val armedUuids = directBootStore.readEntries().map { it.scheduleUuid }.toSet()
            assertFalse("FAILED media MMS must NOT have an alarm armed", mediaUuid in armedUuids)
            assertTrue("Text-only Group MMS must have an alarm armed", textOnlyGroupUuid in armedUuids)
        }

    @Test
    fun legacyArchiveWithoutScheduledMmsFields_restoresAsPlainScheduledSms() =
        runBlocking {
            val now = 1_800_300_000_000L
            val backupId = UUID.randomUUID()
            val passphrase = "legacy-passphrase-n128!".toCharArray()
            val archiveFile = tempFolder.newFile("legacy_scheduled.psmsbak")
            val artifactStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }
            val legacyJson =
                """{"type":"pending_scheduled_sms","record":{""" +
                    """"scheduleUuid":"legacy-sms-001","conversationId":42,""" +
                    """"recipientAddress":"+15550009999","recipientDisplayName":"Legacy",""" +
                    """"bodyText":"Plain scheduled SMS","scheduledForEpochMillis":${now + 60_000L},""" +
                    """"createdAtEpochMillis":$now,"updatedAtEpochMillis":$now}}"""
            StreamingBackupEngine().createAndVerifyBackupSuspend(
                destinationStore = artifactStore,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = now,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(NdjsonArchiveRecord.Header(1, backupId.toString(), now))
                writer.flush()
                sink.write("$legacyJson\n".encodeToByteArray())
                sink.flush()
            }

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { targetDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                    attachmentCrypto = targetCrypto,
                )
            val manager = BackupRestoreManager(restoreStore, PrivacySafeLogger())
            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(1, outcome.organizationCounts.pendingScheduledSmsRestored)
            assertTrue(outcome.summary.warnings.isEmpty())
            val row = targetDb.scheduledMessageLedgerDao().getWithParts("legacy-sms-001")!!
            assertFalse(row.message.isMms)
            assertNull(row.message.mmsSubject)
            assertNull(row.message.groupRecipientsJson)
            assertEquals(0, row.message.attachmentCount)
            assertEquals(ScheduledMessageState.SCHEDULED.name, row.message.state)
            assertEquals("Plain scheduled SMS", row.message.bodyText)
        }

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    @Suppress("LongParameterList")
    private suspend fun seedScheduledMms(
        db: PrivateSmsDatabase,
        scheduleUuid: String,
        conversationId: Long,
        recipients: List<String>,
        displayName: String,
        bodyText: String,
        subject: String?,
        due: Long,
        now: Long,
        attachments: List<com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity>,
    ) {
        db.scheduledMessageLedgerDao().replaceScheduledMessageWithPartsAndAttachments(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = scheduleUuid,
                    conversationId = conversationId,
                    recipientAddress = recipients.first(),
                    recipientDisplayName = displayName,
                    bodyText = bodyText,
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = due,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isMms = true,
                    mmsSubject = subject,
                    groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(recipients),
                    attachmentCount = attachments.size,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = scheduleUuid,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = bodyText.length,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = 101,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
            attachments = attachments,
        )
    }

    private fun createCoordinator(
        db: PrivateSmsDatabase,
        directBootStore: DirectBootTriggerIndexStore,
        radioDispatcherProvider: Provider<ScheduledSmsRadioDispatcher> = Provider { error("radioDispatcher not expected") },
    ): DirectBootScheduleCoordinator {
        val exactAlarm =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        return DirectBootScheduleCoordinator(
            context = application,
            directBootIndexStore = directBootStore,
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
            reminderDaoProvider = Provider<ReminderScheduleDao> { db.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
            radioDispatcherProvider = radioDispatcherProvider,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun createDispatcher(
        db: PrivateSmsDatabase,
        crypto: TinkStreamingAttachmentCrypto,
        mmsTransport: MmsTransportCoordinator,
    ): ScheduledSmsRadioDispatcher {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val directBootStore =
            DirectBootTriggerIndexStore(
                context = application,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarm =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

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
                ) = Unit

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) = Unit
            }
        lateinit var dispatcher: ScheduledSmsRadioDispatcher
        val coordinator = createCoordinator(db, directBootStore, Provider { dispatcher })
        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = application,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootStore,
                notificationHelper = ScheduleNotificationHelper(application),
                exactAlarmCapability = exactAlarm,
                smsRadioTransport = smsRadioTransport,
                providerStore = TelephonySmsProviderStore(application, inboxSorter),
                smsRoleController = AlwaysDefaultSmsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                mmsTransportCoordinatorProvider = Provider { mmsTransport },
                scheduledMmsAttachmentStore = ScheduledMmsAttachmentStore(crypto),
            )
        return dispatcher
    }

    private object PassThroughMasterKeyWrapper : MasterKeyWrapper {
        override fun wrap(
            plaintextKey: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = plaintextKey.copyOf()

        override fun unwrap(
            wrappedBlob: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = wrappedBlob.copyOf()
    }

    private class RecordingMmsTransportCoordinator : MmsTransportCoordinator {
        private val nextMmsId = AtomicLong(800L)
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
