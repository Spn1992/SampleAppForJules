package com.mysmsapp.privatesms.feature.backup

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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

class StreamingBackupEngineTest {
    private val testArgon2Config =
        Argon2idConfig(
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
        val store = TestLocalFileBackupStore(backupFile)
        val engine = StreamingBackupEngine(allowCloudBackup = true)

        val passphrase = "260mb-streaming-mms-passphrase!".toCharArray()
        val recoveryKey = RecoveryKey.generate()

        // Use default production 64 MiB Argon2id config inside the 256 MiB heap to prove
        // Argon2id (64 MiB) + 260 MiB streaming encrypt + post-backup verify never OOMs!
        val productionArgon2 = Argon2idConfig()

        val summary =
            DeterministicArchiveInputStream(totalBytes).use { archiveSource ->
                engine.createAndVerifyBackup(
                    plaintextArchiveSource = archiveSource,
                    destinationStore = store,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = productionArgon2,
                )
            }

        // Caller passphrase must be zeroized after backup
        assertTrue(passphrase.all { it == '\u0000' }, "Caller passphrase must be zeroized after backup")
        assertEquals(totalBytes, summary.plaintextByteCount)
        assertTrue(backupFile.length() > totalBytes, "Encrypted backup must exceed plaintext size due to header + GCM tags")

        // Verify unlock & streaming SHA-256 via printable 256-bit Recovery Key (Slot 2)
        val (verifiedBytes, verifiedSha256Hex) =
            store.openInputStream().use { cipherStream ->
                engine.readAuthenticatedStream(
                    encryptedInputStream = cipherStream,
                    credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey.printableCode),
                ) { decryptStream, _ ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(StreamingBackupEngine.STREAM_BUFFER_SIZE_BYTES)
                    var count = 0L
                    while (true) {
                        val r = decryptStream.read(buf)
                        if (r < 0) break
                        digest.update(buf, 0, r)
                        count += r
                    }
                    count to digest.digest().joinToString("") { "%02x".format(it) }
                }
            }
        assertEquals(totalBytes, verifiedBytes)
        assertEquals(summary.plaintextSha256Hex, verifiedSha256Hex)

