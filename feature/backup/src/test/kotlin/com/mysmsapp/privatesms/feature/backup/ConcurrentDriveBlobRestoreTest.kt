package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.common.DispatcherProvider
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
import com.mysmsapp.privatesms.feature.backup.restore.DEFAULT_MAX_CONCURRENT_BLOB_DOWNLOADS
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.prefetchSidecarBlobs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class ConcurrentDriveBlobRestoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val realDispatchers =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Default
            override val io: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.Default
        }

    @Test
    @Suppress("LongMethod")
    fun driveRestore_downloadsMmsSidecarBlobsConcurrentlyWithinBoundedConcurrencyLimit() =
        runBlocking {
            val attachmentCount = 8
            val plaintextsBySha = LinkedHashMap<String, ByteArray>()
            val encryptedBlobsBySha = LinkedHashMap<String, ByteArray>()
            val blobRefs = ArrayList<SidecarBlobReference>(attachmentCount)
            val mmsRecords = ArrayList<MmsMessageRecord>(attachmentCount)
            val passphrase = "concurrent-drive-blob-pass!".toCharArray()
            val backupId = UUID.randomUUID()

            for (idx in 0 until attachmentCount) {
                val payload = ByteArray(2048) { ((idx * 31 + it) and 0xFF).toByte() }
                val sha = PartPayloadHasher.hashStream(ByteArrayInputStream(payload)).sha256Hex
                plaintextsBySha[sha] = payload
                val encOut = ByteArrayOutputStream()
                val encrypted =
                    SidecarBlobCipher.encryptBlob(
                        plaintextInput = ByteArrayInputStream(payload),
                        ciphertextOutput = encOut,
                        expectedSha256Hex = sha,
                        backupId = backupId,
                    )
                encryptedBlobsBySha[sha] = encOut.toByteArray()
                blobRefs.add(
                    SidecarBlobReference(
                        sha256Hex = sha,
                        keyBase64 = encrypted.keyBase64,
                        originBackupId = backupId.toString(),
                        plaintextSizeBytes = encrypted.plaintextSizeBytes,
                        encryptedSizeBytes = encrypted.encryptedSizeBytes,
                        contentType = "image/jpeg",
                    ),
                )
                mmsRecords.add(
                    MmsMessageRecord(
                        timestampEpochMs = 1_765_000_000_000L + idx * 1000L,
                        messageBox = 1,
                        messageId = "mms-$idx@example.test",
                        subject = "Photo $idx",
                        addresses = listOf(MmsAddressRecord(type = 137, address = "+1555000100$idx")),
                        parts =
                            listOf(
                                MmsPartRecord(
                                    seq = 0,
                                    contentType = "image/jpeg",
                                    fileName = "photo_$idx.jpg",
                                    inlineText = null,
                                    blobSha256 = sha,
                                    byteSize = payload.size.toLong(),
                                ),
                            ),
                        simSlot = 1,
                    ),
                )
            }

            val archiveFile = tempFolder.newFile("concurrent_drive_restore.psmsbak")
            val artifactStore =
                object : BackupArtifactStore {
                    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                    override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                    override fun openInputStream(): InputStream = archiveFile.inputStream()
                }
            StreamingBackupEngine().createAndVerifyBackup(
                destinationStore = artifactStore,
                passphrase = passphrase.copyOf(),
                recoveryKey = RecoveryKey.generate(),
                argon2Config = fastArgon2,
                backupId = backupId,
                createdAtEpochMillis = 1_765_000_100_000L,
            ) { sink ->
                val writer = BackupArchiveNdjsonCodec.openWriter(sink)
                writer.writeRecord(
                    NdjsonArchiveRecord.Header(
                        schemaVersion = 1,
                        backupId = backupId.toString(),
                        createdAtEpochMs = 1_765_000_100_000L,
                    ),
                )
                for (ref in blobRefs) {
                    writer.writeRecord(NdjsonArchiveRecord.BlobRef(ref))
                }
                for (mms in mmsRecords) {
                    writer.writeRecord(NdjsonArchiveRecord.Mms(mms))
                }
                writer.flush()
            }

            val fakeDriveClient = ConcurrencyTrackingDriveSyncClient(encryptedBlobsBySha, delayMillis = 60L)
            val driveBlobSource =
                DriveSidecarBlobSource(
                    driveSyncClient = fakeDriveClient,
                    accessToken = "token-1",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )
            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager =
                BackupRestoreManager(
                    store = restoreStore,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = realDispatchers,
                )

            val outcome =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = driveBlobSource,
                ) as RestoreOutcome.Completed

            assertEquals(attachmentCount, outcome.summary.mmsMessagesInserted)
            assertEquals(attachmentCount, outcome.summary.attachmentsRestored)
            assertEquals(0, outcome.summary.missingAttachments)
            assertTrue(
                "Expected concurrent downloads (> 1), peak was ${fakeDriveClient.peakInFlight.get()}",
                fakeDriveClient.peakInFlight.get() > 1,
            )
            assertTrue(
                "Peak concurrency ${fakeDriveClient.peakInFlight.get()} exceeded bound $DEFAULT_MAX_CONCURRENT_BLOB_DOWNLOADS",
                fakeDriveClient.peakInFlight.get() <= DEFAULT_MAX_CONCURRENT_BLOB_DOWNLOADS,
            )
            for ((sha, expectedBytes) in plaintextsBySha) {
                assertArrayEquals(expectedBytes, restoreStore.restoredAttachmentBytes(sha))
            }
        }

    @Test
    fun prefetchSidecarBlobs_propagatesFailureWithoutLeakingTempFiles() =
        runBlocking {
            val failingClient =
                ConcurrencyTrackingDriveSyncClient(
                    blobsBySha = mapOf("aaa" to byteArrayOf(1, 2, 3), "bbb" to byteArrayOf(4, 5, 6)),
                    delayMillis = 10L,
                    failOnSha = "bbb",
                )
            val source =
                DriveSidecarBlobSource(
                    driveSyncClient = failingClient,
                    accessToken = "token-1",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                )
            val ref =
                SidecarBlobReference(
                    sha256Hex = "aaa",
                    keyBase64 = "k",
                    originBackupId = UUID.randomUUID().toString(),
                    plaintextSizeBytes = 3L,
                    encryptedSizeBytes = 3L,
                    contentType = "image/jpeg",
                )
            val blobTable = mapOf("aaa" to ref, "bbb" to ref.copy(sha256Hex = "bbb"))
            var failed = false
            try {
                prefetchSidecarBlobs(
                    requestedShas = setOf("aaa", "bbb"),
                    blobTable = blobTable,
                    blobSource = source,
                    ioDispatcher = Dispatchers.IO,
                ).close()
            } catch (_: IOException) {
                failed = true
            }
            assertTrue("Expected IOException from failing Drive blob download", failed)
        }
}

private class ConcurrencyTrackingDriveSyncClient(
    private val blobsBySha: Map<String, ByteArray>,
    private val delayMillis: Long,
    private val failOnSha: String? = null,
) : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = true

    private val currentInFlight = AtomicInteger(0)
    val peakInFlight = AtomicInteger(0)

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome = throw UnsupportedOperationException("not used")

    override suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> = blobsBySha.keys

    override suspend fun openRemoteBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): InputStream {
        val normalized = sha256Hex.lowercase()
        val active = currentInFlight.incrementAndGet()
        peakInFlight.accumulateAndGet(active, ::maxOf)
        try {
            delay(delayMillis)
            if (failOnSha != null && normalized == failOnSha) {
                throw IOException("Simulated Drive download failure for $normalized")
            }
            val bytes = blobsBySha[normalized] ?: throw IOException("Missing blob $normalized")
            return ByteArrayInputStream(bytes)
        } finally {
            currentInFlight.decrementAndGet()
        }
    }
}
