package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.DerivedSlot1Kek
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.OpenedBackupEnvelope
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.UnlockSlot
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID

data class CompletedBackupSummary(
    val backupId: UUID,
    val createdAtEpochMillis: Long,
    val plaintextByteCount: Long,
    val plaintextSha256Hex: String,
    val headerLengthBytes: Int,
    val slot1KdfAlgorithm: Slot1KdfAlgorithm,
    val slot1BackendUsed: DerivedSlot1Kek.Backend,
    val storageKind: BackupStorageKind,
)

data class BackupVerificationResult(
    val backupId: UUID,
    val createdAtEpochMillis: Long,
    val unlockedSlot: UnlockSlot,
    val plaintextByteCount: Long,
    val plaintextSha256: ByteArray,
    val plaintextSha256Hex: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BackupVerificationResult) return false
        return backupId == other.backupId &&
            createdAtEpochMillis == other.createdAtEpochMillis &&
            unlockedSlot == other.unlockedSlot &&
            plaintextByteCount == other.plaintextByteCount &&
            SecretMemory.constantTimeEquals(plaintextSha256, other.plaintextSha256)
    }

    override fun hashCode(): Int = backupId.hashCode()
}

data class RestoredBackupMetadata(
    val backupId: UUID,
    val createdAtEpochMillis: Long,
    val unlockedSlot: UnlockSlot,
    val plaintextByteCount: Long,
    val plaintextSha256Hex: String,
)

fun interface BackupArchiveRestorer<T> {
    /**
     * Invoked ONLY after the entire encrypted backup stream has completed authenticated decryption
     * through `StreamingAead.newDecryptingStream` without truncation or tag mismatch.
     */
    @Throws(IOException::class)
    fun applyVerifiedArchive(verifiedArchiveStream: InputStream, metadata: RestoredBackupMetadata): T
}

/**
 * Streaming end-to-end backup encryption, SHA-256 decrypt verification, and pre-verified restore engine.
 *
 * - Pipes backup archives through Tink `StreamingAead.newEncryptingStream` in 1 MiB (`1,048,576`-byte)
 *   buffers matching `AES256_GCM_HKDF_1MB` so multi-hundred-MB MMS archives never exceed fixed heap memory.
 * - Immediately verifies newly written backups by streaming `StreamingAead.newDecryptingStream` into a
 *   `SHA-256` digest and comparing against the encryption-pass plaintext digest.
 * - Authenticates 100% of ciphertext segments (including Tink's final end-of-stream tag) into an
 *   app-private staging file before invoking [BackupArchiveRestorer], guaranteeing truncated uploads
 *   or bit flips never write partial database rows.
 */
