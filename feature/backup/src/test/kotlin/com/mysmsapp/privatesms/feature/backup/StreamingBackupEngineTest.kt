package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.Argon2DerivationFailedException
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.Argon2idEngine
import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.BouncyCastleArgon2Engine
import com.mysmsapp.privatesms.core.security.DerivedSlot1Kek
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.KdfFallbackPolicy
import com.mysmsapp.privatesms.core.security.LowMemoryKdfFallbackRequiredException
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.UnlockSlot
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

class StreamingBackupEngineTest {

    private val testArgon2Config = Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB, // 16 MiB
        iterations = 2,
        parallelism = 1,
    )

    @Test
    fun `260 MiB streaming backup encrypts, verifies, unlocks via recovery key, and restores under -Xmx256m`(
        @TempDir tempDir: File,
    ) {
        // Verify JVM test runner is constrained to <= 256 MiB heap as required.
        val maxHeapBytes = Runtime.getRuntime().maxMemory()
        assertTrue(
            maxHeapBytes <= 268_435_456L,
            "Expected test JVM maxMemory <= 256 MiB (268435456 bytes), got $maxHeapBytes",
        )

        val totalBytes = 260L * 1024L * 1024L // 272,629,760 bytes (> max JVM heap!)
        val backupFile = File(tempDir, "large-mms-archive.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val store = LocalFileBackupStore(backupFile)
        val engine = StreamingBackupEngine(allowCloudBackup = true)

        val passphrase = "260mb-streaming-mms-passphrase!".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // Use default production 64 MiB Argon2id config inside the 256 MiB heap to prove
        // Argon2id (64 MiB) + 260 MiB streaming encrypt + post-backup verify never OOMs!
        val productionArgon2 = Argon2idConfig()

        val summary = DeterministicArchiveInputStream(totalBytes).use { archiveSource ->
            engine.createAndVerifyBackup(
                plaintextArchiveSource = archiveSource,
                destinationStore = store,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = productionArgon2,
            )
        }
        assertTrue(passphrase.all { it == '\u0000' }, "Caller passphrase must be zeroized after createAndVerifyBackup")
        assertEquals(totalBytes, summary.plaintextByteCount)
        assertTrue(backupFile.length() > totalBytes, "Encrypted backup must exceed plaintext size due to header + GCM tags")

        // Verify unlock & streaming SHA-256 via printable 256-bit Recovery Key (Slot 2)
        val recoveryVerification = engine.verifyBackup(
            sourceStore = store,
            credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey.printableCode),
        )
        assertEquals(UnlockSlot.RECOVERY_KEY_SLOT_2, recoveryVerification.unlockedSlot)
        assertEquals(totalBytes, recoveryVerification.plaintextByteCount)
        assertEquals(summary.plaintextSha256Hex, recoveryVerification.plaintextSha256Hex)

        // Restore using Recovery Key via ephemeral encrypted staging without writing any plaintext to disk
        val restoredDigestHex = engine.restoreBackup(
            sourceStore = store,
            credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey),
            stagingDirectory = stagingDir,
            expectedPlaintextSha256Hex = summary.plaintextSha256Hex,
        ) { verifiedStream, metadata ->
            assertEquals(totalBytes, metadata.plaintextByteCount)
            assertEquals(UnlockSlot.RECOVERY_KEY_SLOT_2, metadata.unlockedSlot)
            val stagedFilesDuringRestore = stagingDir.listFiles().orEmpty()
            assertEquals(1, stagedFilesDuringRestore.size)
            assertTrue(
                stagedFilesDuringRestore.single().name.endsWith(".enc.tmp"),
                "Expected ephemeral encrypted restore staging file (.enc.tmp)",
            )
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(StreamingBackupEngine.STREAM_BUFFER_SIZE_BYTES)
            var count = 0L
            while (true) {
                val r = verifiedStream.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r)
                count += r
            }
            assertEquals(totalBytes, count)
            with(StreamingBackupEngine) { digest.digest().toHexLower() }
        }

        assertEquals(summary.plaintextSha256Hex, restoredDigestHex)
        assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(), "Zero temp files may exist after restore")
    }

    @Test
    fun `Empty 0-byte and exact 1 MiB boundary archives round-trip cleanly`(@TempDir tempDir: File) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val passphraseTemplate = "boundary-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val stagingDir = File(tempDir, "staging")

        for (size in listOf(0, 1_048_576, 1_048_577)) {
            val payload = ByteArray(size) { (it * 31 + 17).toByte() }
            val file = File(tempDir, "boundary-$size.psmsbak")
            val store = LocalFileBackupStore(file)

            val createPass = passphraseTemplate.copyOf()
            val summary = engine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = store,
                passphrase = createPass,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
            assertTrue(createPass.all { it == '\u0000' })
            assertEquals(size.toLong(), summary.plaintextByteCount)

            val restoreCred = BackupUnlockCredential.Passphrase(passphraseTemplate.copyOf())
            val restored = engine.restoreBackup(
                sourceStore = store,
                credential = restoreCred,
                stagingDirectory = stagingDir,
            ) { verifiedStream, _ ->
                verifiedStream.readBytes()
            }
            assertTrue(restoreCred.chars.all { it == '\u0000' })
            assertArrayEquals(payload, restored)
        }
    }

    @Test
    fun `Wrong passphrase and wrong recovery key fail before restore writes any database rows`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val backupFile = File(tempDir, "wrong-cred.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val store = LocalFileBackupStore(backupFile)

        val passphrase = "correct-user-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream("SMS DB Archive".encodeToByteArray()),
            destinationStore = store,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        assertTrue(passphrase.all { it == '\u0000' })

        val dbRowsWritten = AtomicInteger(0)
        val wrongCred = BackupUnlockCredential.Passphrase("wrong-user-passphrase".toCharArray())

        assertThrows(GeneralSecurityException::class.java) {
            engine.restoreBackup(
                sourceStore = store,
                credential = wrongCred,
                stagingDirectory = stagingDir,
            ) { _, _ ->
                dbRowsWritten.incrementAndGet()
            }
        }
        assertTrue(wrongCred.chars.all { it == '\u0000' }, "Wrong passphrase buffer must still be zeroized in finally")

        assertThrows(GeneralSecurityException::class.java) {
            engine.restoreBackup(
                sourceStore = store,
                credential = BackupUnlockCredential.PrintableRecoveryKey(RecoveryKey.generate()),
                stagingDirectory = stagingDir,
            ) { _, _ ->
                dbRowsWritten.incrementAndGet()
            }
        }

        assertEquals(0, dbRowsWritten.get(), "Zero database rows may be written when credentials fail")
        assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `Truncated streams at header, mid-stream, and final byte fail inside newDecryptingStream before DB writes`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val fullBackupFile = File(tempDir, "full-5mb.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val store = LocalFileBackupStore(fullBackupFile)
        val passphraseTemplate = "truncation-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // 5.5 MiB spans 6 distinct 1 MiB Tink AES256_GCM_HKDF_1MB segments.
        val payloadSize = 5L * 1024L * 1024L + 512L * 1024L
        val createPass = passphraseTemplate.copyOf()
        val summary = DeterministicArchiveInputStream(payloadSize).use { src ->
            engine.createAndVerifyBackup(
                plaintextArchiveSource = src,
                destinationStore = store,
                passphrase = createPass,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        assertTrue(createPass.all { it == '\u0000' })

        val fullLength = fullBackupFile.length()
        val truncationLengths = listOf(
            8L,                                         // truncated preamble
            80L,                                        // truncated envelope header
            summary.headerLengthBytes.toLong() + 16L,   // truncated Tink stream header
            2L * 1024L * 1024L + 500_000L,              // truncated after 2 valid 1 MiB chunks!
            fullLength - 1L,                            // missing final byte of EOF segment tag!
        )

        val dbRowsWritten = AtomicInteger(0)

        for (cutLength in truncationLengths) {
            val truncatedFile = File(tempDir, "truncated-$cutLength.psmsbak")
            fullBackupFile.copyTo(truncatedFile, overwrite = true)
            RandomAccessFile(truncatedFile, "rw").use { it.setLength(cutLength) }

            val truncatedStore = LocalFileBackupStore(truncatedFile)
            val attemptCred = BackupUnlockCredential.Passphrase(passphraseTemplate.copyOf())
            assertThrows(
                Exception::class.java,
                {
                    engine.restoreBackup(
                        sourceStore = truncatedStore,
                        credential = attemptCred,
                        stagingDirectory = stagingDir,
                    ) { _, _ ->
                        dbRowsWritten.incrementAndGet()
                    }
                },
                "Truncation to $cutLength bytes must fail restore",
            )
            assertTrue(attemptCred.chars.all { it == '\u0000' })
            assertEquals(0, dbRowsWritten.get(), "Zero DB rows may be written on truncated stream ($cutLength bytes)")
            assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(), "Zero temp files after truncation failure")
        }
    }

    @Test
    fun `Bit flips in header, first segment, and final segment fail before restore writes any DB rows`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val fullBackupFile = File(tempDir, "intact.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val store = LocalFileBackupStore(fullBackupFile)
        val passphraseTemplate = "bitflip-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // 3.5 MiB spans 4 Tink segments so flipping a bit near EOF happens AFTER 3 MiB decrypt cleanly!
        val payloadSize = 3L * 1024L * 1024L + 512L * 1024L
        val createPass = passphraseTemplate.copyOf()
        val summary = DeterministicArchiveInputStream(payloadSize).use { src ->
            engine.createAndVerifyBackup(
                plaintextArchiveSource = src,
                destinationStore = store,
                passphrase = createPass,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        assertTrue(createPass.all { it == '\u0000' })

        val flipOffsets = listOf(
            32L,                                        // header metadata timestamp byte
            summary.headerLengthBytes.toLong() + 128L,  // inside first 1 MiB ciphertext segment
            fullBackupFile.length() - 8L,               // inside final ciphertext segment's GCM tag!
        )

        val dbRowsWritten = AtomicInteger(0)

        for (offset in flipOffsets) {
            val corruptedFile = File(tempDir, "bitflip-$offset.psmsbak")
            fullBackupFile.copyTo(corruptedFile, overwrite = true)
            RandomAccessFile(corruptedFile, "rw").use { raf ->
                raf.seek(offset)
                val b = raf.readByte().toInt()
                raf.seek(offset)
                raf.writeByte(b xor 0x01)
            }

            val corruptedStore = LocalFileBackupStore(corruptedFile)
            val attemptCred = BackupUnlockCredential.Passphrase(passphraseTemplate.copyOf())
            assertThrows(
                Exception::class.java,
                {
                    engine.restoreBackup(
                        sourceStore = corruptedStore,
                        credential = attemptCred,
                        stagingDirectory = stagingDir,
                    ) { _, _ ->
                        dbRowsWritten.incrementAndGet()
                    }
                },
                "Bit flip at offset $offset must fail authentication",
            )
            assertTrue(attemptCred.chars.all { it == '\u0000' })
            assertEquals(0, dbRowsWritten.get(), "Zero DB rows may be written on bit flip at offset $offset")
            assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(), "Zero temp files after bit-flip failure")
        }
    }

    @Test
    fun `SAF local store overwrites 3_5 MiB archive with 2_2 MiB archive truncating stale bytes, and flavor enforces transport policy`(
        @TempDir tempDir: File,
    ) {
        val passphraseTemplate = "transport-policy-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val payload = "Encrypted backup payload for SAF and Drive appDataFolder".encodeToByteArray()

        // Acceptance Criterion 1: File-backed SAF store simulating real SAF descriptor behavior
        // (where non-'wt' overwrites leave trailing stale bytes) overwrites 3.5 MiB with 2.2 MiB cleanly!
        val safDocumentFile = File(tempDir, "saf-document.psmsbak")
        val noBackupDir = File(tempDir, "no_backup")
        val recordedModes = mutableListOf<String>()
        val safStore = SafDocumentBackupStore.forFileBackedSafDocument(
            documentFile = safDocumentFile,
            noBackupFilesDir = noBackupDir,
            onModeOpened = { recordedModes += it },
        )
        val offlineEngine = StreamingBackupEngine(allowCloudBackup = false)

        val larger35MiB = 3L * 1024L * 1024L + 512L * 1024L // 3.5 MiB
        val smaller22MiB = 2L * 1024L * 1024L + 204_800L    // ~2.2 MiB

        val firstSummary = DeterministicArchiveInputStream(larger35MiB).use { src ->
            offlineEngine.createAndVerifyBackup(
                plaintextArchiveSource = src,
                destinationStore = safStore,
                passphrase = passphraseTemplate.copyOf(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        assertEquals(BackupStorageKind.LOCAL_SAF, firstSummary.storageKind)
        val firstSafFileLength = safDocumentFile.length()
        assertTrue(firstSafFileLength > larger35MiB)

        val safSummary = DeterministicArchiveInputStream(smaller22MiB).use { src ->
            offlineEngine.createAndVerifyBackup(
                plaintextArchiveSource = src,
                destinationStore = safStore,
                passphrase = passphraseTemplate.copyOf(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        val secondSafFileLength = safDocumentFile.length()
        assertEquals(BackupStorageKind.LOCAL_SAF, safSummary.storageKind)
        assertEquals(smaller22MiB, safSummary.plaintextByteCount)
        assertTrue(
            secondSafFileLength < firstSafFileLength,
            "Overwriting 3.5 MiB SAF backup ($firstSafFileLength B) with 2.2 MiB archive ($secondSafFileLength B) must truncate stale bytes",
        )
        assertTrue(recordedModes.isNotEmpty() && recordedModes.all { it == "wt" })
        assertTrue(
            noBackupDir.listFiles().isNullOrEmpty(),
            "All SAF staging and rollback files in noBackupFilesDir must be zero-wiped and deleted",
        )

        val safVerify = offlineEngine.verifyBackup(
            sourceStore = safStore,
            credential = BackupUnlockCredential.Passphrase(passphraseTemplate.copyOf()),
        )
        assertEquals(smaller22MiB, safVerify.plaintextByteCount)
        assertEquals(safSummary.plaintextSha256Hex, safVerify.plaintextSha256Hex)

        // Google Drive store enforces 'appDataFolder' scope exclusively
        assertThrows(IllegalArgumentException::class.java) {
            GoogleDriveAppDataBackupStore(
                parentFolder = "root",
                uploadSinkOpener = { ByteArrayOutputStream() },
                downloadSourceOpener = { ByteArrayInputStream(ByteArray(0)) },
            )
        }

        val driveBytes = ByteArrayOutputStream()
        val driveStore = GoogleDriveAppDataBackupStore(
            uploadSinkOpener = {
                driveBytes.reset()
                driveBytes
            },
            downloadSourceOpener = { ByteArrayInputStream(driveBytes.toByteArray()) },
            stagingDirectory = File(tempDir, "drive-staging"),
        )

        // Offline flavor rejects Google Drive cloud transport
        assertThrows(CloudBackupDisabledException::class.java) {
            offlineEngine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = driveStore,
                passphrase = passphraseTemplate.copyOf(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }

        // Standard flavor permits Google Drive appDataFolder encrypted uploads & verification
        val standardEngine = StreamingBackupEngine(allowCloudBackup = true)
        val driveSummary = standardEngine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(payload),
            destinationStore = driveStore,
            passphrase = passphraseTemplate.copyOf(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        assertEquals(BackupStorageKind.GOOGLE_DRIVE_APPDATA, driveSummary.storageKind)
        assertEquals(payload.size.toLong(), driveSummary.plaintextByteCount)

        // Default engine honors active Gradle flavor's BuildConfig.ALLOW_CLOUD_BACKUP
        val flavorDefaultEngine = StreamingBackupEngine()
        if (BuildConfig.ALLOW_CLOUD_BACKUP) {
            val res = flavorDefaultEngine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = driveStore,
                passphrase = passphraseTemplate.copyOf(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
            assertEquals(BackupStorageKind.GOOGLE_DRIVE_APPDATA, res.storageKind)
        } else {
            assertThrows(CloudBackupDisabledException::class.java) {
                flavorDefaultEngine.createAndVerifyBackup(
                    plaintextArchiveSource = ByteArrayInputStream(payload),
                    destinationStore = driveStore,
                    passphrase = passphraseTemplate.copyOf(),
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                )
            }
        }
    }

    @Test
    fun `Simulated IOException on plaintextArchiveSource and ENOSPC on output preserve prior archives and seal zero partial 0x01 tags`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val recoveryKey = RecoveryKey.generate()
        val priorPlaintext = ByteArray(1_500_000) { (it * 19 + 7).toByte() }

        // 1. Seed intact prior backups in both LocalFileBackupStore and SafDocumentBackupStore.
        val localTarget = File(tempDir, "prior-local.psmsbak")
        val localStore = LocalFileBackupStore(localTarget)
        val localSummary = engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(priorPlaintext),
            destinationStore = localStore,
            passphrase = "prior-intact-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        val priorLocalSnapshot = localTarget.readBytes()

        val safTarget = File(tempDir, "prior-saf.psmsbak")
        val noBackupDir = File(tempDir, "saf-nobackup")
        val safStore = SafDocumentBackupStore.forFileBackedSafDocument(
            documentFile = safTarget,
            noBackupFilesDir = noBackupDir,
        )
        val safSummary = engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(priorPlaintext),
            destinationStore = safStore,
            passphrase = "prior-intact-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        val priorSafSnapshot = safTarget.readBytes()

        // 2. Source IOException after 1.3 MiB must preserve both Local and SAF prior archives AND never seal a 0x01 final tag!
        fun failingPlaintextSource(): InputStream = object : InputStream() {
            private var delivered = 0
            override fun read(): Int = throw IOException("Source read failure")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (delivered >= 1_300_000) {
                    throw IOException("Simulated MMS attachment read failure at $delivered bytes")
                }
                val chunk = minOf(len, 131_072)
                for (i in 0 until chunk) b[off + i] = 0x7A
                delivered += chunk
                return chunk
            }
        }

        val failedLocalPass = "failed-overwrite-pass".toCharArray()
        assertThrows(IOException::class.java) {
            engine.createAndVerifyBackup(
                plaintextArchiveSource = failingPlaintextSource(),
                destinationStore = localStore,
                passphrase = failedLocalPass,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        assertTrue(failedLocalPass.all { it == '\u0000' })
        assertArrayEquals(priorLocalSnapshot, localTarget.readBytes())
        assertEquals(
            localSummary.plaintextSha256Hex,
            engine.verifyBackup(localStore, BackupUnlockCredential.PrintableRecoveryKey(recoveryKey)).plaintextSha256Hex,
        )

        // Capture raw staged bytes during source IOException to prove newEncryptingStream was NOT closed (no 0x01 final tag sealed).
        val capturedPartialBytes = ByteArrayOutputStream()
        val capturingStageStore = object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF
            override fun openOutputStream(): OutputStream = capturedPartialBytes
            override fun openInputStream(): InputStream = ByteArrayInputStream(capturedPartialBytes.toByteArray())
            override fun beginStagedWrite(): StagedBackupWrite = object : StagedBackupWrite {
                override val requiresPostCommitVerification: Boolean = false
                override fun openStagedOutputStream(): OutputStream = capturedPartialBytes
                override fun openStagedInputStream(): InputStream = ByteArrayInputStream(capturedPartialBytes.toByteArray())
                override fun commit(verifyCommitted: (() -> Unit)?) = Unit
                override fun abort() = Unit
            }
        }
        assertThrows(IOException::class.java) {
            engine.createAndVerifyBackup(
                plaintextArchiveSource = failingPlaintextSource(),
                destinationStore = capturingStageStore,
                passphrase = "partial-tag-check-pass".toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        assertTrue(capturedPartialBytes.size() > 0)
        // If newEncryptingStream.close() had run, verifyBackupStream would succeed on the partial 1.3 MiB prefix!
        // Because newEncryptingStream is guarded, decrypting the captured partial ciphertext MUST fail!
        assertThrows(Exception::class.java) {
            engine.verifyBackupStream(
                encryptedInputStream = ByteArrayInputStream(capturedPartialBytes.toByteArray()),
                credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey),
            )
        }

        // 3. Simulated ENOSPC mid-commit on SafDocumentBackupStore (1.8 MB partition holds 1.5 MB prior backup,
        // hits ENOSPC at 1.8 MB during 2.2 MB overwrite, and rolls back cleanly to the intact 1.5 MB prior .psmsbak!)
        val enospcSafStore = SafDocumentBackupStore.forFileBackedSafDocument(
            documentFile = safTarget,
            noBackupFilesDir = noBackupDir,
            maxTargetCapacityBytes = 1_800_000L,
        )
        val enospcPass = "enospc-overwrite-pass".toCharArray()
        assertThrows(IOException::class.java) {
            engine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(ByteArray(2_200_000) { 0x33 }),
                destinationStore = enospcSafStore,
                passphrase = enospcPass,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        assertTrue(enospcPass.all { it == '\u0000' })
        assertArrayEquals(priorSafSnapshot, safTarget.readBytes(), "Prior SAF .psmsbak must roll back byte-for-byte after ENOSPC")
        assertEquals(
            safSummary.plaintextSha256Hex,
            engine.verifyBackup(safStore, BackupUnlockCredential.PrintableRecoveryKey(recoveryKey)).plaintextSha256Hex,
        )
        assertTrue(noBackupDir.listFiles().isNullOrEmpty(), "Staging and rollback files must be wiped after ENOSPC")
    }

    @Test
    fun `OutOfMemoryError in BouncyCastleArgon2Engine fails closed during createAndVerifyBackup leaving prior archive intact`(
        @TempDir tempDir: File,
    ) {
        val targetFile = File(tempDir, "oom-protected.psmsbak")
        val store = LocalFileBackupStore(targetFile)
        val recoveryKey = RecoveryKey.generate()
        val healthyEngine = StreamingBackupEngine(allowCloudBackup = false)

        val baselinePayload = "Intact prior archive before OOM".toByteArray(StandardCharsets.UTF_8)
        healthyEngine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(baselinePayload),
            destinationStore = store,
            passphrase = "baseline-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        val baselineBytes = targetFile.readBytes()

        val oomKdf = BackupKeyDerivation(
            nativeArgon2Engine = Argon2idEngine { _, _, _, _, _, _ ->
                throw UnsatisfiedLinkError("Native JNI absent")
            },
            jvmArgon2Engine = Argon2idEngine { _, _, _, _, _, _ ->
                throw OutOfMemoryError("Simulated Argon2id OOM")
            },
        )
        val oomEngine = StreamingBackupEngine(
            envelopeManager = DualSlotEnvelopeManager(keyDerivation = oomKdf),
            allowCloudBackup = false,
        )

        val oomPass = "oom-attempt-passphrase".toCharArray()
        assertThrows(Argon2DerivationFailedException::class.java) {
            oomEngine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream("New payload".toByteArray(StandardCharsets.UTF_8)),
                destinationStore = store,
                passphrase = oomPass,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }
        assertTrue(oomPass.all { it == '\u0000' }, "Passphrase must be zeroized even when Argon2id throws OOM")
        assertArrayEquals(baselineBytes, targetFile.readBytes(), "Prior archive must remain untouched when Argon2id fails closed")
    }

    @Test
    fun `Killing restore process with real OS SIGKILL during BackupArchiveRestorer leaves zero plaintext OTP or vault bytes in noBackupFilesDir`(
        @TempDir tempDir: File,
    ) {
        val backupFile = File(tempDir, "sigkill-restore.psmsbak")
        val noBackupFilesDir = File(tempDir, "no_backup").apply { mkdirs() }
        val store = LocalFileBackupStore(backupFile)
        val engine = StreamingBackupEngine(allowCloudBackup = false)

        val secretOtpMarker = "OTP-SECRET-CODE-948271"
        val secretVaultMarker = "PRIVATE-VAULT-CHAT-HDFC-UPI-ALERT"
        val sensitiveArchiveBytes = buildString {
            repeat(512) { idx ->
                append("row=$idx|$secretOtpMarker|$secretVaultMarker\n")
            }
        }.toByteArray(StandardCharsets.UTF_8)

        val recoveryKey = RecoveryKey.generate()
        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(sensitiveArchiveBytes),
            destinationStore = store,
            passphrase = "sigkill-test-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )

        val javaBin = File(System.getProperty("java.home"), "bin/java").absolutePath
        val classpath = System.getProperty("java.class.path")
        val childProcess = ProcessBuilder(
            javaBin,
            "-Xmx128m",
            "-cp",
            classpath,
            SigkillRestoreChildRunner::class.java.name,
            backupFile.absolutePath,
            noBackupFilesDir.absolutePath,
            recoveryKey.printableCode,
        )
            .redirectErrorStream(true)
            .start()

        val reader = BufferedReader(InputStreamReader(childProcess.inputStream, StandardCharsets.UTF_8))
        var sawReadySignal = false
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadlineNanos) {
            val line = reader.readLine() ?: break
            if (line.contains(SigkillRestoreChildRunner.READY_MARKER)) {
                sawReadySignal = true
                break
            }
        }
        assertTrue(sawReadySignal, "Child restore process did not reach BackupArchiveRestorer before timeout")

        // Send forcible OS SIGKILL while BackupArchiveRestorer is actively reading the staged stream!
        childProcess.destroyForcibly()
        assertTrue(childProcess.waitFor(10, TimeUnit.SECONDS), "Child process must terminate immediately on SIGKILL")

        val orphanedFiles = noBackupFilesDir.listFiles().orEmpty().toList()
        assertFalse(orphanedFiles.isEmpty(), "Expected orphaned verified-restore-*.enc.tmp file after SIGKILL")
        assertTrue(
            orphanedFiles.all { it.name.startsWith("verified-restore-") && it.name.endsWith(".enc.tmp") },
            "Expected only encrypted restore staging files, found: ${orphanedFiles.map { it.name }}",
        )

        val otpBytes = secretOtpMarker.toByteArray(StandardCharsets.UTF_8)
        val vaultBytes = secretVaultMarker.toByteArray(StandardCharsets.UTF_8)
        for (file in orphanedFiles) {
            val rawDiskBytes = file.readBytes()
            assertTrue(rawDiskBytes.isNotEmpty(), "Orphaned encrypted staging file should contain staged ciphertext")
            assertFalse(
                containsSubArray(rawDiskBytes, otpBytes),
                "Plaintext OTP substring leaked into ${file.name} after SIGKILL!",
            )
            assertFalse(
                containsSubArray(rawDiskBytes, vaultBytes),
                "Plaintext vault substring leaked into ${file.name} after SIGKILL!",
            )
        }

        // Finally verify startup sweep zero-wipes and removes all orphaned encrypted staging files.
        val sweptCount = BackupStagingCleaner.sweepDirectory(noBackupFilesDir)
        assertEquals(orphanedFiles.size, sweptCount)
        assertTrue(noBackupFilesDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `VersionedSafDirectoryBackupStore retains 3 newest verified snapshots and preserves all 3 when 5th fails`(
        @TempDir tempDir: File,
    ) {
        val safDir = File(tempDir, "saf-tree")
        val treeOps = LocalDirectorySafTreeOps(safDir)
        val store = VersionedSafDirectoryBackupStore(treeOps)
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val rawPassphrase = "versioned-saf-passphrase"
        val recoveryKey = RecoveryKey.generate()

        val createdNames = mutableListOf<String>()
        val baseEpochMs = 1_764_900_000_000L

        // Create 4 backups with keepLastN = 3 -> oldest is pruned, 3 newest retained
        for (i in 1..4) {
            val payload = "Snapshot payload #$i".encodeToByteArray()
            val summary = engine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = store,
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
                backupId = UUID.randomUUID(),
                createdAtEpochMillis = baseEpochMs + i * 60_000L,
                keepLastN = 3,
            )
            assertTrue(summary.snapshotFileName!!.startsWith("backup-"))
            assertTrue(summary.snapshotFileName!!.endsWith(".psmsbak"))
            createdNames.add(summary.snapshotFileName!!)
            if (i <= 3) {
                assertEquals(0, summary.prunedSnapshotCount)
            } else {
                assertEquals(1, summary.prunedSnapshotCount)
            }
        }

        val retainedAfter4 = store.listVerifiedSnapshots()
        assertEquals(3, retainedAfter4.size, "Expected 3 retained snapshots for keepLastN = 3")
        assertEquals(
            createdNames.takeLast(3).reversed(),
            retainedAfter4.map { it.displayName },
            "Oldest snapshot must be pruned and 3 newest retained",
        )
        assertTrue(
            safDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
            "No .tmp files should remain after successful backups",
        )

        // 5th backup throws IOException mid-stream -> .tmp must be deleted without sealing a tag and all 3 prior snapshots stay intact!
        val failingSource = object : InputStream() {
            private var emitted = 0
            override fun read(): Int = throw IOException("Simulated source read failure")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (emitted == 0) {
                    val chunk = "partial-unsealed-chunk".encodeToByteArray()
                    System.arraycopy(chunk, 0, b, off, chunk.size)
                    emitted += chunk.size
                    return chunk.size
                }
                throw IOException("Simulated disk/cursor failure mid-backup")
            }
        }

        assertThrows(IOException::class.java) {
            engine.createAndVerifyBackup(
                plaintextArchiveSource = failingSource,
                destinationStore = store,
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
                createdAtEpochMillis = baseEpochMs + 5 * 60_000L,
                keepLastN = 3,
            )
        }

        val retainedAfter5thFailure = store.listVerifiedSnapshots()
        assertEquals(3, retainedAfter5thFailure.size, "All 3 prior verified snapshots must remain intact after 5th fails")
        assertEquals(retainedAfter4.map { it.displayName }, retainedAfter5thFailure.map { it.displayName })
        assertTrue(
            safDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") },
            "Failed backup .tmp artifact must be deleted",
        )
    }

    @Test
    fun `Single-URI SAF overwrite with wt and ftruncate leaves zero trailing stale bytes`(
        @TempDir tempDir: File,
    ) {
        val targetFile = File(tempDir, "single-uri-saf.psmsbak")
        val store = LocalFileBackupStore(targetFile)
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val rawPassphrase = "truncate-test-passphrase"
        val recoveryKey = RecoveryKey.generate()

        // First write a large 512 KiB archive
        val largePayload = ByteArray(512 * 1024) { (it % 251).toByte() }
        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(largePayload),
            destinationStore = store,
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        val largeEncryptedSize = targetFile.length()

        // Overwrite the SAME file with a tiny 128-byte archive
        val smallPayload = "tiny-overwritten-archive".encodeToByteArray()
        val smallSummary = engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(smallPayload),
            destinationStore = store,
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        val smallEncryptedSize = targetFile.length()

        assertTrue(
            smallEncryptedSize < largeEncryptedSize / 10,
            "Truncated overwrite must shrink file without trailing stale bytes (was $largeEncryptedSize, now $smallEncryptedSize)",
        )
        assertEquals(smallPayload.size.toLong(), smallSummary.plaintextByteCount)

        val restored = engine.restoreBackup(
            sourceStore = store,
            credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
            stagingDirectory = File(tempDir, "staging"),
        ) { stream, _ -> stream.readBytes() }
        assertArrayEquals(smallPayload, restored)
    }

    @Test
    fun `Simulated OutOfMemoryError pauses with LowMemoryKdfFallbackRequiredException until user chooses 16 MiB Argon2id or PBKDF2 once`(
        @TempDir tempDir: File,
    ) {
        val oomOn64MiB = Argon2idEngine { passwordUtf8, salt, memoryKiB, iterations, parallelism, outputLength ->
            if (memoryKiB >= Argon2idConfig.DEFAULT_MEMORY_KIB) {
                throw OutOfMemoryError("Simulated 64 MiB OOM in BouncyCastleArgon2Engine")
            }
            BouncyCastleArgon2Engine.derive(passwordUtf8, salt, memoryKiB, iterations, parallelism, outputLength)
        }
        val alwaysOom = Argon2idEngine { _, _, _, _, _, _ ->
            throw OutOfMemoryError("Simulated total Argon2id OOM")
        }

        val kdfWith64MiBOom = BackupKeyDerivation(
            nativeArgon2Engine = alwaysOom,
            jvmArgon2Engine = oomOn64MiB,
        )
        val engine64Oom = StreamingBackupEngine(
            envelopeManager = DualSlotEnvelopeManager(keyDerivation = kdfWith64MiBOom),
            allowCloudBackup = false,
        )

        val safDir = File(tempDir, "saf-oom")
        val store = VersionedSafDirectoryBackupStore(LocalDirectorySafTreeOps(safDir))
        val rawPassphrase = "oom-consent-passphrase"
        val recoveryKey = RecoveryKey.generate()
        val payload = "Urgent backup payload".encodeToByteArray()

        // Default 64 MiB + STRICT_ARGON2ID throws LowMemoryKdfFallbackRequiredException
        val oomPassphrase = rawPassphrase.toCharArray()
        assertThrows(LowMemoryKdfFallbackRequiredException::class.java) {
            engine64Oom.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = store,
                passphrase = oomPassphrase,
                recoveryKey = recoveryKey,
                argon2Config = Argon2idConfig(), // 64 MiB
            )
        }
        assertTrue(oomPassphrase.all { it == '\u0000' }, "Passphrase must be zeroized even when KDF throws")
        assertTrue(store.listVerifiedSnapshots().isEmpty(), "No snapshot should be written on OOM pause")

        // User selects 16 MiB Argon2id retry -> succeeds under STRICT_ARGON2ID
        val retry16Summary = engine64Oom.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(payload),
            destinationStore = store,
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = Argon2idConfig(memoryKiB = Argon2idConfig.MIN_MEMORY_KIB),
            kdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
        )
        assertEquals(Slot1KdfAlgorithm.ARGON2ID_V13, retry16Summary.slot1KdfAlgorithm)
        assertEquals(DerivedSlot1Kek.Backend.BOUNCYCASTLE_ARGON2ID, retry16Summary.slot1BackendUsed)

        // When even 16 MiB Argon2id OOMs, user selects one-time PBKDF2 consent -> succeeds with PBKDF2_HMAC_SHA256
        val totalOomEngine = StreamingBackupEngine(
            envelopeManager = DualSlotEnvelopeManager(
                keyDerivation = BackupKeyDerivation(
                    nativeArgon2Engine = alwaysOom,
                    jvmArgon2Engine = alwaysOom,
                ),
            ),
            allowCloudBackup = false,
        )
        val pbkdf2Summary = totalOomEngine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(payload),
            destinationStore = store,
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
            kdfFallbackPolicy = KdfFallbackPolicy.USER_CONSENTED_PBKDF2_ONCE,
        )
        assertEquals(Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256, pbkdf2Summary.slot1KdfAlgorithm)
        assertEquals(DerivedSlot1Kek.Backend.PBKDF2_HMAC_SHA256, pbkdf2Summary.slot1BackendUsed)
    }

    @Test
    fun `Pass 2 detects external ciphertext mutation between Pass 1 and Pass 2 and rolls back transaction`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val rawPassphrase = "two-pass-mutation-passphrase"
        val recoveryKey = RecoveryKey.generate()
        val stagingDir = File(tempDir, "staging")

        val fileA = File(tempDir, "archive-a.psmsbak")
        val fileB = File(tempDir, "archive-b.psmsbak")
        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream("Original SMS archive A".encodeToByteArray()),
            destinationStore = LocalFileBackupStore(fileA),
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream("Swapped SMS archive B".encodeToByteArray()),
            destinationStore = LocalFileBackupStore(fileB),
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )

        // Store returns valid archive A on Pass 1, then externally mutated archive B on Pass 2!
        val openCount = AtomicInteger(0)
        val mutatingStore = object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF
            override fun openOutputStream() = throw UnsupportedOperationException()
            override fun openInputStream(): InputStream =
                if (openCount.getAndIncrement() == 0) fileA.inputStream() else fileB.inputStream()
        }

        val committed = AtomicBoolean(false)
        val rolledBack = AtomicBoolean(false)
        val txRunner = object : RestoreTransactionRunner {
            override fun <T> runInTransaction(block: () -> T): T {
                return try {
                    val res = block()
                    committed.set(true)
                    res
                } catch (t: Throwable) {
                    rolledBack.set(true)
                    throw t
                }
            }
        }

        val restorePassphrase = rawPassphrase.toCharArray()
        assertThrows(GeneralSecurityException::class.java) {
            engine.restoreBackup(
                sourceStore = mutatingStore,
                credential = BackupUnlockCredential.Passphrase(restorePassphrase),
                stagingDirectory = stagingDir,
                transactionRunner = txRunner,
            ) { stream, _ ->
                stream.readBytes()
            }
        }

        assertFalse(committed.get(), "Transaction must NOT commit when Pass 2 detects mutation")
        assertTrue(rolledBack.get(), "Transaction MUST roll back when Pass 2 detects mutation")
        assertTrue(restorePassphrase.all { it == '\u0000' }, "Passphrase must be zeroized after aborted restore")
        assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(), "Zero plaintext temp files on disk")
    }

    @Test
    fun `Cloud restore caches only encrypted ciphertext bytes and deletes cache in finally`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val rawPassphrase = "cloud-ciphertext-cache-passphrase"
        val recoveryKey = RecoveryKey.generate()
        val secretPlaintext = "UNIQUE-OTP-918273-NEVER-ON-DISK".encodeToByteArray()
        val stagingDir = File(tempDir, "cloud-staging")

        val driveBytes = ByteArrayOutputStream()
        val driveStore = GoogleDriveAppDataBackupStore(
            uploadSinkOpener = {
                driveBytes.reset()
                driveBytes
            },
            downloadSourceOpener = { ByteArrayInputStream(driveBytes.toByteArray()) },
        )

        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(secretPlaintext),
            destinationStore = driveStore,
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )

        val restored = engine.restoreBackup(
            sourceStore = driveStore,
            credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
            stagingDirectory = stagingDir,
        ) { verifiedStream, _ ->
            // Verify only encrypted ciphertext-cache-*.tmp exists mid-restore and contains ZERO plaintext!
            val files = stagingDir.listFiles().orEmpty()
            assertEquals(1, files.size)
            assertTrue(files[0].name.startsWith(StreamingBackupEngine.CIPHERTEXT_CACHE_PREFIX))
            val cachedText = files[0].readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(cachedText.contains("UNIQUE-OTP-918273-NEVER-ON-DISK"))
            verifiedStream.readBytes()
        }

        assertArrayEquals(secretPlaintext, restored)
        assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Ciphertext cache file must be deleted in finally")
    }

    object SigkillRestoreChildRunner {
        const val READY_MARKER = "SIGKILL_RESTORE_CHILD_INSIDE_RESTORER"

        @JvmStatic
        fun main(args: Array<String>) {
            val backupFile = File(args[0])
            val noBackupDir = File(args[1])
            val printableRecoveryKey = args[2]

            val engine = StreamingBackupEngine(allowCloudBackup = false, defaultStagingDirectory = noBackupDir)
            engine.restoreBackup(
                sourceStore = LocalFileBackupStore(backupFile),
                credential = BackupUnlockCredential.PrintableRecoveryKey(printableRecoveryKey),
                stagingDirectory = noBackupDir,
            ) { verifiedStream, _ ->
                // Read first chunk to confirm live on-the-fly decryption works, then signal parent for SIGKILL.
                val probe = ByteArray(128)
                val read = verifiedStream.read(probe)
                check(read > 0) { "Expected decrypted bytes inside restorer" }
                println(READY_MARKER)
                System.out.flush()
                Thread.sleep(60_000L)
            }
        }
    }

    private fun containsSubArray(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    /**
     * Generates a deterministic stream of [totalBytes] without allocating heap memory proportional to [totalBytes].
     */
    private class DeterministicArchiveInputStream(
        private val totalBytes: Long,
    ) : InputStream() {
        private var position: Long = 0L

        override fun read(): Int {
            if (position >= totalBytes) return -1
            val b = byteAt(position)
            position++
            return b.toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (position >= totalBytes) return -1
            val toGenerate = min(len.toLong(), totalBytes - position).toInt()
            var pos = position
            for (i in 0 until toGenerate) {
                // Fast deterministic xorshift-like byte mixer across 64-bit stream offset
                val mixed = (pos xor (pos ushr 17) xor (pos * 0x5DEECE66DL ushr 24)).toInt()
                b[off + i] = mixed.toByte()
                pos++
            }
            position = pos
            return toGenerate
        }

        private fun byteAt(pos: Long): Byte {
            val mixed = (pos xor (pos ushr 17) xor (pos * 0x5DEECE66DL ushr 24)).toInt()
            return mixed.toByte()
        }
    }
}
