package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveSidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class DriveRestoreConcurrencyAndCancellationTest {
    @Test
    fun driveSidecarBlobSource_coalescesConcurrentIndexFetches_andAllowsFollowerCancellationWithoutBlockingLeader() =
        runTest {
            val listCalls = AtomicInteger(0)
            val leaderStarted = CompletableDeferred<Unit>()
            val releaseList = CompletableDeferred<Set<String>>()
            val targetSha = "%064x".format(42)

            val fakeDrive =
                object : DriveSyncClient {
                    override val isSupportedInFlavor: Boolean = true

                    override suspend fun uploadEncryptedArchive(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        encryptedPsmsbakBytes: ByteArray,
                        keepLastN: Int,
                    ): DriveUploadOutcome = throw UnsupportedOperationException()

                    override suspend fun uploadEncryptedArchiveStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        archiveSizeBytes: Long,
                        openArchiveStream: () -> InputStream,
                        keepLastN: Int,
                    ): DriveUploadOutcome = throw UnsupportedOperationException()

                    override suspend fun listRemoteBlobs(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                    ): Set<String> {
                        listCalls.incrementAndGet()
                        leaderStarted.complete(Unit)
                        return releaseList.await()
                    }
                }

            val source = DriveSidecarBlobSource(fakeDrive, "ya29.token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

            val leaderJob = async { source.blobExistsSuspend(targetSha) }
            leaderStarted.await()

            val cancelledFollower = launch { source.blobExistsSuspend(targetSha) }
            val survivingFollower = async { source.blobExistsSuspend(targetSha) }
            delay(10)

            // Cancelling one waiter must return promptly without cancelling leader or surviving follower.
            cancelledFollower.cancelAndJoin()
            assertTrue(leaderJob.isActive)
            assertTrue(survivingFollower.isActive)

            releaseList.complete(setOf(targetSha.uppercase()))

            assertTrue(leaderJob.await())
            assertTrue(survivingFollower.await())
            assertEquals(1, listCalls.get())
            assertFalse(source.blobExistsSuspend("%064x".format(99)))
            assertEquals(1, listCalls.get())
        }

    @Test
    fun driveSidecarBlobSource_clearsSingleFlightSlotOnFailure_soRetrySucceeds() =
        runTest {
            val attempts = AtomicInteger(0)
            val sha = "%064x".format(7)

            val flakyDrive =
                object : DriveSyncClient {
                    override val isSupportedInFlavor: Boolean = true

                    override suspend fun uploadEncryptedArchive(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        encryptedPsmsbakBytes: ByteArray,
                        keepLastN: Int,
                    ): DriveUploadOutcome = throw UnsupportedOperationException()

                    override suspend fun uploadEncryptedArchiveStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        archiveSizeBytes: Long,
                        openArchiveStream: () -> InputStream,
                        keepLastN: Int,
                    ): DriveUploadOutcome = throw UnsupportedOperationException()

                    override suspend fun listRemoteBlobs(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                    ): Set<String> {
                        if (attempts.incrementAndGet() == 1) {
                            throw IOException("transient network error")
                        }
                        return setOf(sha)
                    }
                }

            val source = DriveSidecarBlobSource(flakyDrive, "ya29.retry", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

            try {
                source.blobExistsSuspend(sha)
                fail("Expected IOException on first attempt")
            } catch (_: IOException) {
                // expected
            }

            assertTrue(source.blobExistsSuspend(sha))
            assertEquals(2, attempts.get())
        }

    @Test
    fun driveSidecarBlobSource_clearsSingleFlightSlotOnLeaderCancellation_soNextCallerSucceeds() =
        runTest {
            val attempts = AtomicInteger(0)
            val firstStarted = CompletableDeferred<Unit>()
            val sha = "%064x".format(8)

            val drive =
                object : DriveSyncClient {
                    override val isSupportedInFlavor: Boolean = true

                    override suspend fun uploadEncryptedArchive(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        encryptedPsmsbakBytes: ByteArray,
                        keepLastN: Int,
                    ): DriveUploadOutcome = throw UnsupportedOperationException()

                    override suspend fun uploadEncryptedArchiveStream(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                        fileName: String,
                        archiveSizeBytes: Long,
                        openArchiveStream: () -> InputStream,
                        keepLastN: Int,
                    ): DriveUploadOutcome = throw UnsupportedOperationException()

                    override suspend fun listRemoteBlobs(
                        accessToken: String,
                        scopeMode: DriveSyncScopeMode,
                    ): Set<String> {
                        if (attempts.incrementAndGet() == 1) {
                            firstStarted.complete(Unit)
                            CompletableDeferred<Unit>().await()
                        }
                        return setOf(sha)
                    }
                }

            val source = DriveSidecarBlobSource(drive, "ya29.cancel", DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            val cancelledLeader = launch { source.blobExistsSuspend(sha) }
            firstStarted.await()
            cancelledLeader.cancelAndJoin()

            assertTrue(source.blobExistsSuspend(sha))
            assertEquals(2, attempts.get())
        }

    @Test
    fun driveRestore_invokesZeroBlockingBlobSourceMethods() =
        runTest {
            val passphrase = "drive-nonblocking-pass".toCharArray()
            val (archiveBytes, blobSha, encryptedBlobBytes) = buildDriveMmsArchiveWithEncryptedBlob(passphrase)
            val blockingCalls = AtomicInteger(0)
            val suspendCalls = AtomicInteger(0)
            val strictNonBlockingBlobSource =
                object : SidecarBlobSource {
                    override val supportsConcurrentDownloads: Boolean = true

                    override fun blobExists(sha256Hex: String): Boolean {
                        blockingCalls.incrementAndGet()
                        throw AssertionError("Blocking blobExists() must not be called during Drive restore")
                    }

                    override fun openBlobInputStream(sha256Hex: String): InputStream {
                        blockingCalls.incrementAndGet()
                        throw AssertionError("Blocking openBlobInputStream() must not be called during Drive restore")
                    }

                    override suspend fun blobExistsSuspend(sha256Hex: String): Boolean {
                        suspendCalls.incrementAndGet()
                        return sha256Hex.equals(blobSha, ignoreCase = true)
                    }

                    override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
                        suspendCalls.incrementAndGet()
                        return ByteArrayInputStream(encryptedBlobBytes)
                    }
                }

            val store = InMemorySmsRestoreStore()
            val manager = BackupRestoreManager(store, PrivacySafeLogger(), StreamingBackupEngine(allowCloudBackup = true))
            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = {
                        delay(1)
                        ByteArrayInputStream(archiveBytes)
                    },
                    credential = BackupUnlockCredential.Passphrase(passphrase),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = strictNonBlockingBlobSource,
                    storageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA,
                )

            assertTrue(outcome is RestoreOutcome.Completed)
            val summary = (outcome as RestoreOutcome.Completed).summary
            assertEquals(1, summary.mmsMessagesInserted)
            assertEquals(1, summary.attachmentsRestored)
            assertEquals(0, blockingCalls.get())
            assertTrue(suspendCalls.get() >= 2)
        }

    private fun buildDriveMmsArchiveWithEncryptedBlob(passphrase: CharArray): Triple<ByteArray, String, ByteArray> {
        val backupId = UUID.randomUUID()
        val mediaBytes = "drive-media-payload".toByteArray()
        val sha = PartPayloadHasher.hashStream(ByteArrayInputStream(mediaBytes)).sha256Hex
        val encryptedBlobOut = ByteArrayOutputStream()
        val encResult =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(mediaBytes),
                ciphertextOutput = encryptedBlobOut,
                expectedSha256Hex = sha,
                backupId = backupId,
            )
        val blobRef =
            SidecarBlobReference(
                sha256Hex = encResult.sha256Hex,
                keyBase64 = encResult.keyBase64,
                originBackupId = encResult.originBackupId.toString(),
                plaintextSizeBytes = encResult.plaintextSizeBytes,
                encryptedSizeBytes = encResult.encryptedSizeBytes,
                contentType = "image/jpeg",
            )
        val archiveOut = ByteArrayOutputStream()
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream() = archiveOut

                    override fun openInputStream() = ByteArrayInputStream(archiveOut.toByteArray())
                },
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = Argon2idConfig(memoryKiB = 16384, iterations = 2, parallelism = 1),
            backupId = backupId,
        ) { out ->
            writeDriveMmsRecords(out, backupId, sha, mediaBytes.size.toLong(), blobRef)
        }
        return Triple(archiveOut.toByteArray(), sha, encryptedBlobOut.toByteArray())
    }

    private fun writeDriveMmsRecords(
        out: java.io.OutputStream,
        backupId: UUID,
        sha: String,
        mediaSizeBytes: Long,
        blobRef: SidecarBlobReference,
    ) {
        val writer = BackupArchiveNdjsonCodec.openWriter(out)
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = 15,
                backupId = backupId.toString(),
                createdAtEpochMs = 1_765_000_000_000L,
                appVersion = "1.0.0",
            ),
        )
        writer.writeRecord(
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    timestampEpochMs = 1_765_000_000_000L,
                    messageBox = 1,
                    addresses = listOf(MmsAddressRecord(type = 137, address = "+15550001111")),
                    parts =
                        listOf(
                            MmsPartRecord(
                                seq = 0,
                                contentType = "image/jpeg",
                                fileName = "photo.jpg",
                                blobSha256 = sha,
                                byteSize = mediaSizeBytes,
                            ),
                        ),
                ),
            ),
        )
        writer.writeRecord(NdjsonArchiveRecord.BlobRef(blobRef))
        writer.flush()
    }
}
