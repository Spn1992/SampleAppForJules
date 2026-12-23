package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.pruneRemoteDriveBlobsFailClosed
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class BackupOrchestratorDrivePruningTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun driveBlobPruning_retainsBlobsReferencedByOlderRemoteArchiveEvenAfterSafRotation() =
        runBlocking {
            val safDir = tempFolder.newFolder("saf_diverged")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger, streamingEngine = StreamingBackupEngine(allowCloudBackup = true))
            val fakeDrive = InMemoryDriveSyncClient(rotateRemoteArchives = false)

            val blob1 = "older-retained-remote-mms-photo".toByteArray()
            val sha1 = PartPayloadHasher.sha256Hex(blob1)
            val blob2 = "newer-mms-photo".toByteArray()
            val sha2 = PartPayloadHasher.sha256Hex(blob2)
            val orphanSha = "e".repeat(64)

            val passphrase = "fail-closed-prune-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode
            val mmsByRun = mutableListOf<MmsMessageBackupSource>()

            val repo =
                createConfigRepo(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    keepLastN = 1,
                    mmsProvider = { mmsByRun.toList() },
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = fakeDrive,
                    logger = logger,
                    argon2Config = testArgon2Config,
                    dispatcherProvider = DefaultDispatcherProvider(),
                )

            // Backup 1: contains blob1. Both SAF and Drive now have archive 1 + blob1.
            mmsByRun.clear()
            mmsByRun += sampleMmsSource(id = "mms-1", ts = 1_765_000_000_000L, payload = blob1)
            val report1 = orchestrator.runBackupNow(1_765_000_000_000L)
            assertTrue(report1.driveMirrored)
            val blob1StorageId = fakeDrive.blobs.keys.singleOrNull { it.startsWith("$sha1-") }
            assertNotNull("Expected blob1 uploaded to Drive under key-bound storage ID", blob1StorageId)

            // Backup 2: contains ONLY blob2. SAF rotates out archive 1 (keepLastN=1),
            // but Drive retains BOTH archive 1 and archive 2 (rotateRemoteArchives=false).
            // Seed an unreferenced orphan blob before Run 2: blob1 MUST remain on Drive while orphanSha IS pruned.
            fakeDrive.blobs[orphanSha] = "orphan-bytes".toByteArray()
            mmsByRun.clear()
            mmsByRun += sampleMmsSource(id = "mms-2", ts = 1_765_000_060_000L, payload = blob2)
            val report2 = orchestrator.runBackupNow(1_765_000_060_000L)
            assertTrue(report2.driveMirrored)
            assertEquals("Expected only orphanSha to be pruned on Drive", 1, report2.driveBlobsPruned)
            assertTrue("blob1 referenced by retained remote archive 1 MUST NOT be pruned", fakeDrive.blobs.containsKey(blob1StorageId!!))
            assertTrue(
                "blob2 referenced by archive 2 MUST be present under key-bound storage ID",
                fakeDrive.blobs.keys.any { it.startsWith("$sha2-") },
            )
            assertFalse("Unreferenced orphanSha MUST be pruned", fakeDrive.blobs.containsKey(orphanSha))
        }

    @Test
    fun driveBlobPruning_whenRemoteArchiveUnreadable_failsClosedWithoutPruning() =
        runBlocking {
            val safDir = tempFolder.newFolder("saf_unreadable")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger, streamingEngine = StreamingBackupEngine(allowCloudBackup = true))
            val fakeDrive = InMemoryDriveSyncClient(rotateRemoteArchives = false)

            // Seed a remote archive encrypted with a different passphrase so verification cannot decrypt it,
            // plus an unreferenced blob that would be pruned if fail-open occurred.
            fakeDrive.archives["other_device_arc"] =
                DriveArchiveEntry(
                    info =
                        DriveRemoteArchive(
                            fileId = "other_device_arc",
                            name = "sms-backup-other-device.psmsbak",
                            sizeBytes = 64L,
                            createdTimeEpochMs = 1_764_000_000_000L,
                        ),
                    bytes = "PSMSBK01-corrupt-or-other-key".toByteArray(),
                )
            val candidateBlobSha = "c".repeat(64)
            fakeDrive.blobs[candidateBlobSha] = "maybe-referenced-by-other-device".toByteArray()

            val blobNow = "current-run-photo".toByteArray()
            val repo =
                createConfigRepo(
                    treeUri = treeUri,
                    passphrase = "my-passphrase".toCharArray(),
                    recoveryKey = RecoveryKey.generate().printableCode,
                    keepLastN = 5,
                    mmsProvider = { listOf(sampleMmsSource(id = "mms-now", ts = 1_765_000_000_000L, payload = blobNow)) },
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = fakeDrive,
                    logger = logger,
                    argon2Config = testArgon2Config,
                    dispatcherProvider = DefaultDispatcherProvider(),
                )

            val report = orchestrator.runBackupNow(1_765_000_000_000L)
            assertTrue("Backup itself should still succeed when remote pruning fails closed", report.driveMirrored)
            assertEquals("Fail-closed pruning must prune 0 blobs when a remote archive cannot be verified", 0, report.driveBlobsPruned)
            assertEquals("pruneUnreferencedBlobs must not be invoked when fail-closed", 0, fakeDrive.pruneCalls.get())
            assertTrue(fakeDrive.blobs.containsKey(candidateBlobSha))
        }

    @Test
    fun driveBlobPruning_emptyBlobBackupRun_stillVerifiesRetainedRemoteArchivesAndPrunesTrueOrphans() =
        runBlocking {
            val safDir = tempFolder.newFolder("saf_empty_blobs")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger, streamingEngine = StreamingBackupEngine(allowCloudBackup = true))
            val fakeDrive = InMemoryDriveSyncClient(rotateRemoteArchives = false)

            val blob1 = "previous-backup-photo".toByteArray()
            val sha1 = PartPayloadHasher.sha256Hex(blob1)
            val orphanSha = "d".repeat(64)

            val mmsByRun = mutableListOf<MmsMessageBackupSource>()
            val repo =
                createConfigRepo(
                    treeUri = treeUri,
                    passphrase = "empty-run-pass".toCharArray(),
                    recoveryKey = RecoveryKey.generate().printableCode,
                    keepLastN = 1,
                    mmsProvider = { mmsByRun.toList() },
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = fakeDrive,
                    logger = logger,
                    argon2Config = testArgon2Config,
                    dispatcherProvider = DefaultDispatcherProvider(),
                )

            // Run 1: backup with blob1.
            mmsByRun += sampleMmsSource(id = "mms-1", ts = 1_765_000_000_000L, payload = blob1)
            assertTrue(orchestrator.runBackupNow(1_765_000_000_000L).driveMirrored)
            val blob1StorageId = fakeDrive.blobs.keys.singleOrNull { it.startsWith("$sha1-") }
            assertNotNull("Expected blob1 uploaded to Drive under key-bound storage ID", blob1StorageId)

            // Run 2: SMS-only backup (no MMS/blobs in current run -> referencedBlobTable is empty).
            // Drive still retains archive 1, so blob1 must be retained while orphanSha is pruned.
            fakeDrive.blobs[orphanSha] = "orphan-blob".toByteArray()
            mmsByRun.clear()
            val report2 = orchestrator.runBackupNow(1_765_000_120_000L)
            assertTrue(report2.driveMirrored)
            assertEquals(1, report2.driveBlobsPruned)
            assertTrue("blob1 referenced by retained archive 1 must be preserved", fakeDrive.blobs.containsKey(blob1StorageId!!))
            assertFalse("orphanSha must be pruned even on an empty-blob backup run", fakeDrive.blobs.containsKey(orphanSha))
        }

    @Test
    fun driveBlobPruning_whenUploadedArchiveMissingFromRemoteList_failsClosedWithoutPruning() =
        runBlocking {
            val logger = PrivacySafeLogger()
            val fakeDrive = InMemoryDriveSyncClient(rotateRemoteArchives = false)
            val currentSha = "a".repeat(64)
            val orphanSha = "b".repeat(64)
            fakeDrive.blobs[currentSha] = "current-blob".toByteArray()
            fakeDrive.blobs[orphanSha] = "orphan-blob".toByteArray()

            val pruned =
                pruneRemoteDriveBlobsFailClosed(
                    driveSyncClient = fakeDrive,
                    logger = logger,
                    token = "test-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    uploadedArchiveFileId = "just_uploaded_arc_not_yet_listed",
                    currentArchiveBlobShas = setOf(currentSha),
                    knownRemoteBlobs = setOf(currentSha, orphanSha),
                    passphrase = "pass".toCharArray(),
                    recoveryKey = RecoveryKey.generate(),
                )

            assertEquals(0, pruned)
            assertEquals(0, fakeDrive.pruneCalls.get())
            assertTrue(fakeDrive.blobs.containsKey(currentSha))
            assertTrue(fakeDrive.blobs.containsKey(orphanSha))
        }

    private fun sampleMmsSource(
        id: String,
        ts: Long,
        payload: ByteArray,
    ): MmsMessageBackupSource =
        MmsMessageBackupSource(
            timestampEpochMs = ts,
            messageBox = 1,
            messageId = id,
            subject = "Photo $id",
            addresses = listOf(MmsAddressRecord(address = "+15551234567", type = 137)),
            parts =
                listOf(
                    MmsPartBackupSource(
                        seq = 0,
                        contentType = "image/jpeg",
                        fileName = "$id.jpg",
                        openBinaryStream = { ByteArrayInputStream(payload) },
                    ),
                ),
        )

    private fun createConfigRepo(
        treeUri: String,
        passphrase: CharArray,
        recoveryKey: String,
        keepLastN: Int,
        mmsProvider: () -> List<MmsMessageBackupSource>,
    ): FakeBackupConfigRepository =
        object : FakeBackupConfigRepository(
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
                    lastErrorType = DriveOAuthErrorType.NONE,
                ),
            scheduleConfig = BackupScheduleConfig(keepLastN = keepLastN, wifiOnlyForDriveMirror = false),
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            driveAccessToken = "test-drive-token",
        ) {
            init {
                networkAvailable = true
                wifiConnected = true
            }

            override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
                object : StreamingBackupDataSource {
                    override val createdAtEpochMs: Long = nowEpochMs

                    override fun smsMessages() = emptyFlow<com.mysmsapp.privatesms.core.model.SmsMessageRecord>()

                    override fun mmsMessages() = mmsProvider().asFlow()

                    override fun senderRules() = emptyFlow<com.mysmsapp.privatesms.core.model.SenderRuleRecord>()

                    override fun reminders() = emptyFlow<com.mysmsapp.privatesms.core.model.ReminderRecord>()

                    override fun financeTransactions() = emptyFlow<com.mysmsapp.privatesms.core.model.FinanceTransactionRecord>()
                }
        }
}

