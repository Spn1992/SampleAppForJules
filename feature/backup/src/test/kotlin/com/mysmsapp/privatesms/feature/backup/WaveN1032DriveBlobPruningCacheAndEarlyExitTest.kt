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
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.InMemoryVerifiedDriveArchiveBlobIndex
import com.mysmsapp.privatesms.feature.backup.drive.VerifiedDriveArchiveBlobEntry
import com.mysmsapp.privatesms.feature.backup.drive.collectVerifiedRemoteArchiveBlobShas
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.DriveSingleDeleteResult
import com.mysmsapp.privatesms.feature.backup.ui.deleteSingleDriveArchiveWithSafeBlobPruning
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.pruneRemoteDriveBlobsFailClosed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class WaveN1032DriveBlobPruningCacheAndEarlyExitTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val testBlobKeyBase64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

    @Test
    fun deleteSingleArchive_zeroRemoteBlobs_makesZeroArchiveDownloadsAndReturnsZeroPruned() =
        runBlocking {
            val passphrase = "zero-blobs-delete-pass".toCharArray()
            val archiveBytes = buildEncryptedArchiveWithBlobRefs(passphrase, listOf("1".repeat(64)))
            val client = InstrumentedDriveSyncClient()
            client.seedArchive("del-arc", "del.psmsbak", archiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            client.seedArchive("rem-1", "rem-1.psmsbak", archiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            client.seedArchive("rem-2", "rem-2.psmsbak", archiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            // Zero remote blobs in Drive.

            val repo = createConfigRepo(passphrase = passphrase)
            val result =
                deleteSingleDriveArchiveWithSafeBlobPruning(
                    archive = client.archives.getValue("del-arc").info,
                    configRepository = repo,
                    driveOAuthClient = NoOpTestOAuthClient,
                    driveSyncClient = client,
                    nowEpochMs = 1_766_000_100_000L,
                    ioDispatcher = Dispatchers.IO,
                )

            assertTrue("Expected Success, got $result", result is DriveSingleDeleteResult.Success)
            val success = result as DriveSingleDeleteResult.Success
            assertEquals(0, success.prunedBlobCount)
            assertNull(success.skippedBlobPruningReason)
            assertEquals(2, success.remainingArchives.size)
            assertEquals(0, client.archiveDownloadCalls.get())
            assertEquals(0L, client.archiveBytesDownloaded.get())
            assertEquals(0, client.pruneCalls.get())
        }

    @Test
    fun deleteSingleArchive_whenListRemoteBlobsThrows_failsClosedWithSkippedReason() =
        runBlocking {
            val passphrase = "list-blobs-fail-pass".toCharArray()
            val archiveBytes = buildEncryptedArchiveWithBlobRefs(passphrase, listOf("1".repeat(64)))
            val client = InstrumentedDriveSyncClient(failListRemoteBlobs = true)
            client.seedArchive("del-arc", "del.psmsbak", archiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            client.seedArchive("rem-1", "rem-1.psmsbak", archiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

            val result =
                deleteSingleDriveArchiveWithSafeBlobPruning(
                    archive = client.archives.getValue("del-arc").info,
                    configRepository = createConfigRepo(passphrase = passphrase),
                    driveOAuthClient = NoOpTestOAuthClient,
                    driveSyncClient = client,
                    nowEpochMs = 1_766_000_100_000L,
                    ioDispatcher = Dispatchers.IO,
                )

            assertTrue(result is DriveSingleDeleteResult.Success)
            val success = result as DriveSingleDeleteResult.Success
            assertEquals(0, success.prunedBlobCount)
            assertNotNull("Expected skippedBlobPruningReason when listRemoteBlobs fails", success.skippedBlobPruningReason)
            assertEquals(0, client.archiveDownloadCalls.get())
            assertEquals(0, client.pruneCalls.get())
        }

    @Test
    fun collectVerifiedRemoteArchiveBlobShas_earlyExitCancelsRemainingDownloadsOnceAllCandidatesConfirmed() =
        runBlocking {
            val passphrase = "early-exit-pass".toCharArray()
            val sha1 = "1".repeat(64)
            val origin1 = UUID.randomUUID().toString()
            val storageId1 = SidecarBlobCipher.blobStorageId(sha1, origin1, testBlobKeyBase64)
            val fastArchiveBytes = buildEncryptedArchiveWithBlobRefs(passphrase, listOf(sha1), listOf(origin1))
            val slowArchiveBytes = buildEncryptedArchiveWithBlobRefs(passphrase, listOf("2".repeat(64)))

            val client =
                InstrumentedDriveSyncClient(
                    perFileOpenDelayMs = { fileId -> if (fileId == "arc-fast") 0L else 1_500L },
                )
            val archives =
                listOf(
                    client.seedArchive("arc-fast", "arc-fast.psmsbak", fastArchiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                    client.seedArchive("arc-slow-1", "arc-slow-1.psmsbak", slowArchiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                    client.seedArchive("arc-slow-2", "arc-slow-2.psmsbak", slowArchiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                    client.seedArchive("arc-slow-3", "arc-slow-3.psmsbak", slowArchiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                    client.seedArchive("arc-slow-4", "arc-slow-4.psmsbak", slowArchiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                )

            val verified =
                collectVerifiedRemoteArchiveBlobShas(
                    accessToken = "tok",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    retainedArchives = archives,
                    passphrase = passphrase,
                    recoveryKey = null,
                    driveSyncClient = client,
                    maxConcurrentArchiveDownloads = 1,
                    candidateRemoteBlobs = setOf(storageId1),
                )

            assertNotNull("Expected non-null verified set after early exit", verified)
            assertTrue("Confirmed candidate blob must be present", storageId1 in verified!!)
            assertEquals(
                "Only the first archive should have been downloaded before early exit cancelled remaining jobs",
                1,
                client.archiveDownloadCalls.get(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun benchmark_steadyStateBackupAndSingleDelete_dropFromOKDownloadsToZeroWithLocalCache() =
        runBlocking {
            val safDir = tempFolder.newFolder("saf_bench")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val logger = PrivacySafeLogger()
            val safStorage = SafBackupStorage(gateway, logger, streamingEngine = StreamingBackupEngine(allowCloudBackup = true))
            val client = InstrumentedDriveSyncClient()

            val passphrase = "steady-state-cache-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode
            val mmsByRun = mutableListOf<MmsMessageBackupSource>()
            val repo =
                createConfigRepo(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    keepLastN = 5,
                    mmsProvider = { mmsByRun.toList() },
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repo,
                    safStorage = safStorage,
                    driveSyncClient = client,
                    logger = logger,
                    argon2Config = fastArgon2,
                    dispatcherProvider = DefaultDispatcherProvider(),
                )

            // Seed 3 historical backups via normal orchestrator runs (populates local verified index on upload).
            val retainedStorageIds = mutableListOf<String>()
            for (i in 1..3) {
                val payload = "historical-photo-$i-${"x".repeat(512)}".toByteArray()
                val sha = PartPayloadHasher.sha256Hex(payload)
                mmsByRun.clear()
                mmsByRun += sampleMmsSource(id = "mms-$i", ts = 1_765_000_000_000L + i * 60_000L, payload = payload)
                val report = orchestrator.runBackupNow(1_765_000_000_000L + i * 60_000L)
                assertTrue(report.driveMirrored)
                retainedStorageIds += client.blobs.keys.single { it.startsWith("$sha-") }
            }

            // Before (cold/uncached): clear local cache, add an orphan blob, and run backup #4 -> must download O(K=3) retained archives.
            repo.getVerifiedDriveArchiveBlobIndex().clear()
            client.resetDownloadCounters()
            val orphanBefore = "e".repeat(64)
            client.blobs[orphanBefore] = "orphan-before".toByteArray()
            val payload4 = "photo-4-${"y".repeat(512)}".toByteArray()
            mmsByRun.clear()
            mmsByRun += sampleMmsSource(id = "mms-4", ts = 1_765_000_300_000L, payload = payload4)
            val coldReport = orchestrator.runBackupNow(1_765_000_300_000L)
            assertTrue(coldReport.driveMirrored)
            assertEquals(1, coldReport.driveBlobsPruned)
            val coldDownloads = client.archiveDownloadCalls.get()
            val coldBytes = client.archiveBytesDownloaded.get()
            assertEquals("Uncached cold pruning pass must download all 3 retained archives", 3, coldDownloads)
            assertTrue("Uncached cold pruning pass must download >0 bytes", coldBytes > 0L)

            // After (warm/cached steady-state): add another orphan blob and run backup #5 -> 0 retained archives downloaded!
            client.resetDownloadCounters()
            val orphanAfter = "f".repeat(64)
            client.blobs[orphanAfter] = "orphan-after".toByteArray()
            val payload5 = "photo-5-${"z".repeat(512)}".toByteArray()
            mmsByRun.clear()
            mmsByRun += sampleMmsSource(id = "mms-5", ts = 1_765_000_360_000L, payload = payload5)
            val warmReport = orchestrator.runBackupNow(1_765_000_360_000L)
            assertTrue(warmReport.driveMirrored)
            assertEquals(1, warmReport.driveBlobsPruned)
            assertEquals("Steady-state cached backup pruning must download 0 archives", 0, client.archiveDownloadCalls.get())
            assertEquals("Steady-state cached backup pruning must download 0 bytes", 0L, client.archiveBytesDownloaded.get())
            for (retainedId in retainedStorageIds) {
                assertTrue("Retained blob $retainedId must remain present", client.blobs.containsKey(retainedId))
            }
            assertFalse("Orphan blob must be pruned", client.blobs.containsKey(orphanAfter))

            // Single-archive deletion with warm cache: delete archive #1 -> 0 remaining archives downloaded, its exclusive blob is pruned!
            client.resetDownloadCounters()
            val archiveToDelete =
                client.archives.values
                    .minBy { it.info.fileId }
                    .info
            val deleteResult =
                deleteSingleDriveArchiveWithSafeBlobPruning(
                    archive = archiveToDelete,
                    configRepository = repo,
                    driveOAuthClient = NoOpTestOAuthClient,
                    driveSyncClient = client,
                    nowEpochMs = 1_765_000_420_000L,
                    ioDispatcher = Dispatchers.IO,
                )
            assertTrue(deleteResult is DriveSingleDeleteResult.Success)
            val deleteSuccess = deleteResult as DriveSingleDeleteResult.Success
            assertEquals(1, deleteSuccess.prunedBlobCount)
            assertNull(deleteSuccess.skippedBlobPruningReason)
            assertEquals("Cached single-archive deletion must download 0 archives", 0, client.archiveDownloadCalls.get())
            assertEquals("Cached single-archive deletion must download 0 bytes", 0L, client.archiveBytesDownloaded.get())
            assertFalse(
                "Deleted archive fileId must be evicted from local index",
                repo
                    .getVerifiedDriveArchiveBlobIndex()
                    .getEntries(
                        DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    ).containsKey(archiveToDelete.fileId),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun cacheInvalidation_missingOrMismatchedMd5OrSize_fallsBackToFullAuthenticatedDownload() =
        runBlocking {
            val passphrase = "invalidation-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val sha1 = "1".repeat(64)
            val origin1 = UUID.randomUUID().toString()
            val storageId1 = SidecarBlobCipher.blobStorageId(sha1, origin1, testBlobKeyBase64)
            val orphanSha = "9".repeat(64)
            val archiveBytes =
                buildEncryptedArchiveWithBlobRefs(
                    passphrase = passphrase,
                    blobShaHexes = listOf(sha1),
                    originBackupIds = listOf(origin1),
                    recoveryKey = recoveryKey,
                )

            val client = InstrumentedDriveSyncClient()
            val arc1 = client.seedArchive("arc-1", "arc-1.psmsbak", archiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            val arc2NoMd5 =
                client.seedArchive(
                    fileId = "arc-2-nomd5",
                    name = "arc-2.psmsbak",
                    bytes = archiveBytes,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    overrideMd5 = null,
                )
            val arc3WrongSize =
                client.seedArchive(
                    fileId = "arc-3-size",
                    name = "arc-3.psmsbak",
                    bytes = archiveBytes,
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )
            client.blobs[storageId1] = "blob1".toByteArray()
            client.blobs[orphanSha] = "orphan".toByteArray()

            val index = InMemoryVerifiedDriveArchiveBlobIndex()
            // Case 1: Mismatched md5Checksum for arc1 -> must NOT reuse cached empty set!
            index.put(
                VerifiedDriveArchiveBlobEntry(
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileId = arc1.fileId,
                    md5Checksum = "0".repeat(32),
                    sizeBytes = arc1.sizeBytes!!,
                    referencedBlobStorageIds = emptySet(),
                ),
            )
            // Case 2: Blank/missing remote md5Checksum on arc2NoMd5 -> must NOT reuse cached entry!
            index.put(
                VerifiedDriveArchiveBlobEntry(
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileId = arc2NoMd5.fileId,
                    md5Checksum = "a".repeat(32),
                    sizeBytes = arc2NoMd5.sizeBytes!!,
                    referencedBlobStorageIds = emptySet(),
                ),
            )
            // Case 3: Mismatched sizeBytes for arc3WrongSize -> must NOT reuse cached entry!
            index.put(
                VerifiedDriveArchiveBlobEntry(
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileId = arc3WrongSize.fileId,
                    md5Checksum = arc3WrongSize.md5Checksum!!,
                    sizeBytes = arc3WrongSize.sizeBytes!! + 1L,
                    referencedBlobStorageIds = emptySet(),
                ),
            )
            // Stale entry not in remote list -> must be evicted!
            index.put(
                VerifiedDriveArchiveBlobEntry(
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileId = "stale-removed-arc",
                    md5Checksum = "b".repeat(32),
                    sizeBytes = 123L,
                    referencedBlobStorageIds = setOf("c".repeat(64)),
                ),
            )

            // Seed uploaded archive to satisfy pruneRemoteDriveBlobsFailClosed's uploadedArchiveFileId check.
            val uploaded = client.seedArchive("arc-uploaded", "arc-up.psmsbak", archiveBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

            val pruned =
                pruneRemoteDriveBlobsFailClosed(
                    driveSyncClient = client,
                    logger = PrivacySafeLogger(),
                    token = "tok",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    uploadedArchiveFileId = uploaded.fileId,
                    currentArchiveBlobShas = emptySet(),
                    knownRemoteBlobs = setOf(storageId1, orphanSha),
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    verifiedArchiveBlobIndex = index,
                )

            assertEquals(1, pruned)
            assertEquals("All 3 mismatched/missing-md5 archives must be downloaded in full", 3, client.archiveDownloadCalls.get())
            assertTrue("blob1 must be preserved after full authenticated download", client.blobs.containsKey(storageId1))
            assertFalse("orphan must be pruned", client.blobs.containsKey(orphanSha))

            val refreshedEntries = index.getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            assertFalse("Stale fileId must be evicted", refreshedEntries.containsKey("stale-removed-arc"))
            assertEquals(
                "arc-1 cache entry must be refreshed with live md5 after full download",
                arc1.md5Checksum,
                refreshedEntries[arc1.fileId]?.md5Checksum,
            )
            assertEquals(
                "arc-3 cache entry must be refreshed with live sizeBytes after full download",
                arc3WrongSize.sizeBytes,
                refreshedEntries[arc3WrongSize.fileId]?.sizeBytes,
            )
        }

    @Test
    fun failClosed_uncachedArchiveFailsAuthWhileUnconfirmedCandidateRemains_prunesZeroBlobs() =
        runBlocking {
            val passphrase = "fail-closed-uncached".toCharArray()
            val sha1 = "1".repeat(64)
            val origin1 = UUID.randomUUID().toString()
            val storageId1 = SidecarBlobCipher.blobStorageId(sha1, origin1, testBlobKeyBase64)
            val unconfirmedBlob = "8".repeat(64)
            val goodBytes = buildEncryptedArchiveWithBlobRefs(passphrase, listOf(sha1), listOf(origin1))

            val client = InstrumentedDriveSyncClient()
            val goodArc = client.seedArchive("arc-good", "good.psmsbak", goodBytes, DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            val corruptArc =
                client.seedArchive(
                    fileId = "arc-corrupt",
                    name = "corrupt.psmsbak",
                    bytes = "PSMSBK01-tampered-ciphertext".toByteArray(),
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )
            client.blobs[storageId1] = "blob1".toByteArray()
            client.blobs[unconfirmedBlob] = "maybe-needed".toByteArray()

            val index = InMemoryVerifiedDriveArchiveBlobIndex()
            val pruned =
                pruneRemoteDriveBlobsFailClosed(
                    driveSyncClient = client,
                    logger = PrivacySafeLogger(),
                    token = "tok",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    uploadedArchiveFileId = goodArc.fileId,
                    currentArchiveBlobShas = setOf(storageId1),
                    knownRemoteBlobs = setOf(storageId1, unconfirmedBlob),
                    passphrase = passphrase,
                    recoveryKey = RecoveryKey.generate(),
                    verifiedArchiveBlobIndex = index,
                )

            assertEquals("Must fail closed and prune 0 blobs", 0, pruned)
            assertEquals(0, client.pruneCalls.get())
            assertTrue(client.blobs.containsKey(unconfirmedBlob))
            assertFalse(
                "Corrupt archive must never be cached",
                index.getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE).containsKey(corruptArc.fileId),
            )
        }

    @Test
    fun indexBoundsAndScopeIsolation_evictsOldestBeyondCapAndIsolatesScopes() {
        val index = InMemoryVerifiedDriveArchiveBlobIndex(maxEntries = 3)
        for (i in 1..4) {
            index.put(
                VerifiedDriveArchiveBlobEntry(
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileId = "vis-$i",
                    md5Checksum = i.toString().repeat(32),
                    sizeBytes = 100L * i,
                    referencedBlobStorageIds = setOf("a".repeat(64)),
                ),
            )
        }
        val visEntries = index.getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        assertEquals(3, visEntries.size)
        assertFalse("Oldest entry vis-1 must be evicted", visEntries.containsKey("vis-1"))
        assertTrue(visEntries.containsKey("vis-4"))

        index.put(
            VerifiedDriveArchiveBlobEntry(
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                fileId = "vis-4",
                md5Checksum = "f".repeat(32),
                sizeBytes = 999L,
                referencedBlobStorageIds = setOf("b".repeat(64)),
            ),
        )
        index.retainOnly(DriveSyncScopeMode.DRIVE_FILE_VISIBLE, setOf("vis-4"))
        assertEquals(setOf("vis-4"), index.getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE).keys)
        assertEquals(
            "Other scope entries must not be evicted by retainOnly",
            setOf("vis-4"),
            index.getEntries(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN).keys,
        )

        index.clear()
        assertTrue(index.getEntries(DriveSyncScopeMode.DRIVE_FILE_VISIBLE).isEmpty())
        assertTrue(index.getEntries(DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN).isEmpty())
    }

    private fun buildEncryptedArchiveWithBlobRefs(
        passphrase: CharArray,
        blobShaHexes: List<String>,
        originBackupIds: List<String> = blobShaHexes.map { UUID.randomUUID().toString() },
        recoveryKey: RecoveryKey = RecoveryKey.generate(),
    ): ByteArray {
        val archiveFile = File(tempFolder.root, "arc-${UUID.randomUUID()}.psmsbak")
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = 1_766_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = 1,
                    backupId = UUID.randomUUID().toString(),
                    createdAtEpochMs = 1_766_000_000_000L,
                ),
            )
            blobShaHexes.forEachIndexed { idx, sha ->
                writer.writeRecord(
                    NdjsonArchiveRecord.BlobRef(
                        SidecarBlobReference(
                            sha256Hex = sha,
                            keyBase64 = testBlobKeyBase64,
                            plaintextSizeBytes = 128L,
                            contentType = "image/jpeg",
                            originBackupId = originBackupIds[idx],
                        ),
                    ),
                )
            }
            writer.flush()
        }
        return archiveFile.readBytes()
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
        treeUri: String = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
        passphrase: CharArray,
        recoveryKey: String = RecoveryKey.generate().printableCode,
        keepLastN: Int = 5,
        mmsProvider: () -> List<MmsMessageBackupSource> = { emptyList() },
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
                updateDriveOAuthTokens(
                    accessToken = "test-drive-token",
                    refreshToken = "refresh-token",
                    expiresAtEpochMs = 1_766_999_999_999L,
                )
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

private data class InstrumentedArchive(
    val info: DriveRemoteArchive,
    val bytes: ByteArray,
)

private class InstrumentedDriveSyncClient(
    private val failListRemoteBlobs: Boolean = false,
    private val perFileOpenDelayMs: (String) -> Long = { 0L },
) : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true
    val archives = ConcurrentHashMap<String, InstrumentedArchive>()
    val blobs = ConcurrentHashMap<String, ByteArray>()
    val archiveDownloadCalls = AtomicInteger(0)
    val archiveBytesDownloaded = AtomicLong(0L)
    val pruneCalls = AtomicInteger(0)
    private val nextId = AtomicInteger(1)

    fun resetDownloadCounters() {
        archiveDownloadCalls.set(0)
        archiveBytesDownloaded.set(0L)
    }

    fun seedArchive(
        fileId: String,
        name: String,
        bytes: ByteArray,
        scopeMode: DriveSyncScopeMode,
        overrideMd5: String? = md5Hex(bytes),
    ): DriveRemoteArchive {
        val info =
            DriveRemoteArchive(
                fileId = fileId,
                name = name,
                sizeBytes = bytes.size.toLong(),
                createdTimeEpochMs = System.currentTimeMillis(),
                scopeMode = scopeMode,
                md5Checksum = overrideMd5,
            )
        archives[fileId] = InstrumentedArchive(info = info, bytes = bytes)
        return info
    }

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
        val md5 = md5Hex(bytes)
        seedArchive(id, fileName, bytes, scopeMode, overrideMd5 = md5)
        return DriveUploadOutcome.Success(
            fileId = id,
            folderId = "root",
            rotatedOutCount = 0,
            md5Checksum = md5,
            sizeBytes = bytes.size.toLong(),
        )
    }

    override suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome =
        DriveArchiveListOutcome.Success(
            archives.values
                .filter { it.info.scopeMode == scopeMode }
                .map { it.info }
                .sortedByDescending { it.createdTimeEpochMs ?: 0L },
        )

    override suspend fun openRemoteArchiveInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): InputStream {
        val delayMs = perFileOpenDelayMs(fileId)
        if (delayMs > 0L) {
            delay(delayMs)
        }
        val entry = archives[fileId] ?: throw IOException("Archive $fileId not found")
        archiveDownloadCalls.incrementAndGet()
        archiveBytesDownloaded.addAndGet(entry.bytes.size.toLong())
        return ByteArrayInputStream(entry.bytes)
    }

    override suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> {
        if (failListRemoteBlobs) {
            throw IOException("Simulated remote blob list failure")
        }
        return blobs.keys.toSet()
    }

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

    override suspend fun deleteRemoteArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): DriveDeleteOutcome {
        archives.remove(fileId)
        return DriveDeleteOutcome.Success(fileId)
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

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("MD5")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}

private object NoOpTestOAuthClient : DriveOAuthClient {
    override val isSupportedInFlavor: Boolean = true

    override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest = error("unused")

    override fun parseRedirectUri(
        redirectUriString: String,
        expectedState: String,
    ): DriveOAuthRedirectResult = error("unused")

    override suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowEpochMs: Long,
    ): DriveOAuthResult = error("unused")

    override suspend fun refreshAccessToken(
        refreshToken: String,
        nowEpochMs: Long,
    ): DriveOAuthResult = error("unused")
}
