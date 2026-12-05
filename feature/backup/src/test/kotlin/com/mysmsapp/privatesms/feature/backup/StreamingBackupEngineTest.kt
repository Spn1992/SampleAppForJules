package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.UnlockSlot
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.MessageDigest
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

        // Restore using Recovery Key and stream-hash the verified archive without holding 260 MiB in RAM
        val restoredDigestHex = engine.restoreBackup(
            sourceStore = store,
            credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey),
            stagingDirectory = stagingDir,
            expectedPlaintextSha256Hex = summary.plaintextSha256Hex,
        ) { verifiedStream, metadata ->
            assertEquals(totalBytes, metadata.plaintextByteCount)
            assertEquals(UnlockSlot.RECOVERY_KEY_SLOT_2, metadata.unlockedSlot)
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
        assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Temporary restore staging files must be deleted")
    }

    @Test
    fun `Empty 0-byte and exact 1 MiB boundary archives round-trip cleanly`(@TempDir tempDir: File) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val passphrase = "boundary-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val stagingDir = File(tempDir, "staging")

        for (size in listOf(0, 1_048_576, 1_048_577)) {
            val payload = ByteArray(size) { (it * 31 + 17).toByte() }
            val file = File(tempDir, "boundary-$size.psmsbak")
            val store = LocalFileBackupStore(file)

            val summary = engine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = store,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
            assertEquals(size.toLong(), summary.plaintextByteCount)

            val restored = engine.restoreBackup(
                sourceStore = store,
                credential = BackupUnlockCredential.Passphrase(passphrase),
                stagingDirectory = stagingDir,
            ) { verifiedStream, _ ->
                verifiedStream.readBytes()
            }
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

        val dbRowsWritten = AtomicInteger(0)

        assertThrows(GeneralSecurityException::class.java) {
            engine.restoreBackup(
                sourceStore = store,
                credential = BackupUnlockCredential.Passphrase("wrong-user-passphrase".toCharArray()),
                stagingDirectory = stagingDir,
            ) { _, _ ->
                dbRowsWritten.incrementAndGet()
            }
        }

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
        assertTrue(stagingDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `Truncated streams at header, mid-stream, and final byte fail inside newDecryptingStream before DB writes`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val fullBackupFile = File(tempDir, "full-5mb.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val store = LocalFileBackupStore(fullBackupFile)
        val passphrase = "truncation-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // 5.5 MiB spans 6 distinct 1 MiB Tink AES256_GCM_HKDF_1MB segments.
        val payloadSize = 5L * 1024L * 1024L + 512L * 1024L
        val summary = DeterministicArchiveInputStream(payloadSize).use { src ->
            engine.createAndVerifyBackup(
                plaintextArchiveSource = src,
                destinationStore = store,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }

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
            assertThrows(
                Exception::class.java,
                {
                    engine.restoreBackup(
                        sourceStore = truncatedStore,
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                        stagingDirectory = stagingDir,
                    ) { _, _ ->
                        dbRowsWritten.incrementAndGet()
                    }
                },
                "Truncation to $cutLength bytes must fail restore",
            )
            assertEquals(0, dbRowsWritten.get(), "Zero DB rows may be written on truncated stream ($cutLength bytes)")
            assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Staging file must be cleaned up after truncation failure")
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
        val passphrase = "bitflip-test-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // 3.5 MiB spans 4 Tink segments so flipping a bit near EOF happens AFTER 3 MiB decrypt cleanly!
        val payloadSize = 3L * 1024L * 1024L + 512L * 1024L
        val summary = DeterministicArchiveInputStream(payloadSize).use { src ->
            engine.createAndVerifyBackup(
                plaintextArchiveSource = src,
                destinationStore = store,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }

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
            assertThrows(
                Exception::class.java,
                {
                    engine.restoreBackup(
                        sourceStore = corruptedStore,
                        credential = BackupUnlockCredential.Passphrase(passphrase),
                        stagingDirectory = stagingDir,
                    ) { _, _ ->
                        dbRowsWritten.incrementAndGet()
                    }
                },
                "Bit flip at offset $offset must fail authentication",
            )
            assertEquals(0, dbRowsWritten.get(), "Zero DB rows may be written on bit flip at offset $offset")
            assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Staging file must be cleaned up after bit-flip failure")
        }
    }

    @Test
    fun `SAF local store, Google Drive appDataFolder store, and offline build flavor enforce transport policy`() {
        val passphrase = "transport-policy-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val payload = "Encrypted backup payload for SAF and Drive appDataFolder".encodeToByteArray()

        // SAF store works even when cloud backup is disabled (offline flavor)
        val safBytes = ByteArrayOutputStream()
        val safStore = SafDocumentBackupStore(
            outputOpener = {
                safBytes.reset()
                safBytes
            },
            inputOpener = { ByteArrayInputStream(safBytes.toByteArray()) },
        )
        val offlineEngine = StreamingBackupEngine(allowCloudBackup = false)
        val safSummary = offlineEngine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(payload),
            destinationStore = safStore,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        assertEquals(BackupStorageKind.LOCAL_SAF, safSummary.storageKind)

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
        )

        // Offline flavor rejects Google Drive cloud transport
        assertThrows(CloudBackupDisabledException::class.java) {
            offlineEngine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = driveStore,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }

        // Standard flavor permits Google Drive appDataFolder encrypted uploads & verification
        val standardEngine = StreamingBackupEngine(allowCloudBackup = true)
        val driveSummary = standardEngine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(payload),
            destinationStore = driveStore,
            passphrase = passphrase,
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
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
            assertEquals(BackupStorageKind.GOOGLE_DRIVE_APPDATA, res.storageKind)
        } else {
            assertThrows(CloudBackupDisabledException::class.java) {
                flavorDefaultEngine.createAndVerifyBackup(
                    plaintextArchiveSource = ByteArrayInputStream(payload),
                    destinationStore = driveStore,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                )
            }
        }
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