private data class DriveArchiveEntry(
    val info: DriveRemoteArchive,
    val bytes: ByteArray,
)

private class InMemoryDriveSyncClient(
    private val rotateRemoteArchives: Boolean,
) : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true
    val archives = ConcurrentHashMap<String, DriveArchiveEntry>()
    val blobs = ConcurrentHashMap<String, ByteArray>()
    val pruneCalls = AtomicInteger(0)
    private val nextId = AtomicInteger(1)

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome {
        val bytes = openArchiveStream().use { it.readBytes() }
        val id = "drive_arc_${nextId.getAndIncrement()}"
        archives[id] =
            DriveArchiveEntry(
                info =
                    DriveRemoteArchive(
                        fileId = id,
                        name = fileName,
                        sizeBytes = bytes.size.toLong(),
                        createdTimeEpochMs = System.currentTimeMillis(),
                        scopeMode = scopeMode,
                    ),
                bytes = bytes,
            )
        var rotated = 0
        if (rotateRemoteArchives && keepLastN > 0 && archives.size > keepLastN) {
            val toDelete =
                archives.values
                    .sortedByDescending { it.info.fileId }
                    .drop(keepLastN)
            for (entry in toDelete) {
                archives.remove(entry.info.fileId)
                rotated++
            }
        }
        return DriveUploadOutcome.Success(fileId = id, folderId = "root", rotatedOutCount = rotated)
    }

    override suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome =
        DriveArchiveListOutcome.Success(
            archives.values.map { it.info }.sortedByDescending { it.createdTimeEpochMs ?: 0L },
        )

    override suspend fun openRemoteArchiveInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): InputStream {
        val entry = archives[fileId] ?: throw IOException("Archive $fileId not found")
        return ByteArrayInputStream(entry.bytes)
    }

    override suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> = blobs.keys.toSet()

    override suspend fun uploadEncryptedBlobStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
        encryptedSizeBytes: Long,
        openBlobStream: () -> InputStream,
    ): DriveUploadOutcome {
        blobs[sha256Hex.lowercase()] = openBlobStream().use { it.readBytes() }
        return DriveUploadOutcome.Success(fileId = "blob_$sha256Hex", folderId = "blobs", rotatedOutCount = 0)
    }

    override suspend fun openRemoteBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): InputStream {
        val bytes = blobs[sha256Hex.lowercase()] ?: throw IOException("Blob $sha256Hex not found")
        return ByteArrayInputStream(bytes)
    }

    override suspend fun pruneUnreferencedBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        referencedBlobShas: Set<String>,
    ): Int {
        pruneCalls.incrementAndGet()
        val keep = referencedBlobShas.map { it.lowercase() }.toSet()
        var deleted = 0
        for (sha in blobs.keys.toList()) {
            if (sha !in keep) {
                blobs.remove(sha)
                deleted++
            }
        }
        return deleted
    }
}