        // Restore using Recovery Key via two-pass StreamingAead without writing any plaintext to disk
        val restoredDigestHex =
            engine.runTwoPassRestore(
                sourceStore = store,
                credential = BackupUnlockCredential.PrintableRecoveryKey(recoveryKey),
                stagingDirectory = stagingDir,
                expectedPlaintextSha256Hex = summary.plaintextSha256Hex,
            ) { verifiedStream, metadata ->
                // Zero decrypted temporary files on disk even mid-restore!
                assertTrue(
                    !stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(),
                    "Two-pass local restore must create zero temporary files on disk",
                )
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
        assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(), "Zero temp files may exist after restore")
    }

    @Test
    fun `Empty 0-byte and exact 1 MiB boundary archives round-trip cleanly`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val rawPassphrase = "boundary-test-passphrase"
        val recoveryKey = RecoveryKey.generate()
        val stagingDir = File(tempDir, "staging")

        for (size in listOf(0, 1_048_576, 1_048_577)) {
            val payload = ByteArray(size) { (it * 31 + 17).toByte() }
            val file = File(tempDir, "boundary-$size.psmsbak")
            val store = TestLocalFileBackupStore(file)

            val backupPassphrase = rawPassphrase.toCharArray()
            val summary =
                engine.createAndVerifyBackup(
                    plaintextArchiveSource = ByteArrayInputStream(payload),
                    destinationStore = store,
                    passphrase = backupPassphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                )
            assertTrue(backupPassphrase.all { it == '\u0000' })
            assertEquals(size.toLong(), summary.plaintextByteCount)

            val restorePassphrase = rawPassphrase.toCharArray()
            val restored =
                engine.runTwoPassRestore(
                    sourceStore = store,
                    credential = BackupUnlockCredential.Passphrase(restorePassphrase),
                    stagingDirectory = stagingDir,
                ) { verifiedStream, _ ->
                    verifiedStream.readBytes()
                }
            assertTrue(restorePassphrase.all { it == '\u0000' })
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
        val store = TestLocalFileBackupStore(backupFile)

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
        val wrongPassphrase = "wrong-user-passphrase".toCharArray()

        assertThrows(GeneralSecurityException::class.java) {
            engine.runTwoPassRestore(
                sourceStore = store,
                credential = BackupUnlockCredential.Passphrase(wrongPassphrase),
                stagingDirectory = stagingDir,
            ) { _, _ ->
                dbRowsWritten.incrementAndGet()
            }
        }
        assertTrue(wrongPassphrase.all { it == '\u0000' }, "Wrong passphrase buffer must still be zeroized on failure")

        assertThrows(GeneralSecurityException::class.java) {
            engine.runTwoPassRestore(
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
        val store = TestLocalFileBackupStore(fullBackupFile)
        val rawPassphrase = "truncation-test-passphrase"
        val recoveryKey = RecoveryKey.generate()

        // 5.5 MiB spans 6 distinct 1 MiB Tink AES256_GCM_HKDF_1MB segments.
        val payloadSize = 5L * 1024L * 1024L + 512L * 1024L
        val summary =
            DeterministicArchiveInputStream(payloadSize).use { src ->
                engine.createAndVerifyBackup(
                    plaintextArchiveSource = src,
                    destinationStore = store,
                    passphrase = rawPassphrase.toCharArray(),
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                )
            }

        val fullLength = fullBackupFile.length()
        val truncationLengths =
            listOf(
                8L, // truncated preamble
                80L, // truncated envelope header
                summary.headerLengthBytes.toLong() + 16L, // truncated Tink stream header
                2L * 1024L * 1024L + 500_000L, // truncated after 2 valid 1 MiB chunks!
                fullLength - 1L, // missing final byte of EOF segment tag!
            )

        val dbRowsWritten = AtomicInteger(0)

        for (cutLength in truncationLengths) {
            val truncatedFile = File(tempDir, "truncated-$cutLength.psmsbak")
            fullBackupFile.copyTo(truncatedFile, overwrite = true)
            RandomAccessFile(truncatedFile, "rw").use { it.setLength(cutLength) }

            val truncatedStore = TestLocalFileBackupStore(truncatedFile)
            assertThrows(
                Exception::class.java,
                {
                    engine.runTwoPassRestore(
                        sourceStore = truncatedStore,
                        credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                        stagingDirectory = stagingDir,
                    ) { _, _ ->
                        dbRowsWritten.incrementAndGet()
                    }
                },
                "Truncation to $cutLength bytes must fail restore",
            )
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
        val store = TestLocalFileBackupStore(fullBackupFile)
        val rawPassphrase = "bitflip-test-passphrase"
        val recoveryKey = RecoveryKey.generate()

        // 3.5 MiB spans 4 Tink segments so flipping a bit near EOF happens AFTER 3 MiB decrypt cleanly!
        val payloadSize = 3L * 1024L * 1024L + 512L * 1024L
        val summary =
            DeterministicArchiveInputStream(payloadSize).use { src ->
                engine.createAndVerifyBackup(
                    plaintextArchiveSource = src,
                    destinationStore = store,
                    passphrase = rawPassphrase.toCharArray(),
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                )
            }

        val flipOffsets =
            listOf(
                32L, // header metadata timestamp byte
                summary.headerLengthBytes.toLong() + 128L, // inside first 1 MiB ciphertext segment
                fullBackupFile.length() - 8L, // inside final ciphertext segment's GCM tag!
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

            val corruptedStore = TestLocalFileBackupStore(corruptedFile)
            assertThrows(
                Exception::class.java,
                {
                    engine.runTwoPassRestore(
                        sourceStore = corruptedStore,
                        credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                        stagingDirectory = stagingDir,
                    ) { _, _ ->
                        dbRowsWritten.incrementAndGet()
                    }
                },
                "Bit flip at offset $offset must fail authentication",
            )
            assertEquals(0, dbRowsWritten.get(), "Zero DB rows may be written on bit flip at offset $offset")
            assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(), "Zero temp files after bit-flip failure")
        }
    }

    @Test
    fun `SAF local store, Google Drive appDataFolder store, and offline build flavor enforce transport policy`() {
        val rawPassphrase = "transport-policy-passphrase"
        val recoveryKey = RecoveryKey.generate()
        val payload = "Encrypted backup payload for SAF and Drive appDataFolder".encodeToByteArray()

        // SAF store works even when cloud backup is disabled (offline flavor)
        val safBytes = ByteArrayOutputStream()
        val safStore =
            SafDocumentBackupStore(
                outputOpener = {
                    safBytes.reset()
                    safBytes
                },
                inputOpener = { ByteArrayInputStream(safBytes.toByteArray()) },
            )
        val offlineEngine = StreamingBackupEngine(allowCloudBackup = false)
        val safSummary =
            offlineEngine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = safStore,
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        assertEquals(BackupStorageKind.LOCAL_SAF, safSummary.storageKind)

        val driveStore = TestCloudBackupStore()

        // Offline flavor rejects Google Drive cloud transport
        assertThrows(CloudBackupDisabledException::class.java) {
            offlineEngine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = driveStore,
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }

        // Standard flavor permits Google Drive appDataFolder encrypted uploads & verification
        val standardEngine = StreamingBackupEngine(allowCloudBackup = true)
        val driveSummary =
            standardEngine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = driveStore,
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        assertEquals(BackupStorageKind.GOOGLE_DRIVE_APPDATA, driveSummary.storageKind)
        assertEquals(payload.size.toLong(), driveSummary.plaintextByteCount)

        // Default engine honors active Gradle flavor's BuildConfig.ALLOW_CLOUD_BACKUP
        val flavorDefaultEngine = StreamingBackupEngine()
        if (BuildConfig.ALLOW_CLOUD_BACKUP) {
            val res =
                flavorDefaultEngine.createAndVerifyBackup(
                    plaintextArchiveSource = ByteArrayInputStream(payload),
                    destinationStore = driveStore,
                    passphrase = rawPassphrase.toCharArray(),
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                )
            assertEquals(BackupStorageKind.GOOGLE_DRIVE_APPDATA, res.storageKind)
        } else {
            assertThrows(CloudBackupDisabledException::class.java) {
                flavorDefaultEngine.createAndVerifyBackup(
                    plaintextArchiveSource = ByteArrayInputStream(payload),
                    destinationStore = driveStore,
                    passphrase = rawPassphrase.toCharArray(),
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                )
            }
        }
    }

    @Test
    fun `Single-URI SAF overwrite with wt and ftruncate leaves zero trailing stale bytes`(
        @TempDir tempDir: File,
    ) {
        val targetFile = File(tempDir, "single-uri-saf.psmsbak")
        val store = TestLocalFileBackupStore(targetFile)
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
        val smallSummary =
            engine.createAndVerifyBackup(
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

        val restored =
            engine.runTwoPassRestore(
                sourceStore = store,
                credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                stagingDirectory = File(tempDir, "staging"),
            ) { stream, _ -> stream.readBytes() }
        assertArrayEquals(smallPayload, restored)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `Simulated OutOfMemoryError pauses with LowMemoryKdfFallbackRequiredException until user chooses 16 MiB Argon2id or PBKDF2 once`(
        @TempDir tempDir: File,
    ) {
        val oomOn64MiB =
            Argon2idEngine { passwordUtf8, salt, config, outputLength ->
                if (config.memoryKiB >= Argon2idConfig.DEFAULT_MEMORY_KIB) {
                    throw OutOfMemoryError("Simulated 64 MiB OOM in BouncyCastleArgon2Engine")
                }
                BouncyCastleArgon2Engine.derive(passwordUtf8, salt, config, outputLength)
            }
        val alwaysOom =
            Argon2idEngine { _, _, _, _ ->
                throw OutOfMemoryError("Simulated total Argon2id OOM")
            }

        val kdfWith64MiBOom =
            BackupKeyDerivation(
                nativeArgon2Engine = alwaysOom,
                jvmArgon2Engine = oomOn64MiB,
            )
        val engine64Oom =
            StreamingBackupEngine(
                envelopeManager = DualSlotEnvelopeManager(keyDerivation = kdfWith64MiBOom),
                allowCloudBackup = false,
            )

        val backupFile = File(tempDir, "oom-backup.psmsbak")
        val store = TestLocalFileBackupStore(backupFile)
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
        assertFalse(backupFile.exists(), "No output file should be written on OOM pause")

        // User selects 16 MiB Argon2id retry -> succeeds under STRICT_ARGON2ID
        val retry16Summary =
            engine64Oom.createAndVerifyBackup(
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
        val totalOomEngine =
            StreamingBackupEngine(
                envelopeManager =
                    DualSlotEnvelopeManager(
                        keyDerivation =
                            BackupKeyDerivation(
                                nativeArgon2Engine = alwaysOom,
                                jvmArgon2Engine = alwaysOom,
                            ),
                    ),
                allowCloudBackup = false,
            )
        val pbkdf2Summary =
            totalOomEngine.createAndVerifyBackup(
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
        listOf(fileA to "Original SMS archive A", fileB to "Swapped SMS archive B").forEach { (file, text) ->
            engine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(text.encodeToByteArray()),
                destinationStore = TestLocalFileBackupStore(file),
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }

        // 1. Header mutation (swapping archive A -> archive B) is rejected BEFORE opening SuspendRestoreTransactionRunner.
        val headerSwapStore = twoPassSwappingStore(pass1 = { fileA.inputStream() }, pass2 = { fileB.inputStream() })
        val headerTxRunner = RecordingSuspendTransactionRunner()
        val headerPassphrase = rawPassphrase.toCharArray()
        assertThrows(GeneralSecurityException::class.java) {
            engine.runTwoPassRestoreWithTransaction(
                sourceStore = headerSwapStore,
                credential = BackupUnlockCredential.Passphrase(headerPassphrase),
                stagingDirectory = stagingDir,
                transactionRunner = headerTxRunner,
            ) { stream, _ -> stream.readBytes() }
        }
        assertEquals(0, headerTxRunner.entered.get(), "Header mutation must abort before opening transaction")
        assertFalse(headerTxRunner.committed.get(), "Transaction must NOT commit when Pass 2 detects header mutation")
        assertFalse(headerTxRunner.rolledBack.get(), "Unopened transaction must not report rollback on header mutation")
        assertTrue(headerPassphrase.all { it == '\u0000' }, "Passphrase must be zeroized after aborted restore")
        assertTrue(!stagingDir.exists() || stagingDir.listFiles().isNullOrEmpty(), "Zero plaintext temp files on disk")

        // 2. Ciphertext body tamper (same header, flipped ciphertext byte) enters transaction and rolls back.
        val tamperedBodyBytes = fileA.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        val bodyTamperStore = twoPassSwappingStore(pass1 = { fileA.inputStream() }, pass2 = { ByteArrayInputStream(tamperedBodyBytes) })
        val bodyTxRunner = RecordingSuspendTransactionRunner()
        val bodyPassphrase = rawPassphrase.toCharArray()
        assertThrows(Exception::class.java) {
            engine.runTwoPassRestoreWithTransaction(
                sourceStore = bodyTamperStore,
                credential = BackupUnlockCredential.Passphrase(bodyPassphrase),
                stagingDirectory = stagingDir,
                transactionRunner = bodyTxRunner,
            ) { stream, _ -> stream.readBytes() }
        }
        assertEquals(1, bodyTxRunner.entered.get(), "Ciphertext body tamper occurs inside Pass 2 transaction")
        assertFalse(bodyTxRunner.committed.get(), "Transaction must NOT commit when Pass 2 detects body tamper")
        assertTrue(bodyTxRunner.rolledBack.get(), "Transaction MUST roll back when Pass 2 detects body tamper")
        assertTrue(bodyPassphrase.all { it == '\u0000' }, "Passphrase must be zeroized after aborted restore")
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

        val driveStore = TestCloudBackupStore()

        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream(secretPlaintext),
            destinationStore = driveStore,
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )

        val restored =
            engine.runTwoPassRestore(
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
        assertTrue(stagingDir.listFiles().isNullOrEmpty(), "Ciphertext cache file must be deleted on close")
    }

    @Test
    fun `createAndVerifyBackup and two-pass suspending restore run exactly 1 Argon2id derivation each`(
        @TempDir tempDir: File,
    ) {
        val argon2Calls = AtomicInteger(0)
        val countingArgon2 =
            Argon2idEngine { passwordUtf8, salt, config, outputLength ->
                argon2Calls.incrementAndGet()
                BouncyCastleArgon2Engine.derive(passwordUtf8, salt, config, outputLength)
            }
        val engine =
            StreamingBackupEngine(
                envelopeManager =
                    DualSlotEnvelopeManager(
                        keyDerivation =
                            BackupKeyDerivation(
                                nativeArgon2Engine = countingArgon2,
                                jvmArgon2Engine = countingArgon2,
                            ),
                    ),
                allowCloudBackup = true,
            )

        val backupFile = File(tempDir, "single-kdf.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val inputOpens = AtomicInteger(0)
        val countingStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream() = backupFile.outputStream()

                override fun openInputStream(): InputStream {
                    inputOpens.incrementAndGet()
                    return backupFile.inputStream()
                }
            }
        val rawPassphrase = "single-kdf-passphrase!"
        val recoveryKey = RecoveryKey.generate()
        val payload = "SMS archive payload for single KDF budget test".encodeToByteArray()

        // 1. Backup + post-write verify: 1 Argon2id derivation, 1 read-back decryption
        val summary =
            engine.createAndVerifyBackup(
                plaintextArchiveSource = ByteArrayInputStream(payload),
                destinationStore = countingStore,
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        assertEquals(1, argon2Calls.get(), "createAndVerifyBackup must derive Argon2id exactly once")
        assertEquals(1, inputOpens.get(), "createAndVerifyBackup must decrypt archive exactly once for verification")

        // 2. Two-pass suspending restore: 1 Argon2id derivation, 2 stream opens (Pass 1 + Pass 2)
        argon2Calls.set(0)
        inputOpens.set(0)
        val restored =
            engine.runTwoPassRestore(
                sourceStore = countingStore,
                credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                stagingDirectory = stagingDir,
                expectedPlaintextSha256Hex = summary.plaintextSha256Hex,
            ) { verifiedStream, _ ->
                verifiedStream.readBytes()
            }
        assertArrayEquals(payload, restored)
        assertEquals(1, argon2Calls.get(), "Two-pass restore must derive Argon2id exactly once across Pass 1 and Pass 2")
        assertEquals(2, inputOpens.get(), "Two-pass restore must open archive stream twice (Pass 1 + Pass 2)")
    }

    @Test
    fun `two-pass suspending restore rejects header mutation between Pass 1 and Pass 2`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val rawPassphrase = "swap-archive-passphrase!"
        val recoveryKey = RecoveryKey.generate()
        val archiveA = File(tempDir, "archiveA.psmsbak")
        val archiveB = File(tempDir, "archiveB.psmsbak")
        val stagingDir = File(tempDir, "staging")

        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream("Payload A".encodeToByteArray()),
            destinationStore = TestLocalFileBackupStore(archiveA),
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )
        engine.createAndVerifyBackup(
            plaintextArchiveSource = ByteArrayInputStream("Payload B".encodeToByteArray()),
            destinationStore = TestLocalFileBackupStore(archiveB),
            passphrase = rawPassphrase.toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = testArgon2Config,
        )

        val swappingStore = twoPassSwappingStore(pass1 = { archiveA.inputStream() }, pass2 = { archiveB.inputStream() })

        val dbRowsWritten = AtomicInteger(0)
        assertThrows(GeneralSecurityException::class.java) {
            engine.runTwoPassRestore(
                sourceStore = swappingStore,
                credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                stagingDirectory = stagingDir,
            ) { _, _ ->
                dbRowsWritten.incrementAndGet()
            }
        }
        assertEquals(0, dbRowsWritten.get(), "Mutated header between Pass 1 and Pass 2 must abort before DB writes")
    }

    @Test
    fun `beginRestorePass1Suspend rejects tampered EOF segment even when pass1Scan returns early`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val archiveFile = File(tempDir, "eof-tampered.psmsbak")
        val stagingDir = File(tempDir, "staging")
        val rawPassphrase = "eof-auth-passphrase!"
        val recoveryKey = RecoveryKey.generate()

        val payloadSize = 2L * 1024L * 1024L + 128L * 1024L
        DeterministicArchiveInputStream(payloadSize).use { src ->
            engine.createAndVerifyBackup(
                plaintextArchiveSource = src,
                destinationStore = TestLocalFileBackupStore(archiveFile),
                passphrase = rawPassphrase.toCharArray(),
                recoveryKey = recoveryKey,
                argon2Config = testArgon2Config,
            )
        }

        // Flip a bit in the final Tink segment's GCM tag near EOF
        RandomAccessFile(archiveFile, "rw").use { raf ->
            val pos = raf.length() - 4L
            raf.seek(pos)
            val original = raf.read()
            raf.seek(pos)
            raf.write(original xor 0xFF)
        }

        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                engine
                    .beginRestorePass1Suspend(
                        sourceStore = TestLocalFileBackupStore(archiveFile),
                        credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                        stagingDirectory = stagingDir,
                    ) { stream, _ ->
                        // Deliberately read only 64 bytes and return early; engine must still drain & verify EOF!
                        val prefix = ByteArray(64)
                        stream.read(prefix)
                        prefix.size
                    }.close()
            }
        }
    }

    @Test
    fun `createAndVerifyBackupSuspend enforces transport policy and zeroizes passphrase`() {
        val offlineEngine = StreamingBackupEngine(allowCloudBackup = false)
        val driveStore = TestCloudBackupStore()
        val passphrase = "suspend-transport-policy-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val writeCalled = AtomicBoolean(false)

        assertThrows(CloudBackupDisabledException::class.java) {
            kotlinx.coroutines.runBlocking {
                offlineEngine.createAndVerifyBackupSuspend(
                    destinationStore = driveStore,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                ) { out ->
                    writeCalled.set(true)
                    out.write("blocked".encodeToByteArray())
                }
            }
        }

        assertFalse(writeCalled.get(), "writePlaintext must not run when transport policy rejects destination")
        assertTrue(passphrase.all { it == '\u0000' }, "Passphrase must be zeroized when transport policy throws")
    }

    @Test
    fun `createAndVerifyBackupSuspend skips sealing on writePlaintext failure and zeroizes passphrase`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val backupFile = File(tempDir, "unsealed-suspend.psmsbak")
        val inputOpens = AtomicInteger(0)
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = FileOutputStream(backupFile, false)

                override fun openInputStream(): InputStream {
                    inputOpens.incrementAndGet()
                    return FileInputStream(backupFile)
                }
            }
        val rawPassphrase = "suspend-unsealed-failure-passphrase"
        val passphrase = rawPassphrase.toCharArray()
        val recoveryKey = RecoveryKey.generate()

        val thrown =
            assertThrows(IOException::class.java) {
                kotlinx.coroutines.runBlocking {
                    engine.createAndVerifyBackupSuspend(
                        destinationStore = store,
                        passphrase = passphrase,
                        recoveryKey = recoveryKey,
                        argon2Config = testArgon2Config,
                    ) { out ->
                        out.write("partial-plaintext-before-error".encodeToByteArray())
                        kotlinx.coroutines.yield()
                        throw IOException("Simulated source read failure mid-stream")
                    }
                }
            }

        assertEquals("Simulated source read failure mid-stream", thrown.message)
        assertTrue(passphrase.all { it == '\u0000' }, "Passphrase must be zeroized on writePlaintext failure")
        assertEquals(0, inputOpens.get(), "Post-backup verification must not run after writePlaintext fails")
        assertTrue(backupFile.length() > 0L, "Partial unsealed bytes should exist before verification rejection")

        // Unsealed archive lacks Tink's final AEAD EOF tag and must fail decryption/verification.
        assertThrows(Exception::class.java) {
            FileInputStream(backupFile).use { cipherStream ->
                engine.verifyArchiveStream(
                    encryptedInputStream = cipherStream,
                    credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                )
            }
        }
    }

    @Test
    fun `createAndVerifyBackupSuspend verifies SHA-256, tracks progress, and zeroizes passphrase`(
        @TempDir tempDir: File,
    ) {
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val backupFile = File(tempDir, "verified-suspend.psmsbak")
        val rawPassphrase = "suspend-sha256-verify-passphrase"
        val passphrase = rawPassphrase.toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val chunk1 = "first-suspending-chunk-".encodeToByteArray()
        val chunk2 = "second-suspending-chunk".encodeToByteArray()
        val fullPayload = chunk1 + chunk2
        val expectedSha256Hex =
            with(StreamingBackupEngine) {
                MessageDigest.getInstance("SHA-256").digest(fullPayload).toHexLower()
            }
        val progressCallbacks = mutableListOf<Long>()
        val inputOpens = AtomicInteger(0)
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = FileOutputStream(backupFile, false)

                override fun openInputStream(): InputStream {
                    inputOpens.incrementAndGet()
                    return FileInputStream(backupFile)
                }
            }

        val summary =
            kotlinx.coroutines.runBlocking {
                engine.createAndVerifyBackupSuspend(
                    destinationStore = store,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                    onPlaintextBytesEncrypted = { progressCallbacks.add(it) },
                ) { out ->
                    out.write(chunk1)
                    kotlinx.coroutines.yield()
                    out.write(chunk2)
                }
            }

        assertTrue(passphrase.all { it == '\u0000' }, "Passphrase must be zeroized after successful suspend backup")
        assertEquals(fullPayload.size.toLong(), summary.plaintextByteCount)
        assertEquals(expectedSha256Hex, summary.plaintextSha256Hex)
        assertEquals(1, inputOpens.get(), "Post-backup SHA-256 verification must read back archive once")
        assertEquals(listOf(chunk1.size.toLong(), fullPayload.size.toLong()), progressCallbacks)

        val restored =
            engine.runTwoPassRestore(
                sourceStore = store,
                credential = BackupUnlockCredential.Passphrase(rawPassphrase.toCharArray()),
                stagingDirectory = File(tempDir, "staging"),
                expectedPlaintextSha256Hex = expectedSha256Hex,
            ) { stream, _ -> stream.readBytes() }
        assertArrayEquals(fullPayload, restored)
    }

    @Test
    fun `createAndVerifyBackupSuspend rejects tampered read-back during verification and zeroizes passphrase`() {
        val engine = StreamingBackupEngine(allowCloudBackup = false)
        val passphrase = "suspend-tamper-verify-passphrase".toCharArray()
        val recoveryKey = RecoveryKey.generate()
        val payload = "payload-for-tampered-readback".encodeToByteArray()
        val tamperedStore =
            object : BackupArtifactStore {
                private val buffer = ByteArrayOutputStream()

                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream {
                    buffer.reset()
                    return buffer
                }

                override fun openInputStream(): InputStream {
                    val corrupted = buffer.toByteArray()
                    corrupted[corrupted.lastIndex] = (corrupted[corrupted.lastIndex].toInt() xor 0xFF).toByte()
                    return ByteArrayInputStream(corrupted)
                }
            }

        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                engine.createAndVerifyBackupSuspend(
                    destinationStore = tamperedStore,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = testArgon2Config,
                ) { out ->
                    out.write(payload)
                }
            }
        }
        assertTrue(passphrase.all { it == '\u0000' }, "Passphrase must be zeroized on verification failure")
    }

    private class TestLocalFileBackupStore(
        private val file: File,
    ) : BackupArtifactStore {
        override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

        override fun openOutputStream(): OutputStream {
            file.parentFile?.mkdirs()
            val fos = FileOutputStream(file, false)
            FileDescriptorSyncHelper.truncateToZero(fos.fd, fos)
            return fos
        }

        override fun openInputStream(): InputStream = FileInputStream(file)
    }

    private class TestCloudBackupStore : BackupArtifactStore {
        private val bytes = ByteArrayOutputStream()

        override val storageKind: BackupStorageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA

        override fun openOutputStream(): OutputStream {
            bytes.reset()
            return bytes
        }

        override fun openInputStream(): InputStream = ByteArrayInputStream(bytes.toByteArray())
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

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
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

    private class RecordingSuspendTransactionRunner : SuspendRestoreTransactionRunner {
        val entered = AtomicInteger(0)
        val committed = AtomicBoolean(false)
        val rolledBack = AtomicBoolean(false)

        override suspend fun <T> runInTransaction(block: suspend () -> T): T {
            entered.incrementAndGet()
            return try {
                val result = block()
                committed.set(true)
                result
            } catch (t: Throwable) {
                rolledBack.set(true)
                throw t
            }
        }
    }
}

