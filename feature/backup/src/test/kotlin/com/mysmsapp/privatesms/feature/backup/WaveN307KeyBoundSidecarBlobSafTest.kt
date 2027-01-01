package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.core.security.extractPlaintextSha256
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SafSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

class WaveN307KeyBoundSidecarBlobSafTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Test
    fun driveBackup_afterClearingOrSwitchingLocalSafFolder_restoresMmsAndVaultAttachmentsFromDrive() =
        runTest(timeout = 2.minutes) {
            val logger = PrivacySafeLogger()
            val passphrase = "wave-n307-drive-reencrypt!".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode
            val mmsBytes = ByteArray(16 * 1024) { idx -> ((idx * 11 + 3) and 0xFF).toByte() }
            val vaultBytes = ByteArray(12 * 1024) { idx -> ((idx * 17 + 7) and 0xFF).toByte() }
            val mmsSha = PartPayloadHasher.sha256Hex(mmsBytes)
            val vaultSha = PartPayloadHasher.sha256Hex(vaultBytes)
            val fakeDrive = FullInMemoryDriveSyncClient()
            val sourceFactory: (Long) -> StreamingBackupDataSource = { now -> mmsAndVaultDataSource(now, mmsBytes, vaultBytes) }

            val (safStorageA, treeUriA) = createSafStorage("saf_folder_a", "BackupsA", logger)
            val r1 =
                createOrchestrator(
                    safStorageA,
                    TestRepoSpec(treeUriA, passphrase, recoveryKey, keepLastN = 1, driveEnabled = true),
                    fakeDrive,
                    logger,
                    sourceFactory,
                ).runBackupNow(1_766_000_000_000L)
            assertEquals(2, r1.newBlobsEncrypted)
            assertEquals(2, r1.driveBlobsUploaded)
            val firstDriveBlobIds = fakeDrive.remoteBlobs.keys.toSet()

            // Switch to a fresh empty SAF folder B; Backup 2 rotates out Archive 1 and re-encrypts under new keys.
            val (safStorageB, treeUriB) = createSafStorage("saf_folder_b", "BackupsB", logger)
            val r2 =
                createOrchestrator(
                    safStorageB,
                    TestRepoSpec(treeUriB, passphrase, recoveryKey, keepLastN = 1, driveEnabled = true),
                    fakeDrive,
                    logger,
                    sourceFactory,
                ).runBackupNow(1_766_000_120_000L)
            assertEquals("Fresh SAF folder must encrypt both blobs under new keys", 2, r2.newBlobsEncrypted)
            assertEquals("New key-bound blobs must be uploaded to Drive instead of falsely skipped", 2, r2.driveBlobsUploaded)
            assertEquals("Old unreferenced key-bound blobs from rotated-out archive 1 must be pruned", 2, r2.driveBlobsPruned)
            val secondDriveBlobIds = fakeDrive.remoteBlobs.keys.toSet()
            assertNotEquals(firstDriveBlobIds, secondDriveBlobIds)
            assertEquals(setOf(mmsSha, vaultSha), secondDriveBlobIds.map(::extractPlaintextSha256).toSet())

            val (outcome, restoreStore) = restoreLatestFromDrive(fakeDrive, passphrase, logger)
            assertEquals(1, outcome.summary.mmsMessagesInserted)
            assertEquals(1, outcome.summary.vaultItemsRestored)
            assertEquals(2, outcome.summary.attachmentsRestored)
            assertEquals(0, outcome.summary.missingAttachments)
            assertArrayEquals(mmsBytes, restoreStore.restoredAttachmentBytes(mmsSha))
            assertArrayEquals(vaultBytes, restoreStore.restoredAttachmentBytes(vaultSha))
        }

    @Test
    fun consecutiveBackupsInSameLocalSafFolder_reuseKeyBoundStorageId_andUploadZeroDuplicateBlobs() =
        runTest(timeout = 2.minutes) {
            val logger = PrivacySafeLogger()
            val (safStorage, treeUri) = createSafStorage("saf_incremental_reuse", "Incremental", logger)
            val passphrase = "wave-n307-incremental!".toCharArray()
            val recoveryKey = RecoveryKey.generate().printableCode
            val mmsBytes = ByteArray(10 * 1024) { idx -> ((idx * 5 + 1) and 0xFF).toByte() }
            val fakeDrive = FullInMemoryDriveSyncClient()
            val orchestrator =
                createOrchestrator(
                    safStorage,
                    TestRepoSpec(treeUri, passphrase, recoveryKey, keepLastN = 3, driveEnabled = true),
                    fakeDrive,
                    logger,
                ) { now -> singleMmsDataSource(now, mmsBytes) }

            val r1 = orchestrator.runBackupNow(1_766_001_000_000L)
            assertEquals(1, r1.newBlobsEncrypted)
            assertEquals(1, r1.driveBlobsUploaded)
            val firstLocalIds = safStorage.listBlobs(treeUri)
            val firstDriveIds = fakeDrive.remoteBlobs.keys.toSet()
            assertEquals(1, firstLocalIds.size)
            assertEquals(firstLocalIds, firstDriveIds)

            val r2 = orchestrator.runBackupNow(1_766_001_060_000L)
            assertEquals(0, r2.newBlobsEncrypted)
            assertEquals(1, r2.existingBlobsSkipped)
            assertEquals(0, r2.driveBlobsUploaded)
            assertEquals(firstLocalIds, safStorage.listBlobs(treeUri))
            assertEquals(firstDriveIds, fakeDrive.remoteBlobs.keys.toSet())
        }

    @Test
    fun credentialRotation_withUnauthenticatedOlderLocalSafArchive_writesDistinctBlob_andPreservesFailClosedGc() =
        runTest(timeout = 2.minutes) {
            val logger = PrivacySafeLogger()
            val (safStorage, treeUri) = createSafStorage("saf_credential_rotation", "Rotation", logger)
            val passphraseOld = "old-passphrase-n307!".toCharArray()
            val passphraseNew = "new-passphrase-n307!".toCharArray()
            val mmsBytes = ByteArray(14 * 1024) { idx -> ((idx * 23 + 9) and 0xFF).toByte() }
            val mmsSha = PartPayloadHasher.sha256Hex(mmsBytes)
            val noOpDrive = FullInMemoryDriveSyncClient()

            val r1 =
                createOrchestrator(
                    safStorage,
                    TestRepoSpec(treeUri, passphraseOld, RecoveryKey.generate().printableCode, keepLastN = 2),
                    noOpDrive,
                    logger,
                ) { now -> singleMmsDataSource(now, mmsBytes) }.runBackupNow(1_766_002_000_000L)
            val blobIdOld = safStorage.listBlobs(treeUri).single()
            assertEquals(mmsSha, extractPlaintextSha256(blobIdOld))

            val r2 =
                createOrchestrator(
                    safStorage,
                    TestRepoSpec(treeUri, passphraseNew, RecoveryKey.generate().printableCode, keepLastN = 2),
                    noOpDrive,
                    logger,
                ) { now -> singleMmsDataSource(now, mmsBytes) }.runBackupNow(1_766_002_120_000L)

            assertEquals("New credential backup must encrypt under a new key-bound blob ID", 1, r2.newBlobsEncrypted)
            assertEquals("Fail-closed GC must prune 0 blobs while older archive is unauthenticated", 0, r2.safResult.prunedBlobCount)
            val blobsAfterRotation = safStorage.listBlobs(treeUri)
            assertEquals("Both old and new key-bound blobs must coexist without overwriting", 2, blobsAfterRotation.size)
            assertTrue(blobsAfterRotation.contains(blobIdOld))
            assertEquals(setOf(mmsSha), blobsAfterRotation.map(::extractPlaintextSha256).toSet())

            assertSafArchiveRestoresAttachment(safStorage, treeUri, r1.safResult.writtenEntry.uriString, passphraseOld, mmsBytes, logger)
            assertSafArchiveRestoresAttachment(safStorage, treeUri, r2.safResult.writtenEntry.uriString, passphraseNew, mmsBytes, logger)
        }

    @Test
    fun legacySha256Psmsblob_verifiesRestoresViaFallback_andRetainedUntilArchiveRotatesOut() =
        runTest(timeout = 2.minutes) {
            val safRoot = tempFolder.newFolder("saf_legacy_fallback")
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ALegacy"
            val logger = PrivacySafeLogger()
            val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
            val safStorage = SafBackupStorage(gateway, logger)
            val passphrase = "legacy-fallback-n307!".toCharArray()
            val recoveryKeyObj = RecoveryKey.generate()
            val legacyBytes = ByteArray(8 * 1024) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
            val newBytes = ByteArray(8 * 1024) { idx -> ((idx * 29 + 11) and 0xFF).toByte() }
            val legacySha = PartPayloadHasher.sha256Hex(legacyBytes)
            val newSha = PartPayloadHasher.sha256Hex(newBytes)

            var activeBytes = legacyBytes
            val repo =
                TestConfigRepo(
                    spec = TestRepoSpec(treeUri, passphrase, recoveryKeyObj.printableCode, keepLastN = 2),
                    sourceProvider = { now -> singleMmsDataSource(now, activeBytes) },
                )
            val orchestrator = BackupOrchestrator(repo, safStorage, FullInMemoryDriveSyncClient(), logger, argon2Config = fastArgon2)
            val r1 = orchestrator.runBackupNow(1_766_003_000_000L)

            // Rename key-bound blob file to legacy `<sha256>.psmsblob`.
            val blobsDir = File(gateway.folderForUri(treeUri), SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
            val keyBoundFile = blobsDir.listFiles()!!.single { it.name.endsWith(".psmsblob") }
            assertTrue(keyBoundFile.renameTo(File(blobsDir, "$legacySha.psmsblob")))
            assertEquals(setOf(legacySha), safStorage.listBlobs(treeUri))

            val verifyResult = safStorage.verifyLatestBackupSuspend(treeUri, passphrase.copyOf(), recoveryKeyObj)
            assertEquals(r1.safResult.writtenEntry.name, verifyResult.verifiedEntry.name)
            assertEquals(1, verifyResult.verifiedBlobCount)
            assertSafArchiveRestoresAttachment(safStorage, treeUri, r1.safResult.writtenEntry.uriString, passphrase, legacyBytes, logger)

            // Backup 2 (keepLastN=2) retains legacy blob while Archive 1 is retained.
            activeBytes = newBytes
            val r2 = orchestrator.runBackupNow(1_766_003_060_000L)
            assertEquals(0, r2.safResult.prunedBlobCount)
            assertTrue(safStorage.listBlobs(treeUri).contains(legacySha))

            // Backup 3 (keepLastN=1) rotates out Archive 1 and prunes the legacy `<sha256>.psmsblob`.
            repo.updateScheduleConfig(BackupScheduleConfig(keepLastN = 1, wifiOnlyForDriveMirror = false))
            val r3 = orchestrator.runBackupNow(1_766_003_120_000L)
            assertEquals(1, r3.safResult.prunedBlobCount)
            assertEquals(setOf(newSha), safStorage.listBlobs(treeUri).map(::extractPlaintextSha256).toSet())
        }

    private fun createSafStorage(
        folderName: String,
        treeLabel: String,
        logger: PrivacySafeLogger,
    ): Pair<SafBackupStorage, String> {
        val safRoot = tempFolder.newFolder(folderName)
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3A$treeLabel"
        val gateway = DirectoryBackedSafTreeGateway(safRoot).apply { grantPersistablePermission(treeUri) }
        return SafBackupStorage(gateway, logger) to treeUri
    }

    private fun createOrchestrator(
        safStorage: SafBackupStorage,
        spec: TestRepoSpec,
        driveClient: DriveSyncClient,
        logger: PrivacySafeLogger,
        sourceProvider: (Long) -> StreamingBackupDataSource,
    ): BackupOrchestrator =
        BackupOrchestrator(
            configRepository = TestConfigRepo(spec = spec, sourceProvider = sourceProvider),
            safStorage = safStorage,
            driveSyncClient = driveClient,
            logger = logger,
            argon2Config = fastArgon2,
        )

    private suspend fun restoreLatestFromDrive(
        fakeDrive: FullInMemoryDriveSyncClient,
        passphrase: CharArray,
        logger: PrivacySafeLogger,
    ): Pair<RestoreOutcome.Completed, InMemorySmsRestoreStore> {
        val latestRemoteArchive =
            (
                fakeDrive.listRemoteArchives("test-token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                    as DriveArchiveListOutcome.Success
            ).archives.first()
        val restoreStore = InMemorySmsRestoreStore()
        val restoreManager =
            BackupRestoreManager(
                store = restoreStore,
                logger = logger,
                streamingEngine = StreamingBackupEngine(allowCloudBackup = true),
            )
        val driveBlobSource = DriveSidecarBlobSource(fakeDrive, "test-token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        val outcome =
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { fakeDrive.openArchiveBytes(latestRemoteArchive.fileId) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                blobSource = driveBlobSource,
                stagingDirectory = tempFolder.newFolder("drive_restore_staging"),
                storageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA,
            ) as RestoreOutcome.Completed
        return outcome to restoreStore
    }

    @Suppress("LongParameterList")
    private suspend fun assertSafArchiveRestoresAttachment(
        safStorage: SafBackupStorage,
        treeUri: String,
        archiveUri: String,
        passphrase: CharArray,
        expectedBytes: ByteArray,
        logger: PrivacySafeLogger,
    ) {
        val store = InMemorySmsRestoreStore()
        val outcome =
            BackupRestoreManager(store, logger).restoreFromArchiveStream(
                openArchiveStream = { safStorage.openBackupStream(treeUri, archiveUri) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                blobSource = SafSidecarBlobSource(safStorage, treeUri),
                stagingDirectory = tempFolder.newFolder(),
            ) as RestoreOutcome.Completed
        assertEquals(1, outcome.summary.attachmentsRestored)
        assertEquals(0, outcome.summary.missingAttachments)
        assertArrayEquals(expectedBytes, store.restoredAttachmentBytes(PartPayloadHasher.sha256Hex(expectedBytes)))
    }

    private fun singleMmsDataSource(
        now: Long,
        mmsBytes: ByteArray,
    ): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = now

            override fun smsMessages(): Flow<SmsMessageRecord> =
                flowOf(SmsMessageRecord(address = "+919876543210", timestampEpochMs = now, body = "Snapshot $now"))

            override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                flowOf(
                    MmsMessageBackupSource(
                        timestampEpochMs = now,
                        messageBox = 1,
                        messageId = "mms-$now",
                        addresses = listOf(MmsAddressRecord(137, "+919876543210")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    fileName = "photo.jpg",
                                    openBinaryStream = { ByteArrayInputStream(mmsBytes) },
                                ),
                            ),
                    ),
                )
        }

    private fun mmsAndVaultDataSource(
        now: Long,
        mmsBytes: ByteArray,
        vaultBytes: ByteArray,
    ): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = now

            override fun smsMessages(): Flow<SmsMessageRecord> =
                flowOf(SmsMessageRecord(address = "+919876543210", timestampEpochMs = now, body = "Snapshot $now"))

            override fun mmsMessages(): Flow<MmsMessageBackupSource> =
                flowOf(
                    MmsMessageBackupSource(
                        timestampEpochMs = now,
                        messageBox = 1,
                        messageId = "mms-$now",
                        addresses = listOf(MmsAddressRecord(137, "+919876543210")),
                        parts =
                            listOf(
                                MmsPartBackupSource(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    fileName = "mms_photo.jpg",
                                    openBinaryStream = { ByteArrayInputStream(mmsBytes) },
                                ),
                            ),
                    ),
                )

            override fun vaultTrashMmsMessages(): Flow<VaultTrashMmsBackupSource> =
                flowOf(
                    VaultTrashMmsBackupSource(
                        originalMessageMetaId = 42L,
                        threadId = 7L,
                        address = "+919876543210",
                        storageState = "VAULT_OWNED",
                        timestampMillis = now,
                        displayTitle = "Secret Photo",
                        previewSummary = "1 attachment",
                        attachmentCount = 1,
                        mmsPhotoCount = 1,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                        pdu = ArchivedMmsPduRecord(msgBox = 1, dateSeconds = now / 1000L),
                        addresses = emptyList(),
                        parts =
                            listOf(
                                VaultTrashMmsPartBackupSource(
                                    seqOrder = 0,
                                    contentType = "image/png",
                                    fileName = "vault_secret.png",
                                    openBinaryStream = { ByteArrayInputStream(vaultBytes) },
                                ),
                            ),
                    ),
                )
        }

    private class TestRepoSpec(
        val treeUri: String,
        val passphrase: CharArray,
        val recoveryKey: String,
        val keepLastN: Int,
        val driveEnabled: Boolean = false,
    )

    private class TestConfigRepo(
        private val spec: TestRepoSpec,
        private val sourceProvider: (Long) -> StreamingBackupDataSource,
    ) : BackupConfigRepository {
        private var safFolderConfig: SafFolderConfig? =
            SafFolderConfig(
                treeUri = spec.treeUri,
                displayPath = "Backups",
                providerType = SafProviderType.SYNCTHING,
                hasPersistedReadWritePermission = true,
            )
        private var driveSyncStatus: DriveSyncStatus =
            DriveSyncStatus(enabled = spec.driveEnabled, scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        private var scheduleConfig: BackupScheduleConfig =
            BackupScheduleConfig(keepLastN = spec.keepLastN, wifiOnlyForDriveMirror = false)
        private var driveAccessToken: String? = "valid-oauth-token"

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

        override fun getPassphraseChars(): CharArray = spec.passphrase.copyOf()

        override fun getPrintableRecoveryKey(): String = spec.recoveryKey

        override fun getDriveAccessToken(): String? = driveAccessToken

        override fun updateDriveAccessToken(token: String?) {
            driveAccessToken = token
        }

        override fun isUnmeteredWifiConnected(): Boolean = true

        override fun isNetworkAvailable(): Boolean = true

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())

        override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = sourceProvider(nowEpochMs)
    }

    private class FullInMemoryDriveSyncClient : DriveSyncClient {
        override val isSupportedInFlavor: Boolean = true
        val remoteArchives = ConcurrentHashMap<String, Pair<DriveRemoteArchive, ByteArray>>()
        val remoteBlobs = ConcurrentHashMap<String, ByteArray>()
        private val seq = AtomicInteger(0)

        fun openArchiveBytes(fileId: String): InputStream =
            ByteArrayInputStream(remoteArchives[fileId]?.second ?: error("Archive $fileId not found"))

        override suspend fun uploadEncryptedArchiveStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileName: String,
            archiveSizeBytes: Long,
            openArchiveStream: () -> InputStream,
            keepLastN: Int,
        ): DriveUploadOutcome {
            val bytes = openArchiveStream().use { it.readBytes() }
            val nextSeq = seq.incrementAndGet()
            val fileId = "drive-archive-$nextSeq"
            val archive =
                DriveRemoteArchive(
                    fileId = fileId,
                    name = fileName,
                    scopeMode = scopeMode,
                    sizeBytes = bytes.size.toLong(),
                    createdTimeEpochMs = 1_766_000_000_000L + nextSeq * 1_000L,
                )
            remoteArchives[fileId] = archive to bytes
            val sorted =
                remoteArchives.values
                    .map { it.first }
                    .sortedByDescending { it.createdTimeEpochMs ?: 0L }
            val toDelete = sorted.drop(keepLastN)
            toDelete.forEach { remoteArchives.remove(it.fileId) }
            return DriveUploadOutcome.Success(
                fileId = fileId,
                folderId = "drive-folder",
                rotatedOutCount = toDelete.size,
            )
        }

        override suspend fun listRemoteArchives(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): DriveArchiveListOutcome =
            DriveArchiveListOutcome.Success(
                remoteArchives.values
                    .map { it.first }
                    .sortedByDescending { it.createdTimeEpochMs ?: 0L },
            )

        override suspend fun openRemoteArchiveInputStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileId: String,
        ): InputStream = openArchiveBytes(fileId)

        override suspend fun listRemoteBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): Set<String> = remoteBlobs.keys.toSet()

        override suspend fun blobExists(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            sha256Hex: String,
        ): Boolean = remoteBlobs.containsKey(SidecarBlobCipher.validateBlobStorageId(sha256Hex))

        override suspend fun uploadEncryptedBlobStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            sha256Hex: String,
            encryptedSizeBytes: Long,
            openBlobStream: () -> InputStream,
        ): DriveUploadOutcome {
            val canonicalId = SidecarBlobCipher.validateBlobStorageId(sha256Hex)
            val bytes = openBlobStream().use { it.readBytes() }
            remoteBlobs[canonicalId] = bytes
            return DriveUploadOutcome.Success(
                fileId = "blob-$canonicalId",
                folderId = "blobs-folder",
                rotatedOutCount = 0,
            )
        }

        override suspend fun openRemoteBlobInputStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            sha256Hex: String,
        ): InputStream {
            val canonicalId = SidecarBlobCipher.validateBlobStorageId(sha256Hex)
            val bytes = remoteBlobs[canonicalId] ?: throw FileNotFoundException("Missing remote blob $canonicalId")
            return ByteArrayInputStream(bytes)
        }

        override suspend fun pruneUnreferencedBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            referencedBlobShas: Set<String>,
        ): Int {
            val referencedLower = referencedBlobShas.map { it.lowercase() }.toSet()
            val toDelete = remoteBlobs.keys.toList().filter { it.lowercase() !in referencedLower }
            toDelete.forEach { remoteBlobs.remove(it) }
            return toDelete.size
        }
    }
}
