package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.Argon2idEngine
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.BouncyCastleArgon2Engine
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafBlobIndex
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

class WaveN1292SafParallelIoTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AWaveN1292Saf"

    @Test
    fun verifyLatestBackupSuspend_failsFastAndCancelsSiblingsWhenBlobIsCorrupted() =
        runBlocking(Dispatchers.IO) {
            val root = tempFolder.newFolder("verify_fail_fast")
            val baseGateway = DirectoryBackedSafTreeGateway(root).apply { grantPersistablePermission(treeUri) }
            val passphrase = "verify-fail-fast-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val backupId = UUID.randomUUID()

            val blobRefs = (0 until 12).map { idx -> writeValidSidecarBlob(baseGateway, backupId, "blob-payload-$idx") }
            val corruptedRef = blobRefs[1]
            val corruptedStorageId =
                SidecarBlobCipher.blobStorageId(corruptedRef.sha256Hex, backupId, corruptedRef.keyBase64)
            baseGateway.writeBlobStream(treeUri, corruptedStorageId) { out ->
                out.write("corrupted-ciphertext".encodeToByteArray())
            }
            writeArchiveWithBlobRefs(
                gateway = baseGateway,
                fileName = "sms-backup-20260101-000001.psmsbak",
                epochMs = 1_767_225_601_000L,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                backupId = backupId,
                blobRefs = blobRefs,
            )

            val blobOpens = AtomicInteger(0)
            val slowGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openBlobIndex(treeUri: String): SafBlobIndex = super.openBlobIndex(treeUri)

                    override fun openBlobInputStream(
                        treeUri: String,
                        sha256Hex: String,
                    ): InputStream {
                        blobOpens.incrementAndGet()
                        if (sha256Hex != corruptedStorageId) {
                            Thread.sleep(60L)
                        }
                        return baseGateway.openBlobInputStream(treeUri, sha256Hex)
                    }
                }
            val storage =
                SafBackupStorage(
                    gateway = slowGateway,
                    logger = PrivacySafeLogger(),
                    maxConcurrentSafOperations = 4,
                )

            try {
                storage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey)
                fail("Expected verification failure for corrupted sidecar blob")
            } catch (e: Exception) {
                assertTrue(
                    "Expected GeneralSecurityException or IOException, got ${e::class.java.name}",
                    e is GeneralSecurityException || e is IOException,
                )
            }
            assertTrue(
                "Expected fail-fast sibling cancellation to avoid opening all 12 blobs, opened=${blobOpens.get()}",
                blobOpens.get() < blobRefs.size,
            )
        }

    @Test
    fun verifyLatestBackupSuspend_failsFastWhenBlobIsMissing() =
        runBlocking(Dispatchers.IO) {
            val root = tempFolder.newFolder("verify_missing_blob")
            val baseGateway = DirectoryBackedSafTreeGateway(root).apply { grantPersistablePermission(treeUri) }
            val passphrase = "verify-missing-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val backupId = UUID.randomUUID()

            val blobRefs = (0 until 6).map { idx -> writeValidSidecarBlob(baseGateway, backupId, "missing-test-$idx") }
            val missingStorageId =
                SidecarBlobCipher.blobStorageId(blobRefs[0].sha256Hex, backupId, blobRefs[0].keyBase64)
            assertTrue(baseGateway.deleteBlob(treeUri, missingStorageId))

            writeArchiveWithBlobRefs(
                gateway = baseGateway,
                fileName = "sms-backup-20260101-000002.psmsbak",
                epochMs = 1_767_225_602_000L,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                backupId = backupId,
                blobRefs = blobRefs,
            )
            val storage =
                SafBackupStorage(
                    gateway = baseGateway,
                    logger = PrivacySafeLogger(),
                    maxConcurrentSafOperations = 4,
                )
            try {
                storage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey)
                fail("Expected FileNotFoundException for missing sidecar blob")
            } catch (_: FileNotFoundException) {
                // Expected
            }
        }

    @Test
    fun deleteArchiveWithSafeBlobPruningSuspend_failClosedDeletesZeroBlobsAndCancelsSiblings() =
        runBlocking(Dispatchers.IO) {
            val root = tempFolder.newFolder("gc_fail_closed")
            val baseGateway = DirectoryBackedSafTreeGateway(root).apply { grantPersistablePermission(treeUri) }
            val passphrase = "gc-fail-closed-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()

            val orphanRefs = (0 until 3).map { idx -> writeValidSidecarBlob(baseGateway, UUID.randomUUID(), "orphan-$idx") }
            val toDelete =
                writeArchiveWithBlobRefs(
                    gateway = baseGateway,
                    fileName = "sms-backup-20260101-000010.psmsbak",
                    epochMs = 1_767_225_610_000L,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    backupId = UUID.randomUUID(),
                    blobRefs = orphanRefs,
                )
            // Write 6 retained archives where the first scanned is corrupted and the rest are valid.
            val corruptArchive =
                baseGateway
                    .openArchiveOutputStream(treeUri, "sms-backup-20260101-000009.psmsbak", 1_767_225_609_000L)
                    .let { session ->
                        session.outputStream.use { it.write("not-a-valid-psmsbak".encodeToByteArray()) }
                        session.complete()
                    }
            for (i in 1..5) {
                writeArchiveWithBlobRefs(
                    gateway = baseGateway,
                    fileName = "sms-backup-20260101-00000$i.psmsbak",
                    epochMs = 1_767_225_600_000L + i * 1_000L,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    backupId = UUID.randomUUID(),
                    blobRefs = emptyList(),
                )
            }

            val archiveOpens = AtomicInteger(0)
            val slowGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openArchiveInputStream(
                        treeUri: String,
                        fileUriOrName: String,
                    ): InputStream {
                        archiveOpens.incrementAndGet()
                        if (fileUriOrName != corruptArchive.uriString) {
                            Thread.sleep(60L)
                        }
                        return baseGateway.openArchiveInputStream(treeUri, fileUriOrName)
                    }
                }
            val storage =
                SafBackupStorage(
                    gateway = slowGateway,
                    logger = PrivacySafeLogger(),
                    maxConcurrentSafOperations = 4,
                )

            val result =
                storage.deleteArchiveWithSafeBlobPruningSuspend(
                    treeUri = treeUri,
                    archive = toDelete,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                )

            assertEquals(0, result.prunedBlobCount)
            assertNotNull(result.skippedBlobPruningReason)
            assertEquals(3, baseGateway.listBlobs(treeUri).size)
            assertTrue(
                "Expected fail-closed sibling cancellation during GC scan, opened=${archiveOpens.get()}",
                archiveOpens.get() < 6,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun scanRetainedArchiveBlobsSuspend_preservesNewestFirstOrderAndEarlyExit() =
        runBlocking(Dispatchers.IO) {
            val root = tempFolder.newFolder("scan_newest_first")
            val baseGateway = DirectoryBackedSafTreeGateway(root).apply { grantPersistablePermission(treeUri) }
            val passphrase = "scan-newest-first-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()

            val sharedPayload = "shared-blob-across-generations"
            val newerBackupId = UUID.randomUUID()
            val olderBackupId = UUID.randomUUID()
            val sharedRefNewer = writeValidSidecarBlob(baseGateway, newerBackupId, sharedPayload)
            // Also write a blob ref with the SAME plaintext sha256 but older originBackupId
            // (reusing the same key+backupId? No: make an older ref with the same sha256 and its own key/storageId on disk).
            val sharedRefOlder =
                SidecarBlobReference(
                    sha256Hex = sharedRefNewer.sha256Hex,
                    keyBase64 = SidecarBlobCipher.generateBlobKeyBase64(),
                    originBackupId = olderBackupId.toString(),
                    plaintextSizeBytes = sharedRefNewer.plaintextSizeBytes,
                    encryptedSizeBytes = sharedRefNewer.encryptedSizeBytes,
                    contentType = "image/jpeg",
                )
            val olderStorageId =
                SidecarBlobCipher.blobStorageId(sharedRefOlder.sha256Hex, olderBackupId, sharedRefOlder.keyBase64)
            baseGateway.writeBlobStream(treeUri, olderStorageId) { out ->
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(sharedPayload.encodeToByteArray()),
                    ciphertextOutput = out,
                    expectedSha256Hex = sharedRefOlder.sha256Hex,
                    backupId = olderBackupId,
                    keyBase64 = sharedRefOlder.keyBase64,
                )
            }

            // Newest archive (#0) has sharedRefNewer; archive (#1) has sharedRefOlder; archives (#2..#7) are older.
            val newestArchive =
                writeArchiveWithBlobRefs(
                    gateway = baseGateway,
                    fileName = "sms-backup-20260101-000010.psmsbak",
                    epochMs = 1_767_225_610_000L,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    backupId = newerBackupId,
                    blobRefs = listOf(sharedRefNewer),
                )
            writeArchiveWithBlobRefs(
                gateway = baseGateway,
                fileName = "sms-backup-20260101-000009.psmsbak",
                epochMs = 1_767_225_609_000L,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                backupId = olderBackupId,
                blobRefs = listOf(sharedRefOlder),
            )
            for (i in 1..6) {
                writeArchiveWithBlobRefs(
                    gateway = baseGateway,
                    fileName = "sms-backup-20260101-00000$i.psmsbak",
                    epochMs = 1_767_225_600_000L + i * 1_000L,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    backupId = UUID.randomUUID(),
                    blobRefs = emptyList(),
                )
            }

            // Delay archive #0 so archive #1 completes first, verifying deterministic newest-first merge.
            val slowGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openArchiveInputStream(
                        treeUri: String,
                        fileUriOrName: String,
                    ): InputStream {
                        if (fileUriOrName == newestArchive.uriString) {
                            Thread.sleep(70L)
                        }
                        return baseGateway.openArchiveInputStream(treeUri, fileUriOrName)
                    }
                }
            val storage =
                SafBackupStorage(
                    gateway = slowGateway,
                    logger = PrivacySafeLogger(),
                    maxConcurrentSafOperations = 4,
                )

            val scan =
                storage.scanRetainedArchiveBlobsSuspend(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                )
            assertEquals(
                "Newest archive's blob reference must win even when older archive finishes first",
                newerBackupId.toString(),
                scan.existingBlobRefs[sharedRefNewer.sha256Hex]?.originBackupId,
            )

            // Verify early exit when retentionPolicy is provided and newest archive resolves all on-disk blobs.
            assertTrue(baseGateway.deleteBlob(treeUri, olderStorageId))
            val earlyExitOpens = AtomicInteger(0)
            val earlyExitGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openArchiveInputStream(
                        treeUri: String,
                        fileUriOrName: String,
                    ): InputStream {
                        earlyExitOpens.incrementAndGet()
                        if (fileUriOrName != newestArchive.uriString) {
                            Thread.sleep(60L)
                        }
                        return baseGateway.openArchiveInputStream(treeUri, fileUriOrName)
                    }
                }
            val earlyExitStorage =
                SafBackupStorage(
                    gateway = earlyExitGateway,
                    logger = PrivacySafeLogger(),
                    maxConcurrentSafOperations = 4,
                )
            val earlyScan =
                earlyExitStorage.scanRetainedArchiveBlobsSuspend(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    retentionPolicy = BackupRetentionPolicy(mode = BackupRetentionMode.COUNT, keepLastN = 8),
                    nowEpochMs = 1_767_225_620_000L,
                )
            assertEquals(newerBackupId.toString(), earlyScan.existingBlobRefs[sharedRefNewer.sha256Hex]?.originBackupId)
            assertTrue(
                "Expected early exit to avoid opening all 8 archives, opened=${earlyExitOpens.get()}",
                earlyExitOpens.get() < 8,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun scanRetainedArchiveBlobsSuspend_serializesSlot1Argon2FallbackAndPreservesPassphrase() =
        runBlocking(Dispatchers.IO) {
            val root = tempFolder.newFolder("slot1_mutex")
            val baseGateway = DirectoryBackedSafTreeGateway(root).apply { grantPersistablePermission(treeUri) }
            val passphrase = "slot1-serialization-pass".toCharArray()
            val originalPassphraseCopy = passphrase.copyOf()
            val archiveRecoveryKey = RecoveryKey.generate()
            val mismatchedRecoveryKey = RecoveryKey.generate()

            val blobRef = writeValidSidecarBlob(baseGateway, UUID.randomUUID(), "slot1-blob")
            for (i in 1..4) {
                writeArchiveWithBlobRefs(
                    gateway = baseGateway,
                    fileName = "sms-backup-20260101-00000$i.psmsbak",
                    epochMs = 1_767_225_600_000L + i * 1_000L,
                    passphrase = passphrase,
                    recoveryKey = archiveRecoveryKey,
                    backupId = UUID.randomUUID(),
                    blobRefs = listOf(blobRef),
                )
            }

            val activeDerivations = AtomicInteger(0)
            val maxConcurrentDerivations = AtomicInteger(0)
            val totalDerivations = AtomicInteger(0)
            val trackedArgon2 =
                Argon2idEngine { passwordUtf8, salt, config, outputLength ->
                    val current = activeDerivations.incrementAndGet()
                    maxConcurrentDerivations.accumulateAndGet(current, ::maxOf)
                    totalDerivations.incrementAndGet()
                    try {
                        Thread.sleep(25L)
                        BouncyCastleArgon2Engine.derive(passwordUtf8, salt, config, outputLength)
                    } finally {
                        activeDerivations.decrementAndGet()
                    }
                }
            val trackedEngine =
                StreamingBackupEngine(
                    envelopeManager =
                        DualSlotEnvelopeManager(
                            keyDerivation =
                                BackupKeyDerivation(
                                    nativeArgon2Engine = trackedArgon2,
                                    jvmArgon2Engine = trackedArgon2,
                                ),
                        ),
                )
            val storage =
                SafBackupStorage(
                    gateway = baseGateway,
                    logger = PrivacySafeLogger(),
                    streamingEngine = trackedEngine,
                    maxConcurrentSafOperations = 4,
                )

            val scan =
                storage.scanRetainedArchiveBlobsSuspend(
                    treeUri = treeUri,
                    passphrase = passphrase,
                    recoveryKey = mismatchedRecoveryKey,
                )

            assertEquals(4, scan.referencedShasByArchiveUri.size)
            assertTrue(scan.unauthenticatedArchiveUris.isEmpty())
            assertEquals(4, totalDerivations.get())
            assertEquals(
                "Slot 1 Argon2id fallback derivations must be strictly serialized (max concurrency == 1)",
                1,
                maxConcurrentDerivations.get(),
            )
            assertTrue(
                "Caller passphrase array must not be zeroized by scanRetainedArchiveBlobsSuspend",
                passphrase.contentEquals(originalPassphraseCopy),
            )
        }

    @Test
    fun verifyLatestBackupSuspend_cooperativeCancellationClosesAllOpenedStreams() =
        runBlocking(Dispatchers.IO) {
            val root = tempFolder.newFolder("cancel_no_leak")
            val baseGateway = DirectoryBackedSafTreeGateway(root).apply { grantPersistablePermission(treeUri) }
            val passphrase = "cancel-stream-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val backupId = UUID.randomUUID()

            val blobRefs = (0 until 8).map { idx -> writeValidSidecarBlob(baseGateway, backupId, "cancel-blob-$idx") }
            writeArchiveWithBlobRefs(
                gateway = baseGateway,
                fileName = "sms-backup-20260101-000001.psmsbak",
                epochMs = 1_767_225_601_000L,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                backupId = backupId,
                blobRefs = blobRefs,
            )

            val openedStreams = AtomicInteger(0)
            val closedStreams = AtomicInteger(0)
            val twoOpenedLatch = CountDownLatch(2)
            val trackingGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openBlobIndex(treeUri: String): SafBlobIndex = super.openBlobIndex(treeUri)

                    override fun openBlobInputStream(
                        treeUri: String,
                        sha256Hex: String,
                    ): InputStream {
                        val delegate = baseGateway.openBlobInputStream(treeUri, sha256Hex)
                        openedStreams.incrementAndGet()
                        twoOpenedLatch.countDown()
                        return object : FilterInputStream(delegate) {
                            private var closed = false

                            override fun read(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ): Int {
                                Thread.sleep(40L)
                                return super.read(b, off, len)
                            }

                            override fun close() {
                                if (!closed) {
                                    closed = true
                                    closedStreams.incrementAndGet()
                                }
                                super.close()
                            }
                        }
                    }
                }
            val storage =
                SafBackupStorage(
                    gateway = trackingGateway,
                    logger = PrivacySafeLogger(),
                    maxConcurrentSafOperations = 4,
                )

            val job =
                async {
                    storage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey)
                }
            assertTrue("Expected concurrent blob verification to start", twoOpenedLatch.await(5, TimeUnit.SECONDS))
            job.cancel()
            try {
                job.await()
                fail("Expected CancellationException")
            } catch (_: CancellationException) {
                // Expected
            }
            assertEquals(
                "All opened blob streams must be closed on cancellation",
                openedStreams.get(),
                closedStreams.get(),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun benchmark_parallelSafVerificationScanAndGc_fasterThanConcurrencyOne() =
        runBlocking(Dispatchers.IO) {
            val root = tempFolder.newFolder("saf_parallel_bench")
            val baseGateway = DirectoryBackedSafTreeGateway(root).apply { grantPersistablePermission(treeUri) }
            val passphrase = "saf-bench-pass".toCharArray()
            val recoveryKey = RecoveryKey.generate()
            val latestBackupId = UUID.randomUUID()

            val latestRefs = (0 until 12).map { idx -> writeValidSidecarBlob(baseGateway, latestBackupId, "bench-blob-$idx") }
            val orphanRefs = (0 until 12).map { idx -> writeValidSidecarBlob(baseGateway, UUID.randomUUID(), "orphan-bench-$idx") }
            for (i in 1..7) {
                writeArchiveWithBlobRefs(
                    gateway = baseGateway,
                    fileName = "sms-backup-20260101-00000$i.psmsbak",
                    epochMs = 1_767_225_600_000L + i * 1_000L,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    backupId = UUID.randomUUID(),
                    blobRefs = listOf(latestRefs[i % latestRefs.size]),
                )
            }
            writeArchiveWithBlobRefs(
                gateway = baseGateway,
                fileName = "sms-backup-20260101-000099.psmsbak",
                epochMs = 1_767_225_699_000L,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                backupId = latestBackupId,
                blobRefs = latestRefs,
            )

            val ipcDelayMs = 25L
            val delayedGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openBlobIndex(treeUri: String): SafBlobIndex = super.openBlobIndex(treeUri)

                    override fun openBlobInputStream(
                        treeUri: String,
                        sha256Hex: String,
                    ): InputStream {
                        Thread.sleep(ipcDelayMs)
                        return baseGateway.openBlobInputStream(treeUri, sha256Hex)
                    }

                    override fun openArchiveInputStream(
                        treeUri: String,
                        fileUriOrName: String,
                    ): InputStream {
                        Thread.sleep(ipcDelayMs)
                        return baseGateway.openArchiveInputStream(treeUri, fileUriOrName)
                    }

                    override fun deleteBlob(
                        treeUri: String,
                        sha256Hex: String,
                    ): Boolean {
                        Thread.sleep(ipcDelayMs)
                        return baseGateway.deleteBlob(treeUri, sha256Hex)
                    }
                }

            val serialStorage = SafBackupStorage(delayedGateway, PrivacySafeLogger(), maxConcurrentSafOperations = 1)
            val parallelStorage = SafBackupStorage(delayedGateway, PrivacySafeLogger(), maxConcurrentSafOperations = 4)

            // 1. Verify benchmark (12 blobs)
            var serialVerifiedCount = 0
            val serialVerifyMs =
                measureTimeMillis {
                    serialVerifiedCount =
                        serialStorage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey).verifiedBlobCount
                }
            var parallelVerifiedCount = 0
            val parallelVerifyMs =
                measureTimeMillis {
                    parallelVerifiedCount =
                        parallelStorage.verifyLatestBackupSuspend(treeUri, passphrase, recoveryKey).verifiedBlobCount
                }
            assertEquals(12, serialVerifiedCount)
            assertEquals(12, parallelVerifiedCount)
            assertTrue(
                "Expected parallel verify (${parallelVerifyMs}ms) to beat serial verify (${serialVerifyMs}ms)",
                parallelVerifyMs < (serialVerifyMs * 0.70).toLong(),
            )

            // 2. Scan retained archives benchmark (8 archives)
            var serialScanSize = 0
            val serialScanMs =
                measureTimeMillis {
                    serialScanSize =
                        serialStorage.scanRetainedArchiveBlobsSuspend(treeUri, passphrase, recoveryKey).referencedShasByArchiveUri.size
                }
            var parallelScanSize = 0
            val parallelScanMs =
                measureTimeMillis {
                    parallelScanSize =
                        parallelStorage.scanRetainedArchiveBlobsSuspend(treeUri, passphrase, recoveryKey).referencedShasByArchiveUri.size
                }
            assertEquals(8, serialScanSize)
            assertEquals(8, parallelScanSize)
            assertTrue(
                "Expected parallel scan (${parallelScanMs}ms) to beat serial scan (${serialScanMs}ms)",
                parallelScanMs < (serialScanMs * 0.70).toLong(),
            )

            // 3. Mark-and-sweep GC deletion benchmark (12 unreferenced blobs)
            val deleteDirSerial = tempFolder.newFolder("gc_bench_serial")
            val deleteDirParallel = tempFolder.newFolder("gc_bench_parallel")
            val serialGcMs = runGcDeletionBenchmark(deleteDirSerial, passphrase, recoveryKey, orphanRefs.size, concurrency = 1, ipcDelayMs)
            val parallelGcMs =
                runGcDeletionBenchmark(deleteDirParallel, passphrase, recoveryKey, orphanRefs.size, concurrency = 4, ipcDelayMs)
            assertTrue(
                "Expected parallel GC deletion (${parallelGcMs}ms) to beat serial GC deletion (${serialGcMs}ms)",
                parallelGcMs < (serialGcMs * 0.70).toLong(),
            )
        }

    @Suppress("LongParameterList")
    private suspend fun runGcDeletionBenchmark(
        dir: File,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        orphanCount: Int,
        concurrency: Int,
        ipcDelayMs: Long,
    ): Long =
        withContext(Dispatchers.IO) {
            val baseGateway = DirectoryBackedSafTreeGateway(dir).apply { grantPersistablePermission(treeUri) }
            val orphanRefs =
                (0 until orphanCount).map { idx ->
                    writeValidSidecarBlob(baseGateway, UUID.randomUUID(), "gc-bench-$concurrency-$idx")
                }
            val onlyArchive =
                writeArchiveWithBlobRefs(
                    gateway = baseGateway,
                    fileName = "sms-backup-20260101-000001.psmsbak",
                    epochMs = 1_767_225_601_000L,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    backupId = UUID.randomUUID(),
                    blobRefs = orphanRefs,
                )
            val delayedGateway =
                object : SafTreeGateway by baseGateway {
                    override fun openBlobIndex(treeUri: String): SafBlobIndex = super.openBlobIndex(treeUri)

                    override fun deleteBlob(
                        treeUri: String,
                        sha256Hex: String,
                    ): Boolean {
                        Thread.sleep(ipcDelayMs)
                        return baseGateway.deleteBlob(treeUri, sha256Hex)
                    }
                }
            val storage = SafBackupStorage(delayedGateway, PrivacySafeLogger(), maxConcurrentSafOperations = concurrency)
            var pruned = 0
            val elapsedMs =
                measureTimeMillis {
                    pruned =
                        storage
                            .deleteArchiveWithSafeBlobPruningSuspend(
                                treeUri = treeUri,
                                archive = onlyArchive,
                                passphrase = passphrase,
                                recoveryKey = recoveryKey,
                            ).prunedBlobCount
                }
            assertEquals(orphanCount, pruned)
            elapsedMs
        }

    private fun writeValidSidecarBlob(
        gateway: SafTreeGateway,
        backupId: UUID,
        payloadText: String,
    ): SidecarBlobReference {
        val bytes = payloadText.encodeToByteArray()
        val sha256Hex =
            MessageDigest
                .getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
        val keyBase64 = SidecarBlobCipher.generateBlobKeyBase64()
        val storageId = SidecarBlobCipher.blobStorageId(sha256Hex, backupId, keyBase64)
        var encryptedSize = 0L
        gateway.writeBlobStream(treeUri, storageId) { out ->
            val result =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(bytes),
                    ciphertextOutput = out,
                    expectedSha256Hex = sha256Hex,
                    backupId = backupId,
                    keyBase64 = keyBase64,
                )
            encryptedSize = result.encryptedSizeBytes
        }
        return SidecarBlobReference(
            sha256Hex = sha256Hex,
            keyBase64 = keyBase64,
            originBackupId = backupId.toString(),
            plaintextSizeBytes = bytes.size.toLong(),
            encryptedSizeBytes = encryptedSize,
            contentType = "image/jpeg",
        )
    }

    @Suppress("LongParameterList")
    private fun writeArchiveWithBlobRefs(
        gateway: SafTreeGateway,
        fileName: String,
        epochMs: Long,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        backupId: UUID,
        blobRefs: List<SidecarBlobReference>,
    ): SafArchiveEntry {
        var writtenEntry: SafArchiveEntry? = null
        val store =
            SafDocumentBackupStore(
                outputOpener = {
                    val session = gateway.openArchiveOutputStream(treeUri, fileName, epochMs)
                    object : java.io.FilterOutputStream(session.outputStream) {
                        override fun write(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ) {
                            out.write(b, off, len)
                        }

                        override fun close() {
                            super.close()
                            writtenEntry = session.complete()
                        }
                    }
                },
                inputOpener = {
                    gateway.openArchiveInputStream(treeUri, writtenEntry?.uriString ?: fileName)
                },
            )
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = epochMs,
        ) { out ->
            val writer = BackupArchiveNdjsonCodec.openWriter(out)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = 1,
                    backupId = backupId.toString(),
                    createdAtEpochMs = epochMs,
                ),
            )
            for (ref in blobRefs) {
                writer.writeRecord(NdjsonArchiveRecord.BlobRef(ref))
            }
            writer.flush()
        }
        return checkNotNull(writtenEntry)
    }
}