private fun <T> StreamingBackupEngine.runTwoPassRestore(
    sourceStore: BackupArtifactStore,
    credential: BackupUnlockCredential,
    stagingDirectory: File,
    expectedPlaintextSha256Hex: String? = null,
    restorer: suspend (InputStream, RestoredBackupMetadata) -> T,
): T =
    kotlinx.coroutines.runBlocking {
        beginRestorePass1Suspend(
            sourceStore = sourceStore,
            credential = credential,
            stagingDirectory = stagingDirectory,
            expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
        ) { _, _ -> Unit }
            .use { prepared ->
                prepared.executePass2Suspend(restorer = restorer)
            }
    }

private fun <T> StreamingBackupEngine.runTwoPassRestoreWithTransaction(
    sourceStore: BackupArtifactStore,
    credential: BackupUnlockCredential,
    stagingDirectory: File,
    transactionRunner: SuspendRestoreTransactionRunner,
    restorer: suspend (InputStream, RestoredBackupMetadata) -> T,
): T =
    kotlinx.coroutines.runBlocking {
        beginRestorePass1Suspend(
            sourceStore = sourceStore,
            credential = credential,
            stagingDirectory = stagingDirectory,
        ) { _, _ -> Unit }
            .use { prepared ->
                prepared.executePass2Suspend(
                    transactionRunner = transactionRunner,
                    restorer = restorer,
                )
            }
    }

private fun twoPassSwappingStore(
    pass1: () -> InputStream,
    pass2: () -> InputStream,
): BackupArtifactStore {
    val openCount = AtomicInteger(0)
    return object : BackupArtifactStore {
        override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

        override fun openOutputStream() = throw UnsupportedOperationException()

        override fun openInputStream(): InputStream = if (openCount.incrementAndGet() == 1) pass1() else pass2()
    }
}
