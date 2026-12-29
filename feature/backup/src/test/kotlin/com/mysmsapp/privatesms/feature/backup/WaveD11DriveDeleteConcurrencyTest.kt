package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteAllOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveDeleteOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.ui.DriveDeleteAllResult
import com.mysmsapp.privatesms.feature.backup.ui.DriveSingleDeleteResult
import com.mysmsapp.privatesms.feature.backup.ui.deleteAllDriveBackupsForActiveScope
import com.mysmsapp.privatesms.feature.backup.ui.deleteSingleDriveArchiveWithSafeBlobPruning
import com.mysmsapp.privatesms.feature.backup.ui.formatDriveAuthErrorMessage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class WaveD11DriveDeleteConcurrencyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val testBlobKeyBase64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

    private fun buildEncryptedArchiveWithBlobRef(
        passphrase: CharArray,
        blobShaHex: String,
        originBackupId: String = UUID.randomUUID().toString(),
        keyBase64: String = testBlobKeyBase64,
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
            recoveryKey = RecoveryKey.generate(),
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
            writer.writeRecord(
                NdjsonArchiveRecord.BlobRef(
                    SidecarBlobReference(
                        sha256Hex = blobShaHex,
                        keyBase64 = keyBase64,
                        plaintextSizeBytes = 128L,
                        contentType = "image/jpeg",
                        originBackupId = originBackupId,
                    ),
                ),
            )
            writer.flush()
        }
        return archiveFile.readBytes()
    }

    private fun expectedReferencedBlobIds(
        shas: List<String>,
        originBackupIds: List<String>,
    ): Set<String> =
        shas.toSet() +
            shas.indices.map { idx ->
                SidecarBlobCipher.blobStorageId(shas[idx], originBackupIds[idx], testBlobKeyBase64)
            }

    @Test
    fun deleteSingleArchive_verifiesRemainingArchivesInParallelWithBoundedConcurrency() =
        runBlocking {
            val passphrase = "drive-parallel-verify!".toCharArray()
            val shas = (1..4).map { i -> i.toString().repeat(64) }
            val originBackupIds = shas.map { UUID.randomUUID().toString() }
            val archiveBytesById =
                shas
                    .mapIndexed { idx, sha ->
                        "rem-${idx + 1}" to buildEncryptedArchiveWithBlobRef(passphrase, sha, originBackupIds[idx])
                    }.toMap()
            val expectedReferencedBlobIds = expectedReferencedBlobIds(shas, originBackupIds)
            val remainingArchives =
                archiveBytesById.keys.map { id ->
                    DriveRemoteArchive(
                        fileId = id,
                        name = "$id.psmsbak",
                        scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                    )
                }

            val activeDownloads = AtomicInteger(0)
            val peakDownloads = AtomicInteger(0)
            val prunedReferencedSet = AtomicReference<Set<String>?>(null)

            val fakeSyncClient =
                FakeDriveSyncClient(
                    remainingArchives = remainingArchives,
                    remoteBlobs = expectedReferencedBlobIds + "f".repeat(64),
                    openArchive = { fileId ->
                        val current = activeDownloads.incrementAndGet()
                        peakDownloads.updateAndGet { maxOf(it, current) }
                        try {
                            delay(100L)
                            ByteArrayInputStream(archiveBytesById.getValue(fileId))
                        } finally {
                            activeDownloads.decrementAndGet()
                        }
                    },
                    onPrune = { refs ->
                        prunedReferencedSet.set(refs)
                        3
                    },
                )

            val result =
                deleteSingleDriveArchiveWithSafeBlobPruning(
                    archive = DriveRemoteArchive("del-0", "del-0.psmsbak", scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN),
                    configRepository = FakeBackupConfigRepository(passphrase),
                    driveOAuthClient = FakeDriveOAuthClient,
                    driveSyncClient = fakeSyncClient,
                    nowEpochMs = 1_766_000_100_000L,
                    ioDispatcher = Dispatchers.IO,
                    maxConcurrentArchiveDownloads = 2,
                )

            assertTrue("Expected Success, got $result", result is DriveSingleDeleteResult.Success)
            val success = result as DriveSingleDeleteResult.Success
            assertEquals(3, success.prunedBlobCount)
            assertNull(success.skippedBlobPruningReason)
            assertEquals(expectedReferencedBlobIds, prunedReferencedSet.get())
            assertTrue("Expected concurrent downloads (>1), peak=${peakDownloads.get()}", peakDownloads.get() > 1)
            assertTrue("Expected peak concurrency <= 2, peak=${peakDownloads.get()}", peakDownloads.get() <= 2)
        }

    @Test
    fun deleteSingleArchive_skipsBlobPruningWhenAnyRemainingArchiveFailsVerification() =
        runBlocking {
            val passphrase = "drive-fail-verify!".toCharArray()
            val goodBytes = buildEncryptedArchiveWithBlobRef(passphrase, "a".repeat(64))
            val pruneCalled = AtomicBoolean(false)
            val remainingArchives =
                listOf(
                    DriveRemoteArchive("rem-ok", "rem-ok.psmsbak", scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN),
                    DriveRemoteArchive("rem-bad", "rem-bad.psmsbak", scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN),
                )

            val fakeSyncClient =
                FakeDriveSyncClient(
                    remainingArchives = remainingArchives,
                    remoteBlobs = setOf("a".repeat(64), "f".repeat(64)),
                    openArchive = { fileId ->
                        if (fileId == "rem-bad") {
                            ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) // corrupt archive
                        } else {
                            delay(50L)
                            ByteArrayInputStream(goodBytes)
                        }
                    },
                    onPrune = {
                        pruneCalled.set(true)
                        1
                    },
                )

            val result =
                deleteSingleDriveArchiveWithSafeBlobPruning(
                    archive = DriveRemoteArchive("del-1", "del-1.psmsbak", scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN),
                    configRepository = FakeBackupConfigRepository(passphrase),
                    driveOAuthClient = FakeDriveOAuthClient,
                    driveSyncClient = fakeSyncClient,
                    nowEpochMs = 1_766_000_100_000L,
                    ioDispatcher = Dispatchers.IO,
                    maxConcurrentArchiveDownloads = 2,
                )

            assertTrue(result is DriveSingleDeleteResult.Success)
            val success = result as DriveSingleDeleteResult.Success
            assertEquals(0, success.prunedBlobCount)
            assertNotNull(success.skippedBlobPruningReason)
            assertTrue("pruneUnreferencedBlobs must not run when verification fails", !pruneCalled.get())
        }

    @Test
    fun deleteSingleArchive_propagatesCancellationExceptionWithoutSwallowing() =
        runBlocking {
            val passphrase = "drive-cancel-verify!".toCharArray()
            val remainingArchives =
                listOf(
                    DriveRemoteArchive("rem-1", "rem-1.psmsbak", scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN),
                    DriveRemoteArchive("rem-2", "rem-2.psmsbak", scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN),
                )

            val fakeSyncClient =
                FakeDriveSyncClient(
                    remainingArchives = remainingArchives,
                    remoteBlobs = setOf("f".repeat(64)),
                    openArchive = {
                        delay(5_000L)
                        ByteArrayInputStream(ByteArray(0))
                    },
                )

            val deferred =
                async {
                    deleteSingleDriveArchiveWithSafeBlobPruning(
                        archive = DriveRemoteArchive("del-2", "del-2.psmsbak", scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN),
                        configRepository = FakeBackupConfigRepository(passphrase),
                        driveOAuthClient = FakeDriveOAuthClient,
                        driveSyncClient = fakeSyncClient,
                        nowEpochMs = 1_766_000_100_000L,
                        ioDispatcher = Dispatchers.IO,
                        maxConcurrentArchiveDownloads = 2,
                    )
                }

            delay(80L)
            deferred.cancel(CancellationException("User cancelled delete"))
            try {
                deferred.await()
                fail("Expected CancellationException to propagate")
            } catch (_: CancellationException) {
                // Expected
            }
        }

    @Test
    fun deleteAllDriveBackupsForActiveScope_mapsAuthAndTransientFailures() =
        runBlocking {
            val configRepository = FakeBackupConfigRepository("pass".toCharArray())

            val authFailure =
                deleteAllDriveBackupsForActiveScope(
                    configRepository = configRepository,
                    driveOAuthClient = FakeDriveOAuthClient,
                    driveSyncClient =
                        FakeDriveSyncClient(
                            remainingArchives = emptyList(),
                            openArchive = { ByteArrayInputStream(ByteArray(0)) },
                            deleteAllOutcome =
                                DriveDeleteAllOutcome.Failure(
                                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                                    diagnosticCode = "blob_delete_http_401",
                                ),
                        ),
                    nowEpochMs = 1_766_000_100_000L,
                    ioDispatcher = Dispatchers.IO,
                )
            assertTrue(authFailure is DriveDeleteAllResult.Failed)
            assertEquals(
                formatDriveAuthErrorMessage(DriveOAuthErrorType.INVALID_GRANT, "blob_delete_http_401"),
                (authFailure as DriveDeleteAllResult.Failed).message,
            )

            val transientFailure =
                deleteAllDriveBackupsForActiveScope(
                    configRepository = configRepository,
                    driveOAuthClient = FakeDriveOAuthClient,
                    driveSyncClient =
                        FakeDriveSyncClient(
                            remainingArchives = emptyList(),
                            openArchive = { ByteArrayInputStream(ByteArray(0)) },
                            deleteAllOutcome =
                                DriveDeleteAllOutcome.Failure(
                                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                                    diagnosticCode = "blob_delete_http_500",
                                ),
                        ),
                    nowEpochMs = 1_766_000_100_000L,
                    ioDispatcher = Dispatchers.IO,
                )
            assertTrue(transientFailure is DriveDeleteAllResult.Failed)
            assertEquals(
                "Could not delete cloud backups from Google Drive. Please try again.",
                (transientFailure as DriveDeleteAllResult.Failed).message,
            )
        }

    private class FakeDriveSyncClient(
        private val remainingArchives: List<DriveRemoteArchive>,
        private val openArchive: suspend (String) -> InputStream,
        private val remoteBlobs: Set<String> = emptySet(),
        private val onPrune: suspend (Set<String>) -> Int = { 0 },
        private val deleteAllOutcome: DriveDeleteAllOutcome = DriveDeleteAllOutcome.Success(0, 0),
    ) : DriveSyncClient {
        override val isSupportedInFlavor: Boolean = true

        override suspend fun uploadEncryptedArchiveStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileName: String,
            archiveSizeBytes: Long,
            openArchiveStream: () -> InputStream,
            keepLastN: Int,
        ): DriveUploadOutcome = DriveUploadOutcome.Failure(DriveOAuthErrorType.NETWORK_UNAVAILABLE, "unused")

        override suspend fun deleteRemoteArchive(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileId: String,
        ): DriveDeleteOutcome = DriveDeleteOutcome.Success(fileId)

        override suspend fun listRemoteArchives(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): DriveArchiveListOutcome = DriveArchiveListOutcome.Success(remainingArchives)

        override suspend fun openRemoteArchiveInputStream(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            fileId: String,
        ): InputStream = openArchive(fileId)

        override suspend fun listRemoteBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): Set<String> = remoteBlobs

        override suspend fun pruneUnreferencedBlobs(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
            referencedBlobShas: Set<String>,
        ): Int = onPrune(referencedBlobShas)

        override suspend fun deleteAllRemoteBackups(
            accessToken: String,
            scopeMode: DriveSyncScopeMode,
        ): DriveDeleteAllOutcome = deleteAllOutcome
    }

    private class FakeBackupConfigRepository(
        private val passphrase: CharArray,
    ) : BackupConfigRepository {
        private val recoveryKey = RecoveryKey.generate()

        override fun getScheduleConfig(): BackupScheduleConfig = BackupScheduleConfig()

        override fun updateScheduleConfig(config: BackupScheduleConfig) = Unit

        override fun getSafFolderConfig(): SafFolderConfig? = null

        override fun updateSafFolderConfig(config: SafFolderConfig?) = Unit

        override fun getDriveSyncStatus(): DriveSyncStatus =
            DriveSyncStatus(
                scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
            )

        override fun updateDriveSyncStatus(status: DriveSyncStatus) = Unit

        override fun getDriveAccessToken(): String = "valid-access-token"

        override fun updateDriveAccessToken(token: String?) = Unit

        override fun getDriveRefreshToken(): String = "refresh-token"

        override fun getDriveAccessTokenExpiresAtEpochMs(): Long = 1_766_999_999_999L

        override fun getPassphraseChars(): CharArray = passphrase.copyOf()

        override fun getPrintableRecoveryKey(): String = recoveryKey.printableCode

        override fun isUnmeteredWifiConnected(): Boolean = true

        override fun isNetworkAvailable(): Boolean = true

        override suspend fun collectCurrentPayload(nowEpochMs: Long): com.mysmsapp.privatesms.core.model.BackupPayload = error("unused")
    }

    private object FakeDriveOAuthClient : DriveOAuthClient {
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
}
