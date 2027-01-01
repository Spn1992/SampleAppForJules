package com.mysmsapp.privatesms.feature.backup

import androidx.lifecycle.ViewModelStore
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.KdfAlgorithm
import com.mysmsapp.privatesms.core.security.KdfSpec
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.PsmsbakHeader
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.Slot1KdfSpec
import com.mysmsapp.privatesms.core.security.extractPlaintextSha256
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.SmsBatchMergeStats
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.time.Duration.Companion.minutes

class SidecarBlobStreamingAcceptanceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun hundredThousandSmsAnd260MiBMms_backupAndIncrementalSkip_completeUnderXmx256m() =
        runTest(timeout = 5.minutes) {
            val maxHeapBytes = Runtime.getRuntime().maxMemory()
            assertTrue(
                "Expected test JVM maxMemory <= 256 MiB (268435456 bytes), got $maxHeapBytes",
                maxHeapBytes <= 268_435_456L,
            )

            val safRoot = tempFolder.newFolder("saf_100k_260mib")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger)

            val passphrase = "bounded-heap-passphrase!".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode

            // 26 MMS parts x 10 MiB each = 260 MiB total media generated lazily (zero 260 MiB heap buffer!)
            val partCount = 26
            val partSizeBytes = 10L * 1024L * 1024L
            val smsCount = 100_000

            val streamingSource =
                object : StreamingBackupDataSource {
                    override val createdAtEpochMs: Long = 1_765_000_000_000L

                    override fun smsMessages(): Flow<SmsMessageRecord> =
                        flow {
                            for (i in 0 until smsCount) {
                                emit(
                                    SmsMessageRecord(
                                        address = "+9198765${String.format("%05d", i % 10_000)}",
                                        timestampEpochMs = 1_760_000_000_000L + i * 1000L,
                                        body = "SMS #$i",
                                        isIncoming = (i % 2 == 0),
                                    ),
                                )
                            }
                        }

                    override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                        flow {
                            for (m in 0 until partCount) {
                                val seed = m.toLong() + 1L
                                emit(
                                    MmsMessageBackupSource(
                                        timestampEpochMs = 1_764_000_000_000L + m * 1000L,
                                        messageBox = 1,
                                        messageId = "mms-260mb-$m",
                                        subject = "Photo batch #$m",
                                        addresses = listOf(MmsAddressRecord(type = 137, address = "+919876543210")),
                                        parts =
                                            listOf(
                                                MmsPartBackupSource(
                                                    seq = 0,
                                                    contentType = "image/jpeg",
                                                    fileName = "photo_$m.jpg",
                                                    openBinaryStream = { DeterministicSeedStream(partSizeBytes, seed) },
                                                ),
                                            ),
                                    ),
                                )
                            }
                        }
                }

            val fakeDrive = RecordingDriveSyncClient()
            val repo =
                StreamingFakeConfigRepo(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = treeUri,
                            displayPath = "Backups",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                        ),
                    driveSyncStatus =
                        DriveSyncStatus(
                            enabled = true,
                            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        ),
                    scheduleConfig = BackupScheduleConfig(keepLastN = 5, wifiOnlyForDriveMirror = true),
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    networkAvailable = true,
                    wifiConnected = true,
                    sourceProvider = { streamingSource },
                )

            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = fakeDrive,
                    logger = logger,
                    argon2Config = fastArgon2,
                )

            // 1. Initial backup: writes PSMSBK01 archive + 26 encrypted 10 MiB sidecar blobs (260 MiB)
            val firstReport = orchestrator.runBackupNow(1_765_000_000_000L)
            assertEquals(partCount, firstReport.newBlobsEncrypted)
            assertEquals(0, firstReport.existingBlobsSkipped)
            assertEquals(partCount, safStorage.listBlobs(treeUri).size)
            assertTrue(firstReport.driveMirrored)
            assertEquals(partCount, firstReport.driveBlobsUploaded)
            assertEquals(0, firstReport.driveBlobsSkipped)

            // Verify written archive starts with PSMSBK01 magic header
            val magicPrefix = ByteArray(8)
            safStorage.openBackupStream(treeUri, firstReport.safResult.writtenEntry.uriString).use {
                assertEquals(8, it.read(magicPrefix))
            }
            assertArrayEquals(BackupEnvelopeHeader.MAGIC_BYTES, magicPrefix)

            // 2. Second consecutive backup with unchanged MMS media: skips ALL 26 blobs (0 re-encrypted, 0 uploaded to Drive!)
            val secondReport = orchestrator.runBackupNow(1_765_086_400_000L)
            assertEquals(0, secondReport.newBlobsEncrypted)
            assertEquals(partCount, secondReport.existingBlobsSkipped)
            assertTrue(secondReport.driveMirrored)
            assertEquals(0, secondReport.driveBlobsUploaded)
            assertEquals(partCount, secondReport.driveBlobsSkipped)
            assertEquals(partCount, safStorage.listBlobs(treeUri).size)

            // 3. Streaming restore verifies all 100,000 SMS + all 260 MiB of decrypted MMS attachments under -Xmx256m
            val streamingRestoreStore = CountingStreamingRestoreStore()
            val restoreManager = BackupRestoreManager(streamingRestoreStore, logger)
            val restoreOutcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, secondReport.safResult.writtenEntry.uriString) },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                    stagingDirectory = tempFolder.newFolder("restore_staging_260mb"),
                ) as RestoreOutcome.Completed

            assertEquals(smsCount, restoreOutcome.summary.totalInArchive)
            assertEquals(smsCount, restoreOutcome.summary.messagesInserted)
            assertEquals(partCount, restoreOutcome.summary.mmsMessagesInserted)
            assertEquals(partCount, restoreOutcome.summary.attachmentsRestored)
            assertEquals(0, restoreOutcome.summary.missingAttachments)
            assertTrue(restoreOutcome.summary.warnings.isEmpty())
            assertEquals(partCount * partSizeBytes, streamingRestoreStore.totalRestoredAttachmentBytes)
        }

    @Test
    fun hundredThousandArchivedSmsOntoPopulatedStore_completesUnderXmx256m() {
        val maxHeapBytes = Runtime.getRuntime().maxMemory()
        assertTrue(
            "Expected test JVM maxMemory <= 256 MiB (268435456 bytes), got $maxHeapBytes",
            maxHeapBytes <= 268_435_456L,
        )

        val logger = PrivacySafeLogger()
        val passphrase = "populated-100k-heap-passphrase!".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val archiveFile = File(tempFolder.root, "populated-100k.psmsbak")
        val artifactStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }

        val totalArchiveSms = 100_000
        val seededDuplicateCount = 10_000
        writePopulatedSmsArchive(artifactStore, passphrase, recoveryKey, totalArchiveSms)

        // Populated store indexed by compact fingerprint -> providerId and slotKey only (zero retained body strings).
        val populatedStore = PopulatedIndexedStreamingRestoreStore(seededDuplicateCount)
        val restoreManager = BackupRestoreManager(populatedStore, logger)
        val outcome =
            runBlocking {
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    stagingDirectory = tempFolder.newFolder("restore_staging_100k_populated"),
                )
            } as RestoreOutcome.Completed

        assertEquals(totalArchiveSms, outcome.summary.totalInArchive)
        assertEquals(seededDuplicateCount, outcome.summary.duplicatesSkipped)
        assertEquals(totalArchiveSms - seededDuplicateCount, outcome.summary.messagesInserted)
        assertEquals(0, outcome.summary.conflictsPreserved)
        assertEquals(0, outcome.summary.conflictsOverwritten)
        assertEquals(1, populatedStore.sessionsOpened)
        assertEquals(1, populatedStore.sessionsClosed)
        assertEquals(1, populatedStore.indexBuilds)
    }

    private fun writePopulatedSmsArchive(
        artifactStore: BackupArtifactStore,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        totalArchiveSms: Int,
    ) {
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = artifactStore,
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
            backupId = java.util.UUID.randomUUID(),
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { plaintextSink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextSink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    backupId = "populated-100k",
                    createdAtEpochMs = 1_765_000_000_000L,
                    appVersion = "1.0.0",
                ),
            )
            for (i in 0 until totalArchiveSms) {
                writer.writeRecord(
                    NdjsonArchiveRecord.Sms(
                        SmsMessageRecord(
                            address = "+9198765${String.format(java.util.Locale.US, "%05d", i % 10_000)}",
                            timestampEpochMs = 1_760_000_000_000L + i * 1_000L,
                            body = "Populated restore SMS #$i with realistic payload text for heap test",
                            isIncoming = (i % 2 == 0),
                        ),
                    ),
                )
            }
            writer.flush()
        }
    }

    @Test
    fun markAndSweepRotation_prunesUnreferencedBlobs_retainsSharedBlobs_andAbortsIfRetainedManifestUnreadable() =
        runTest(timeout = 2.minutes) {
            val safRoot = tempFolder.newFolder("saf_gc_rotation")
            val treeUri = "content://com.nutomic.syncthingandroid.documents/tree/Backups"
            val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger)

            val passphrase = "gc-rotation-passphrase".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode

            val blobABytes = "MMS attachment A - only in snapshot 1".toByteArray()
            val blobBBytes = "MMS attachment B - shared by snapshots 1 and 2".toByteArray()
            val blobCBytes = "MMS attachment C - shared by snapshots 2 and 3".toByteArray()
            val blobDBytes = "MMS attachment D - only in snapshot 3".toByteArray()

            val shaA = PartPayloadHasher.sha256Hex(blobABytes)
            val shaB = PartPayloadHasher.sha256Hex(blobBBytes)
            val shaC = PartPayloadHasher.sha256Hex(blobCBytes)
            val shaD = PartPayloadHasher.sha256Hex(blobDBytes)

            var activeBlobs: List<Pair<String, ByteArray>> = listOf("a.jpg" to blobABytes, "b.jpg" to blobBBytes)
            val fakeDrive = RecordingDriveSyncClient()

            val repo =
                StreamingFakeConfigRepo(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = treeUri,
                            displayPath = "Backups",
                            providerType = SafProviderType.SYNCTHING,
                            hasPersistedReadWritePermission = true,
                        ),
                    driveSyncStatus =
                        DriveSyncStatus(
                            enabled = true,
                            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                        ),
                    scheduleConfig = BackupScheduleConfig(keepLastN = 2, wifiOnlyForDriveMirror = false),
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    networkAvailable = true,
                    wifiConnected = true,
                    sourceProvider = { now ->
                        object : StreamingBackupDataSource {
                            override val createdAtEpochMs: Long = now

                            override fun smsMessages(): Flow<SmsMessageRecord> =
                                flowOf(
                                    SmsMessageRecord(address = "+919876543210", timestampEpochMs = now, body = "Snapshot at $now"),
                                )

                            override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                                flowOf(
                                    MmsMessageBackupSource(
                                        timestampEpochMs = now,
                                        messageBox = 1,
                                        messageId = "mms-$now",
                                        addresses = listOf(MmsAddressRecord(137, "+919876543210")),
                                        parts =
                                            activeBlobs.mapIndexed { idx, (name, bytes) ->
                                                MmsPartBackupSource(
                                                    seq = idx,
                                                    contentType = "image/jpeg",
                                                    fileName = name,
                                                    openBinaryStream = { ByteArrayInputStream(bytes) },
                                                )
                                            },
                                    ),
                                )
                        }
                    },
                )

            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = fakeDrive,
                    logger = logger,
                    argon2Config = fastArgon2,
                )

            // Snapshot 1: {A, B}
            val r1 = orchestrator.runBackupNow(1_765_000_000_000L)
            assertEquals(setOf(shaA, shaB), safStorage.listBlobs(treeUri).map(::extractPlaintextSha256).toSet())
            assertEquals(2, safStorage.listBlobs(treeUri).size)
            assertEquals(0, r1.safResult.prunedBlobCount)

            // Snapshot 2: {B, C} -> B is skipped (deduped), C is encrypted; both snapshots kept -> {A, B, C}
            activeBlobs = listOf("b.jpg" to blobBBytes, "c.jpg" to blobCBytes)
            val r2 = orchestrator.runBackupNow(1_765_000_100_000L)
            assertEquals(1, r2.newBlobsEncrypted)
            assertEquals(1, r2.existingBlobsSkipped)
            assertEquals(setOf(shaA, shaB, shaC), safStorage.listBlobs(treeUri).map(::extractPlaintextSha256).toSet())
            assertEquals(3, safStorage.listBlobs(treeUri).size)
            assertEquals(0, r2.safResult.prunedBlobCount)

            // Snapshot 3: {C, D} -> keepLastN=2 rotates out Snapshot 1 -> A is pruned, B/C/D retained!
            activeBlobs = listOf("c.jpg" to blobCBytes, "d.jpg" to blobDBytes)
            val r3 = orchestrator.runBackupNow(1_765_000_200_000L)
            assertEquals(1, r3.safResult.rotatedOutCount)
            assertEquals(2, r3.safResult.retainedArchiveCount)
            assertEquals(1, r3.safResult.prunedBlobCount)
            assertEquals(setOf(shaB, shaC, shaD), safStorage.listBlobs(treeUri).map(::extractPlaintextSha256).toSet())
            assertEquals(3, safStorage.listBlobs(treeUri).size)
            assertEquals(1, r3.driveBlobsPruned)
            assertEquals(setOf(shaB, shaC, shaD), fakeDrive.remoteBlobs.map(::extractPlaintextSha256).toSet())
            assertEquals(3, fakeDrive.remoteBlobs.size)

            // Safe pruning guardrail: corrupt one retained archive -> next backup must NOT prune ANY blob!
            val oldestRetained = safStorage.listBackups(treeUri).last()
            val corruptedFile = File(java.net.URI.create(oldestRetained.uriString))
            RandomAccessFile(corruptedFile, "rw").use { raf ->
                raf.seek(raf.length() - 4)
                val b = raf.readByte().toInt()
                raf.seek(raf.length() - 4)
                raf.writeByte(b xor 0xFF)
            }
            // Keep 3 so the corrupted archive stays in the retained set during Snapshot 4
            repo.updateScheduleConfig(BackupScheduleConfig(keepLastN = 3, wifiOnlyForDriveMirror = false))
            activeBlobs = listOf("d.jpg" to blobDBytes)
            val r4 = orchestrator.runBackupNow(1_765_000_300_000L)
            assertEquals(0, r4.safResult.prunedBlobCount)
            // Even though Snapshot 4 doesn't reference B or C, none may be deleted while a retained archive is unreadable!
            assertEquals(setOf(shaB, shaC, shaD), safStorage.listBlobs(treeUri).map(::extractPlaintextSha256).toSet())
        }

    @Test
    fun restore_withIntactBlobs_vsStandalonePsmsbakWithoutBlobs_vsLegacyPsmsbak1() =
        runTest(timeout = 2.minutes) {
            val safRoot = tempFolder.newFolder("saf_restore_modes")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ARestore"
            val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger)

            val passphrase = "restore-modes-passphrase".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode
            val photoBytes = ByteArray(48 * 1024) { idx -> ((idx * 13) and 0xFF).toByte() }
            val photoSha = PartPayloadHasher.sha256Hex(photoBytes)

            val repo =
                StreamingFakeConfigRepo(
                    safFolderConfig =
                        SafFolderConfig(
                            treeUri = treeUri,
                            displayPath = "Restore",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                        ),
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    sourceProvider = { now ->
                        object : StreamingBackupDataSource {
                            override val createdAtEpochMs: Long = now

                            override fun smsMessages(): Flow<SmsMessageRecord> =
                                flowOf(
                                    SmsMessageRecord(address = "+919876543210", timestampEpochMs = now, body = "Hello SMS"),
                                )

                            override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                                flowOf(
                                    MmsMessageBackupSource(
                                        timestampEpochMs = now + 1000L,
                                        messageBox = 1,
                                        messageId = "mms-photo-1",
                                        subject = "Holiday photo",
                                        addresses = listOf(MmsAddressRecord(137, "+919876543210")),
                                        parts =
                                            listOf(
                                                MmsPartBackupSource(seq = 0, contentType = "text/plain", inlineText = "See attached"),
                                                MmsPartBackupSource(
                                                    seq = 1,
                                                    contentType = "image/jpeg",
                                                    fileName = "holiday.jpg",
                                                    openBinaryStream = { ByteArrayInputStream(photoBytes) },
                                                ),
                                            ),
                                    ),
                                )

                            override fun senderRules(): Flow<SenderRuleRecord> =
                                flowOf(SenderRuleRecord("VM-HDFCBK-T", "Transactions", now))

                            override fun reminders(): Flow<ReminderRecord> =
                                flowOf(
                                    ReminderRecord(
                                        "rem-1",
                                        "Rent",
                                        now + 86_400_000L,
                                    ),
                                )

                            override fun financeTransactions(): Flow<FinanceTransactionRecord> =
                                flowOf(FinanceTransactionRecord("fin-1", "HDFC", false, 10000L, "INR", "1234", now, "fp1"))
                        }
                    },
                )

            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = RecordingDriveSyncClient(isSupportedInFlavor = false),
                    logger = logger,
                    argon2Config = fastArgon2,
                )
            val report = orchestrator.runBackupNow(1_765_000_000_000L)
            val archiveUri = report.safResult.writtenEntry.uriString

            // Case 1: Restore from SAF folder with blobs/ intact -> 100% SMS + MMS + binary attachment restored
            val fullStore = InMemorySmsRestoreStore()
            val fullManager = BackupRestoreManager(fullStore, logger)
            val fullOutcome =
                fullManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, archiveUri) },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    blobSource = SafSidecarBlobSource(safStorage, treeUri),
                ) as RestoreOutcome.Completed

            assertEquals(1, fullOutcome.summary.messagesInserted)
            assertEquals(1, fullOutcome.summary.mmsMessagesInserted)
            assertEquals(1, fullOutcome.summary.attachmentsRestored)
            assertEquals(0, fullOutcome.summary.missingAttachments)
            assertTrue(fullOutcome.summary.warnings.isEmpty())
            assertArrayEquals(photoBytes, fullStore.restoredAttachmentBytes(photoSha))
            assertEquals(1, fullStore.currentSenderRules().size)
            assertEquals(1, fullStore.currentReminders().size)
            assertEquals(1, fullStore.currentFinanceTransactions().size)

            // Case 2: Standalone .psmsbak without blobs/ -> restores SMS & MMS text metadata + explicit user warning
            val standaloneStore = InMemorySmsRestoreStore()
            val standaloneManager = BackupRestoreManager(standaloneStore, logger)
            val standaloneOutcome =
                standaloneManager.restoreFromArchiveStream(
                    openArchiveStream = { safStorage.openBackupStream(treeUri, archiveUri) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey),
                    blobSource = null,
                ) as RestoreOutcome.Completed

            assertEquals(1, standaloneOutcome.summary.messagesInserted)
            assertEquals(1, standaloneOutcome.summary.mmsMessagesInserted)
            assertEquals(0, standaloneOutcome.summary.attachmentsRestored)
            assertEquals(1, standaloneOutcome.summary.missingAttachments)
            assertTrue(standaloneOutcome.summary.warnings.isNotEmpty())
            assertTrue(
                standaloneOutcome.summary.warnings
                    .first()
                    .contains("blobs/"),
            )

            // Case 3: Tampered sidecar blob fails AEAD authentication
            val photoBlobId = safStorage.listBlobs(treeUri).single { extractPlaintextSha256(it) == photoSha }
            val blobFile = File(File(gateway.folderForUri(treeUri), "blobs"), SidecarBlobCipher.blobFileName(photoBlobId))
            val originalBlobBytes = blobFile.readBytes()
            val tamperedBlobBytes = originalBlobBytes.copyOf()
            tamperedBlobBytes[tamperedBlobBytes.lastIndex] =
                (tamperedBlobBytes[tamperedBlobBytes.lastIndex].toInt() xor 0xFF).toByte()
            blobFile.writeBytes(tamperedBlobBytes)
            assertThrows(Exception::class.java) {
                runBlocking {
                    BackupRestoreManager(InMemorySmsRestoreStore(), logger).restoreFromArchiveStream(
                        openArchiveStream = { safStorage.openBackupStream(treeUri, archiveUri) },
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                        blobSource = SafSidecarBlobSource(safStorage, treeUri),
                    )
                }
            }
            blobFile.writeBytes(originalBlobBytes)

            // Case 4: Legacy PSMSBAK1 archive still restores via magic-header dispatch
            val legacyBytes =
                buildLegacyPsmsbak1Bytes(
                    payload =
                        BackupPayload(
                            createdAtEpochMs = 1_764_000_000_000L,
                            messages = listOf(SmsMessageRecord("+919876543210", 1_764_000_000_000L, "Legacy PSMSBAK1 SMS")),
                        ),
                    passphrase = passphrase,
                )
            val legacyStore = InMemorySmsRestoreStore()
            val legacyOutcome =
                BackupRestoreManager(legacyStore, logger).restoreFromArchiveStream(
                    openArchiveStream = { legacyBytes.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                ) as RestoreOutcome.Completed
            assertEquals(1, legacyOutcome.summary.messagesInserted)
            assertEquals("Legacy PSMSBAK1 SMS", legacyStore.currentMessages().single().body)
        }

    private fun buildLegacyPsmsbak1Bytes(
        payload: BackupPayload,
        passphrase: CharArray,
    ): ByteArray {
        AeadConfig.register()
        val json =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        val random = SecureRandom()
        val kdfSpec =
            KdfSpec(
                algorithm = KdfAlgorithm.ARGON2ID,
                argon2MemoryKiB = KdfSpec.MIN_ARGON2_MEMORY_KIB,
                argon2Iterations = KdfSpec.MIN_ARGON2_ITERATIONS,
                argon2Parallelism = 1,
            )
        val dek = ByteArray(KdfSpec.KEY_BYTES).also { random.nextBytes(it) }
        val salt = ByteArray(KdfSpec.SALT_BYTES).also { random.nextBytes(it) }
        val kek =
            BackupKeyDerivation().deriveSlot1KekFromHeader(
                passphrase = passphrase,
                salt = salt,
                spec =
                    Slot1KdfSpec(
                        algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                        memoryKiB = kdfSpec.argon2MemoryKiB,
                        iterations = kdfSpec.argon2Iterations,
                        parallelism = kdfSpec.argon2Parallelism,
                    ),
            )
        val wrappedDek =
            AesGcmJce(kek)
                .encrypt(dek, "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII))
        val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
        val header =
            PsmsbakHeader(
                createdAtEpochMs = payload.createdAtEpochMs,
                kdfSpec = kdfSpec,
                passphraseSaltBase64 = Base64.getEncoder().encodeToString(salt),
                wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDek),
                payloadSha256Hex = PsmsbakArchiveCodec.sha256Hex(payloadBytes),
                messageCount = payload.messages.size,
            )
        val headerBytes = json.encodeToString(header).toByteArray(StandardCharsets.UTF_8)
        val ciphertext = AesGcmJce(dek).encrypt(payloadBytes, headerBytes)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            dos.write(PsmsbakArchiveCodec.MAGIC_BYTES)
            dos.writeInt(headerBytes.size)
            dos.write(headerBytes)
            dos.write(ciphertext)
        }
        return out.toByteArray()
    }

    private class DeterministicSeedStream(
        private val totalBytes: Long,
        private val seed: Long,
    ) : InputStream() {
        private var position: Long = 0L

        override fun read(): Int {
            if (position >= totalBytes) return -1
            val mixed = ((position + seed * 31L) xor (position ushr 13)).toInt()
            position++
            return mixed and 0xFF
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (len == 0) return 0
            if (position >= totalBytes) return -1
            val count = min(len.toLong(), totalBytes - position).toInt()
            var pos = position
            val base = seed * 31L
            for (i in 0 until count) {
                b[off + i] = ((pos + base) xor (pos ushr 13)).toByte()
                pos++
            }
            position = pos
            return count
        }
    }

    private class CountingStreamingRestoreStore : SmsRestoreStore {
        private var smsCount = 0
        private var mmsList = emptyList<MmsMessageRecord>()
        var totalRestoredAttachmentBytes: Long = 0L
            private set

        override suspend fun currentMessages(): List<SmsMessageRecord> = emptyList()

        override suspend fun replaceAllMessages(messages: List<SmsMessageRecord>) {
            smsCount = messages.size
        }

        override suspend fun currentMmsMessages(): List<MmsMessageRecord> = mmsList

        override suspend fun replaceAllMmsMessages(messages: List<MmsMessageRecord>) {
            mmsList = messages
        }

        override fun writeRestoredAttachment(
            sha256Hex: String,
            contentType: String,
            fileName: String,
            writer: (OutputStream) -> Long,
        ): Long {
            val digest = MessageDigest.getInstance("SHA-256")
            val sink =
                object : OutputStream() {
                    override fun write(b: Int) {
                        digest.update(b.toByte())
                    }

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        digest.update(b, off, len)
                    }
                }
            val written = writer(sink)
            totalRestoredAttachmentBytes += written
            return written
        }

        override suspend fun currentSenderRules(): List<SenderRuleRecord> = emptyList()

        override suspend fun replaceSenderRules(rules: List<SenderRuleRecord>) = Unit

        override suspend fun currentReminders(): List<ReminderRecord> = emptyList()

        override suspend fun replaceReminders(reminders: List<ReminderRecord>) = Unit

        override suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord> = emptyList()

        override suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) = Unit
    }

    private class PopulatedIndexedStreamingRestoreStore(
        private val initialLocalCount: Int,
    ) : SmsRestoreStore {
        var sessionsOpened: Int = 0
            private set
        var sessionsClosed: Int = 0
            private set
        var indexBuilds: Int = 0
            private set

        override fun openSmsRestoreSession(): SmsRestoreSession {
            sessionsOpened++
            return object : SmsRestoreSession {
                private var byFingerprint: HashMap<String, Long>? = null
                private var bySlot: HashSet<String>? = null
                private var nextId: Long = initialLocalCount.toLong() + 1L

                private fun ensureIndex() {
                    if (byFingerprint != null) return
                    indexBuilds++
                    val cap = (initialLocalCount * 4) / 3 + 1
                    val fps = HashMap<String, Long>(cap)
                    val slots = HashSet<String>(cap)
                    for (i in 0 until initialLocalCount) {
                        val address = "+9198765${String.format(java.util.Locale.US, "%05d", i % 10_000)}"
                        val ts = 1_760_000_000_000L + i * 1_000L
                        val body = "Populated restore SMS #$i with realistic payload text for heap test"
                        val type = if (i % 2 == 0) 1 else 2
                        val fp = MessageDeduplicator.messageFingerprint(address, ts, body, type)
                        val slot = MessageDeduplicator.slotIdentityKey(address, ts, type)
                        fps[fp] = i.toLong() + 1L
                        slots.add(slot)
                    }
                    byFingerprint = fps
                    bySlot = slots
                }

                override suspend fun isSmsStoreEmpty(): Boolean {
                    ensureIndex()
                    return byFingerprint!!.isEmpty()
                }

                override suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean {
                    ensureIndex()
                    val fp = MessageDeduplicator.messageFingerprint(record)
                    if (byFingerprint!!.containsKey(fp)) return false
                    return MessageDeduplicator.slotIdentityKey(record) in bySlot!!
                }

                override suspend fun mergeSmsBatch(
                    batch: List<SmsMessageRecord>,
                    conflictPolicy: ConflictResolutionPolicy,
                ): SmsBatchMergeStats {
                    ensureIndex()
                    val fps = byFingerprint!!
                    val slots = bySlot!!
                    var inserted = 0
                    var duplicates = 0
                    var conflictsPreserved = 0
                    for (record in batch) {
                        val fp = MessageDeduplicator.messageFingerprint(record)
                        if (fps.containsKey(fp)) {
                            duplicates++
                            continue
                        }
                        val slot = MessageDeduplicator.slotIdentityKey(record)
                        if (slot in slots) {
                            conflictsPreserved++
                            continue
                        }
                        fps[fp] = nextId++
                        slots.add(slot)
                        inserted++
                    }
                    return SmsBatchMergeStats(
                        inserted = inserted,
                        duplicatesSkipped = duplicates,
                        conflictsPreserved = conflictsPreserved,
                    )
                }

                override fun close() {
                    sessionsClosed++
                    byFingerprint?.clear()
                    bySlot?.clear()
                    byFingerprint = null
                    bySlot = null
                }
            }
        }

        override suspend fun currentMessages(): List<SmsMessageRecord> = emptyList()

        override suspend fun replaceAllMessages(messages: List<SmsMessageRecord>) = Unit

        override suspend fun currentSenderRules(): List<SenderRuleRecord> = emptyList()

        override suspend fun replaceSenderRules(rules: List<SenderRuleRecord>) = Unit

        override suspend fun currentReminders(): List<ReminderRecord> = emptyList()

        override suspend fun replaceReminders(reminders: List<ReminderRecord>) = Unit

        override suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord> = emptyList()

        override suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) = Unit
    }

    private class RecordingDriveSyncClient(
        override val isSupportedInFlavor: Boolean = true,
    ) : DriveSyncClient {
        private data class StoredRemoteArchive(
            val fileId: String,
            val name: String,
            val bytes: ByteArray,
            val modifiedEpochMs: Long,
        )

        val remoteBlobs: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val uploadedArchives: MutableList<String> = Collections.synchronizedList(ArrayList())
        private val storedArchives: MutableList<StoredRemoteArchive> = Collections.synchronizedList(ArrayList())
        private var nextFileSequence: Int = 0

        override suspend fun uploadEncryptedArchiveStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileName: String,
            archiveSizeBytes: Long,
            openArchiveStream: () -> InputStream,
            keepLastN: Int,
        ): DriveUploadOutcome {
            val bytes = openArchiveStream().use { it.readBytes() }
            nextFileSequence += 1
            val fileId = "drive_file_$nextFileSequence"
            uploadedArchives.add(fileName)
            storedArchives.add(
                StoredRemoteArchive(
                    fileId = fileId,
                    name = fileName,
                    bytes = bytes,
                    modifiedEpochMs = nextFileSequence.toLong() * 1_000L,
                ),
            )
            var rotated = 0
            while (uploadedArchives.size > keepLastN) {
                uploadedArchives.removeAt(0)
                storedArchives.removeAt(0)
                rotated++
            }
            return DriveUploadOutcome.Success(fileId, "folder_1", rotated)
        }

        override suspend fun listRemoteArchives(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): DriveArchiveListOutcome =
            DriveArchiveListOutcome.Success(
                storedArchives.sortedByDescending { it.modifiedEpochMs }.map { archive ->
                    DriveRemoteArchive(
                        fileId = archive.fileId,
                        name = archive.name,
                        sizeBytes = archive.bytes.size.toLong(),
                        createdTimeEpochMs = archive.modifiedEpochMs,
                        scopeMode = scopeMode,
                    )
                },
            )

        override suspend fun openRemoteArchiveInputStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileId: String,
        ): InputStream {
            val archive =
                storedArchives.firstOrNull { it.fileId == fileId }
                    ?: throw java.io.FileNotFoundException("Remote archive not found: $fileId")
            return ByteArrayInputStream(archive.bytes)
        }

        override suspend fun listRemoteBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): Set<String> = remoteBlobs.toSet()

        override suspend fun blobExists(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            sha256Hex: String,
        ): Boolean = sha256Hex.lowercase() in remoteBlobs

        override suspend fun uploadEncryptedBlobStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            sha256Hex: String,
            encryptedSizeBytes: Long,
            openBlobStream: () -> InputStream,
        ): DriveUploadOutcome {
            openBlobStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (input.read(buf) >= 0) {
                    // drain stream without buffering
                }
            }
            remoteBlobs.add(sha256Hex.lowercase())
            return DriveUploadOutcome.Success("blob_${remoteBlobs.size}", "blobs_folder", 0)
        }

        override suspend fun pruneUnreferencedBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            referencedBlobShas: Set<String>,
        ): Int {
            val keep = referencedBlobShas.map { it.lowercase() }.toSet()
            val toDelete = remoteBlobs.filter { it !in keep }
            remoteBlobs.removeAll(toDelete.toSet())
            return toDelete.size
        }
    }

    private class StreamingFakeConfigRepo(
        private var safFolderConfig: SafFolderConfig?,
        private var driveSyncStatus: DriveSyncStatus = DriveSyncStatus(),
        private var scheduleConfig: BackupScheduleConfig = BackupScheduleConfig(),
        private val passphrase: CharArray,
        private val recoveryKey: String,
        private var driveAccessToken: String? = "valid-oauth-token",
        private val networkAvailable: Boolean = false,
        private val wifiConnected: Boolean = false,
        private val sourceProvider: (Long) -> StreamingBackupDataSource,
    ) : BackupConfigRepository {
        override fun getSafFolderConfig(): SafFolderConfig? = safFolderConfig

        override fun updateSafFolderConfig(config: SafFolderConfig?) {
            safFolderConfig = config
        }

        override fun getDriveSyncStatus(): DriveSyncStatus = driveSyncStatus

        override fun updateDriveSyncStatus(status: DriveSyncStatus) {
            driveSyncStatus = status
        }

        override fun getScheduleConfig(): BackupScheduleConfig = scheduleConfig

        override fun updateScheduleConfig(config: BackupScheduleConfig) {
            scheduleConfig = config
        }

        override fun getPassphraseChars(): CharArray = passphrase.copyOf()

        override fun getPrintableRecoveryKey(): String = recoveryKey

        override fun getDriveAccessToken(): String? = driveAccessToken

        override fun updateDriveAccessToken(token: String?) {
            driveAccessToken = token
        }

        override fun isUnmeteredWifiConnected(): Boolean = wifiConnected

        override fun isNetworkAvailable(): Boolean = networkAvailable

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

        override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = sourceProvider(nowEpochMs)
    }

    @Test
    fun smsOnlyBackupWithKeepLast10_runsOneArgon2idAndOneArchiveDecryption() =
        runTest(timeout = 2.minutes) {
            val h =
                createCountingBackupHarness(
                    tempFolder.newFolder("saf_sms_keep10"),
                    "sms-only-keep10-passphrase!",
                    10,
                    fastArgon2,
                    ::smsOnlySource,
                )
            val baseEpoch = 1_765_000_000_000L
            repeat(9) { i -> h.orchestrator.runBackupNow(baseEpoch + i * 60_000L) }
            assertEquals(9, h.safStorage.listBackups(h.treeUri).size)
            assertTrue(h.safStorage.listBlobs(h.treeUri).isEmpty())

            h.argon2Calls.set(0)
            h.countingGateway.resetCounts()
            val report = h.orchestrator.runBackupNow(baseEpoch + 9 * 60_000L)

            assertEquals(10, h.safStorage.listBackups(h.treeUri).size)
            assertEquals("SMS-only backup with keepLastN=10 must run 1 Argon2id derivation", 1, h.argon2Calls.get())
            assertEquals("SMS-only backup must decrypt 1 archive (post-write verification)", 1, h.countingGateway.totalArchiveOpens())
            assertEquals(1, h.countingGateway.archiveOpensFor(report.safResult.writtenEntry.uriString))
        }

    @Test
    fun mmsBackupWithSidecarBlobsAndKeepLast10_runsOneArgon2idZeroNewArchiveReDecryptionsAndAtMostOnePerOlderArchive() =
        runTest(timeout = 2.minutes) {
            var gen = 0
            val h =
                createCountingBackupHarness(tempFolder.newFolder("saf_mms_keep10"), "mms-keep10-passphrase!", 10, fastArgon2) { now ->
                    mmsGenerationSource(now, gen)
                }
            val baseEpoch = 1_765_100_000_000L
            val olderUris =
                (0 until 9).map { i ->
                    gen = i
                    h.orchestrator
                        .runBackupNow(baseEpoch + i * 60_000L)
                        .safResult.writtenEntry.uriString
                }

            gen = 9
            h.argon2Calls.set(0)
            h.countingGateway.resetCounts()
            val newUri =
                h.orchestrator
                    .runBackupNow(baseEpoch + 9 * 60_000L)
                    .safResult.writtenEntry.uriString

            assertEquals(10, h.safStorage.listBackups(h.treeUri).size)
            assertEquals(10, h.safStorage.listBlobs(h.treeUri).size)
            assertEquals("MMS backup must run 1 Argon2id derivation", 1, h.argon2Calls.get())
            assertEquals("New archive must be opened once for verification only", 1, h.countingGateway.archiveOpensFor(newUri))
            olderUris.forEach { uri -> assertTrue("Older archive $uri opened >1 time", h.countingGateway.archiveOpensFor(uri) <= 1) }

            h.argon2Calls.set(0)
            val fallback =
                h.safStorage.scanRetainedArchiveBlobsSuspend(
                    h.treeUri,
                    h.passphrase,
                    RecoveryKey.generate(),
                )
            assertTrue("Slot 1 fallback must authenticate all 10 archives", fallback.unauthenticatedArchiveUris.isEmpty())
            assertEquals(10, fallback.referencedShasByArchiveUri.size)
            assertEquals(10, h.argon2Calls.get())
        }

    @Test
    fun normalRestore_runsOneArgon2idAndTwoArchiveDecryptions() =
        runTest(timeout = 2.minutes) {
            val sms1 = SmsMessageRecord("+15550001111", 1_765_200_000_000L, "Archived message 1", isIncoming = true)
            val sms2 = SmsMessageRecord("+15550002222", 1_765_200_001_000L, "Archived message 2", isIncoming = false)
            val h =
                createCountingBackupHarness(
                    tempFolder.newFolder("saf_restore_normal"),
                    "restore-budget-passphrase!",
                    5,
                    fastArgon2,
                ) { now -> twoMessageSource(sms1, sms2, now) }
            val uri =
                h.orchestrator
                    .runBackupNow(1_765_200_000_000L)
                    .safResult.writtenEntry.uriString

            h.argon2Calls.set(0)
            h.countingGateway.resetCounts()
            val normal =
                BackupRestoreManager(InMemorySmsRestoreStore(), h.logger, streamingEngine = h.engine).restoreFromArchiveStream(
                    openArchiveStream = { h.safStorage.openBackupStream(h.treeUri, uri) },
                    credential = BackupUnlockCredential.Passphrase(h.passphrase.copyOf()),
                    stagingDirectory = tempFolder.newFolder("restore_staging_normal"),
                ) as RestoreOutcome.Completed
            assertEquals(2, normal.summary.messagesInserted)
            assertEquals(1, h.argon2Calls.get())
            assertEquals(2, h.countingGateway.archiveOpensFor(uri))
        }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun conflictConfirmedRestore_runsOneArgon2idAndTwoArchiveDecryptions() =
        runTest(timeout = 2.minutes) {
            val sms1 = SmsMessageRecord("+15550001111", 1_765_200_000_000L, "Archived message 1", isIncoming = true)
            val sms2 = SmsMessageRecord("+15550002222", 1_765_200_001_000L, "Archived message 2", isIncoming = false)
            val h =
                createCountingBackupHarness(
                    tempFolder.newFolder("saf_restore_conflict"),
                    "restore-budget-passphrase!",
                    5,
                    fastArgon2,
                ) { now -> twoMessageSource(sms1, sms2, now) }
            val uri =
                h.orchestrator
                    .runBackupNow(1_765_200_000_000L)
                    .safResult.writtenEntry.uriString
            val store = InMemorySmsRestoreStore(initialMessages = listOf(sms1.copy(body = "Local conflict")))
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dispatchers = singleDispatcherProvider(dispatcher)
            val restoreMgr = BackupRestoreManager(store, h.logger, streamingEngine = h.engine, dispatcherProvider = dispatchers)
            val stagingDir = tempFolder.newFolder("restore_staging_conflict")
            val viewModelStore = ViewModelStore()
            Dispatchers.setMain(dispatcher)
            try {
                val vm = createConflictRestoreTestViewModel(viewModelStore, h, restoreMgr, stagingDir, dispatchers)
                h.argon2Calls.set(0)
                h.countingGateway.resetCounts()
                vm.onRestoreArchiveUriSelected(uri, "backup.psmsbak")
                vm.onUnlockAndRestore(BackupUnlockCredential.Passphrase(h.passphrase.copyOf()))
                advanceUntilIdle()
                assertNotNull(
                    vm.uiState.value.pendingRestoreConfirmation
                        ?.restoreSession,
                )
                assertEquals(1, h.argon2Calls.get())
                assertEquals(1, h.countingGateway.archiveOpensFor(uri))

                vm.onResolveRestoreConflict(overwriteExisting = true)
                advanceUntilIdle()
                assertNull(vm.uiState.value.pendingRestoreConfirmation)
                assertEquals(1, h.argon2Calls.get())
                assertEquals(2, h.countingGateway.archiveOpensFor(uri))
                assertEquals("Archived message 1", store.currentMessages().first { it.address == sms1.address }.body)

                store.replaceAllMessages(listOf(sms1.copy(body = "Second conflict")))
                vm.onRestoreArchiveUriSelected(uri, "backup.psmsbak")
                vm.onUnlockAndRestore(BackupUnlockCredential.Passphrase(h.passphrase.copyOf()))
                advanceUntilIdle()
                vm.onCancelPendingRestore()
                assertNull(vm.uiState.value.pendingRestoreConfirmation)
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    private fun createConflictRestoreTestViewModel(
        viewModelStore: ViewModelStore,
        harness: CountingBackupHarness,
        restoreMgr: BackupRestoreManager,
        stagingDir: File,
        dispatchers: DispatcherProvider,
    ): BackupSettingsViewModel =
        registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = harness.repo,
                orchestrator = harness.orchestrator,
                restoreManager = restoreMgr,
                archiveStreamOpener = { u -> harness.safStorage.openBackupStream(harness.treeUri, u) },
                restoreStagingDirectoryProvider = { stagingDir },
                dispatcherProvider = dispatchers,
                options = BackupSettingsViewModelOptions(isDriveSupportedOverride = false),
            ),
        )
}