class StreamingBackupEngine(
    private val envelopeManager: DualSlotEnvelopeManager = DualSlotEnvelopeManager(),
    private val allowCloudBackup: Boolean = BuildConfig.ALLOW_CLOUD_BACKUP,
) {

    @Throws(IOException::class, GeneralSecurityException::class)
    fun createAndVerifyBackup(
        plaintextArchiveSource: InputStream,
        destinationStore: BackupArtifactStore,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        createdAtEpochMillis: Long = System.currentTimeMillis(),
        onPlaintextBytesEncrypted: ((Long) -> Unit)? = null,
    ): CompletedBackupSummary = createAndVerifyBackup(
        destinationStore = destinationStore,
        passphrase = passphrase,
        recoveryKey = recoveryKey,
        argon2Config = argon2Config,
        backupId = backupId,
        createdAtEpochMillis = createdAtEpochMillis,
        onPlaintextBytesEncrypted = onPlaintextBytesEncrypted,
    ) { plaintextSink ->
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        try {
            while (true) {
                val read = plaintextArchiveSource.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                plaintextSink.write(buffer, 0, read)
            }
        } finally {
            SecretMemory.zeroize(buffer)
        }
    }

    /**
     * Streams plaintext produced by [writePlaintext] directly through Tink `AES256_GCM_HKDF_1MB`
     * into [destinationStore] without buffering the archive in RAM, then performs mandatory
     * post-backup decrypt + SHA-256 checksum verification.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun createAndVerifyBackup(
        destinationStore: BackupArtifactStore,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        createdAtEpochMillis: Long = System.currentTimeMillis(),
        onPlaintextBytesEncrypted: ((Long) -> Unit)? = null,
        writePlaintext: (OutputStream) -> Unit,
    ): CompletedBackupSummary {
        enforceTransportPolicy(destinationStore)

        val createdEnvelope = envelopeManager.createEnvelope(
            passphrase = passphrase,
            recoveryKey = recoveryKey,
            argon2Config = argon2Config,
            backupId = backupId,
            createdAtEpochMillis = createdAtEpochMillis,
        )

        val expectedDigestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
        var plaintextBytesEncrypted = 0L

        destinationStore.openOutputStream().use { rawDestinationOut ->
            rawDestinationOut.write(createdEnvelope.header.rawHeaderBytes)
            val nonClosingOut = NonClosingOutputStream(rawDestinationOut)
            createdEnvelope.streamingAead
                .newEncryptingStream(nonClosingOut, createdEnvelope.associatedData)
                .use { encryptingStream ->
                    val digestingSink = object : OutputStream() {
                        override fun write(b: Int) {
                            val single = byteArrayOf(b.toByte())
                            write(single, 0, 1)
                        }

                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (len <= 0) return
                            expectedDigestCalculator.update(b, off, len)
                            encryptingStream.write(b, off, len)
                            plaintextBytesEncrypted += len.toLong()
                            onPlaintextBytesEncrypted?.invoke(plaintextBytesEncrypted)
                        }

                        override fun flush() {
                            encryptingStream.flush()
                        }
                    }
                    writePlaintext(digestingSink)
                    digestingSink.flush()
                }
            rawDestinationOut.flush()
        }

        val expectedPlaintextSha256 = expectedDigestCalculator.digest()

        // Mandatory post-backup decrypt + SHA-256 checksum verification pass.
        val verification = verifyBackup(
            sourceStore = destinationStore,
            credential = BackupUnlockCredential.Passphrase(passphrase),
        )
        if (verification.backupId != createdEnvelope.header.backupId) {
            throw GeneralSecurityException(
                "Post-backup verification failed: header backupId mismatch " +
                    "(expected ${createdEnvelope.header.backupId}, got ${verification.backupId})"
            )
        }
        if (verification.plaintextByteCount != plaintextBytesEncrypted) {
            throw GeneralSecurityException(
                "Post-backup verification failed: plaintext byte count mismatch " +
                    "(expected $plaintextBytesEncrypted, got ${verification.plaintextByteCount})"
            )
        }
        if (!SecretMemory.constantTimeEquals(expectedPlaintextSha256, verification.plaintextSha256)) {
            throw GeneralSecurityException(
                "Post-backup verification failed: decrypted SHA-256 digest does not match source archive"
            )
        }

        return CompletedBackupSummary(
            backupId = createdEnvelope.header.backupId,
            createdAtEpochMillis = createdEnvelope.header.createdAtEpochMillis,
            plaintextByteCount = plaintextBytesEncrypted,
            plaintextSha256Hex = verification.plaintextSha256Hex,
            headerLengthBytes = createdEnvelope.header.totalLengthBytes,
            slot1KdfAlgorithm = createdEnvelope.header.slot1KdfSpec.algorithm,
            slot1BackendUsed = createdEnvelope.slot1BackendUsed,
            storageKind = destinationStore.storageKind,
        )
    }

    /**
     * Decrypts [encryptedInputStream] through Tink `StreamingAead` and invokes [reader], draining
     * any unread trailing bytes so Tink authenticates the final EOF segment tag before returning.
     * Suitable for read-only manifest inspection (e.g., mark-and-sweep GC); MUST NOT be used for
     * database writes (use [restoreBackup] with staging verification for writes).
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun <T> readAuthenticatedStream(
        encryptedInputStream: InputStream,
        credential: BackupUnlockCredential,
        reader: (InputStream, BackupEnvelopeHeader) -> T,
    ): T {
        val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
        val opened = unlockEnvelope(header, credential)
        return opened.streamingAead
            .newDecryptingStream(encryptedInputStream, opened.associatedData)
            .use { decryptingStream ->
                val result = reader(decryptingStream, header)
                // Drain to EOF so Tink authenticates the final segment tag even if reader stopped early.
                val drainBuf = ByteArray(8192)
                try {
                    while (decryptingStream.read(drainBuf) >= 0) {
                        // discard
                    }
                } finally {
                    SecretMemory.zeroize(drainBuf)
                }
                result
            }
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyBackup(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
    ): BackupVerificationResult {
        enforceTransportPolicy(sourceStore)
        return sourceStore.openInputStream().use { cipherStream ->
            verifyBackupStream(cipherStream, credential)
        }
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyBackupStream(
        encryptedInputStream: InputStream,
        credential: BackupUnlockCredential,
    ): BackupVerificationResult {
        val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
        val opened = unlockEnvelope(header, credential)
        val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        var totalPlaintextBytes = 0L

        try {
            opened.streamingAead
                .newDecryptingStream(encryptedInputStream, opened.associatedData)
                .use { decryptingStream ->
                    while (true) {
                        val read = decryptingStream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        digestCalculator.update(buffer, 0, read)
                        totalPlaintextBytes += read
                    }
                }
        } finally {
            SecretMemory.zeroize(buffer)
        }

        val sha256 = digestCalculator.digest()
        return BackupVerificationResult(
            backupId = header.backupId,
            createdAtEpochMillis = header.createdAtEpochMillis,
            unlockedSlot = opened.unlockedSlot,
            plaintextByteCount = totalPlaintextBytes,
            plaintextSha256 = sha256,
            plaintextSha256Hex = sha256.toHexLower(),
        )
    }

    /**
     * Authenticates every 1 MiB segment and final EOF tag of [sourceStore] through `newDecryptingStream`
     * into an app-private temporary staging file inside [stagingDirectory] BEFORE calling [restorer].
     *
     * Any wrong passphrase/recovery key, header bit flip, ciphertext bit flip, or truncated stream
     * fails inside `newDecryptingStream` and wipes the staging file before [restorer] executes.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun <T> restoreBackup(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        expectedPlaintextSha256Hex: String? = null,
        restorer: BackupArchiveRestorer<T>,
    ): T {
        enforceTransportPolicy(sourceStore)
        stagingDirectory.mkdirs()
        val stagedFile = File(stagingDirectory, "verified-restore-${UUID.randomUUID()}.tmp")
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)

        try {
            val metadata = sourceStore.openInputStream().use { encryptedStream ->
                val header = BackupEnvelopeHeader.readFrom(encryptedStream)
                val opened = unlockEnvelope(header, credential)
                val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
                var plaintextBytes = 0L

                FileOutputStream(stagedFile).use { stagedOut ->
                    opened.streamingAead
                        .newDecryptingStream(encryptedStream, opened.associatedData)
                        .use { decryptingStream ->
                            while (true) {
                                val read = decryptingStream.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                digestCalculator.update(buffer, 0, read)
                                stagedOut.write(buffer, 0, read)
                                plaintextBytes += read
                            }
                        }
                    stagedOut.fd.sync()
                }

                val actualSha256Hex = digestCalculator.digest().toHexLower()
                if (expectedPlaintextSha256Hex != null &&
                    !SecretMemory.constantTimeEquals(
                        expectedPlaintextSha256Hex.lowercase().encodeToByteArray(),
                        actualSha256Hex.encodeToByteArray(),
                    )
                ) {
                    throw GeneralSecurityException(
                        "Restore verification failed: decrypted archive SHA-256 does not match expected checksum"
                    )
                }

                RestoredBackupMetadata(
                    backupId = header.backupId,
                    createdAtEpochMillis = header.createdAtEpochMillis,
                    unlockedSlot = opened.unlockedSlot,
                    plaintextByteCount = plaintextBytes,
                    plaintextSha256Hex = actualSha256Hex,
                )
            }

            return FileInputStream(stagedFile).use { verifiedInputStream ->
                restorer.applyVerifiedArchive(verifiedInputStream, metadata)
            }
        } finally {
            SecretMemory.zeroize(buffer)
            secureDeleteStagingFile(stagedFile)
        }
    }

    private fun unlockEnvelope(
        header: BackupEnvelopeHeader,
        credential: BackupUnlockCredential,
    ): OpenedBackupEnvelope = when (credential) {
        is BackupUnlockCredential.Passphrase ->
            envelopeManager.unwrapWithPassphrase(header, credential.chars)
        is BackupUnlockCredential.PrintableRecoveryKey ->
            envelopeManager.unwrapWithRecoveryKey(header, credential.recoveryKey)
    }

    private fun enforceTransportPolicy(store: BackupArtifactStore) {
        if (store.storageKind == BackupStorageKind.GOOGLE_DRIVE_APPDATA && !allowCloudBackup) {
            throw CloudBackupDisabledException(
                "Cloud backup to Google Drive appDataFolder is disabled in the offline build flavor"
            )
        }
    }

    private fun secureDeleteStagingFile(file: File) {
        if (!file.exists()) return
        try {
            val length = file.length()
            if (length > 0L) {
                val zeros = ByteArray(minOf(length, ZERO_WIPE_CHUNK_BYTES.toLong()).toInt())
                RandomAccessFile(file, "rws").use { raf ->
                    var remaining = length
                    while (remaining > 0L) {
                        val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, toWrite)
                        remaining -= toWrite
                    }
                }
            }
        } catch (_: IOException) {
            // Best-effort overwrite before unlink on flash filesystems (documented in SECURITY.md).
        } finally {
            file.delete()
        }
    }

    private class NonClosingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
        }

        override fun close() {
            out.flush()
        }
    }

    companion object {
        const val STREAM_BUFFER_SIZE_BYTES = 1_048_576 // 1 MiB matching AES256_GCM_HKDF_1MB
        private const val ZERO_WIPE_CHUNK_BYTES = 65_536
        private const val SHA256_ALGORITHM = "SHA-256"

        private val HEX_DIGITS = "0123456789abcdef".toCharArray()

        internal fun ByteArray.toHexLower(): String {
            val chars = CharArray(size * 2)
            for (i in indices) {
                val v = this[i].toInt() and 0xFF
                chars[i * 2] = HEX_DIGITS[v ushr 4]
                chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
            }
            return String(chars)
        }
    }
}
