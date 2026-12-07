package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.DerivedSlot1Kek
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.OpenedBackupEnvelope
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.TinkInitializer
import com.mysmsapp.privatesms.core.security.UnlockSlot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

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
 * Streaming end-to-end backup encryption, transactional staged verification, and ephemeral-encrypted
 * pre-verified restore engine.
 *
 * - Pipes backup archives through Tink `StreamingAead.newEncryptingStream` in 1 MiB (`1,048,576`-byte)
 *   buffers matching `AES256_GCM_HKDF_1MB` into a staged write handle, closing `newEncryptingStream`
 *   only when `plaintextArchiveSource` reaches clean EOF so source `IOException` never seals a valid
 *   `0x01` final segment tag.
 * - Verifies newly staged backups via `StreamingAead.newDecryptingStream` + `SHA-256` before atomic
 *   commit/rename, and re-verifies SAF/cloud destinations post-commit.
 * - Re-encrypts authenticated restore streams on the fly under an ephemeral in-memory-only
 *   `AES256_GCM_HKDF_1MB` `StreamingAead` key into `noBackupFilesDir/verified-restore-<uuid>.enc.tmp`
 *   and stream-decrypts into [BackupArchiveRestorer] so process death (`SIGKILL`) never strands
 *   plaintext SMS, OTP, or vault bytes on disk.
 */
@Singleton
class StreamingBackupEngine(
    private val envelopeManager: DualSlotEnvelopeManager = DualSlotEnvelopeManager(),
    private val allowCloudBackup: Boolean = BuildConfig.ALLOW_CLOUD_BACKUP,
    private val defaultStagingDirectory: File? = null,
) {

    @Inject
    constructor(
        envelopeManager: DualSlotEnvelopeManager,
        transportPolicy: BackupTransportPolicy,
        @AllowCloudBackup allowCloudBackup: Boolean,
        @ApplicationContext context: Context,
    ) : this(
        envelopeManager = envelopeManager,
        allowCloudBackup = allowCloudBackup && transportPolicy.supportsGoogleDriveAppDataBackup,
        defaultStagingDirectory = context.noBackupFilesDir,
    )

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
    ): CompletedBackupSummary {
        val passphraseCopy = passphrase.copyOf()
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        var stagedWrite: StagedBackupWrite? = null
        var committed = false

        try {
            enforceTransportPolicy(destinationStore)

            val createdEnvelope = envelopeManager.createEnvelope(
                passphrase = passphraseCopy,
                recoveryKey = recoveryKey,
                argon2Config = argon2Config,
                backupId = backupId,
                createdAtEpochMillis = createdAtEpochMillis,
            )

            val expectedDigestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
            var plaintextBytesEncrypted = 0L

            val activeStage = destinationStore.beginStagedWrite()
            stagedWrite = activeStage

            activeStage.openStagedOutputStream().use { rawStagedOut ->
                rawStagedOut.write(createdEnvelope.header.rawHeaderBytes)
                val nonClosingOut = NonClosingOutputStream(rawStagedOut)
                val encryptingStream = createdEnvelope.streamingAead
                    .newEncryptingStream(nonClosingOut, createdEnvelope.associatedData)
                var sourceCompletedCleanly = false
                try {
                    while (true) {
                        val read = plaintextArchiveSource.read(buffer)
                        if (read < 0) {
                            sourceCompletedCleanly = true
                            break
                        }
                        if (read == 0) continue
                        expectedDigestCalculator.update(buffer, 0, read)
                        encryptingStream.write(buffer, 0, read)
                        plaintextBytesEncrypted += read
                        onPlaintextBytesEncrypted?.invoke(plaintextBytesEncrypted)
                    }
                } finally {
                    // Seal Tink's final 0x01 segment tag ONLY when plaintextArchiveSource reached
                    // clean EOF without throwing IOException.
                    if (sourceCompletedCleanly) {
                        encryptingStream.close()
                    }
                }
                rawStagedOut.flush()
            }

            val expectedPlaintextSha256 = expectedDigestCalculator.digest()

            // Step 1: Mandatory pre-commit decrypt + SHA-256 checksum verification on staged bytes
            // BEFORE replacing any existing destination .psmsbak archive.
            val stagedVerification = activeStage.openStagedInputStream().use { stagedIn ->
                verifyBackupStreamInternal(
                    encryptedInputStream = stagedIn,
                    passphraseOverride = passphraseCopy,
                    recoveryKeyOverride = null,
                )
            }
            assertVerificationMatchesExpected(
                verification = stagedVerification,
                expectedBackupId = createdEnvelope.header.backupId,
                expectedPlaintextByteCount = plaintextBytesEncrypted,
                expectedPlaintextSha256 = expectedPlaintextSha256,
            )

            // Step 2: Commit staged archive (and re-verify final URI when crossing SAF/cloud boundary).
            val postCommitVerifier: (() -> Unit)? = if (activeStage.requiresPostCommitVerification) {
                {
                    val committedVerification = destinationStore.openInputStream().use { committedIn ->
                        verifyBackupStreamInternal(
                            encryptedInputStream = committedIn,
                            passphraseOverride = passphraseCopy,
                            recoveryKeyOverride = null,
                        )
                    }
                    assertVerificationMatchesExpected(
                        verification = committedVerification,
                        expectedBackupId = createdEnvelope.header.backupId,
                        expectedPlaintextByteCount = plaintextBytesEncrypted,
                        expectedPlaintextSha256 = expectedPlaintextSha256,
                    )
                }
            } else {
                null
            }

            destinationStore.commitStagedWrite(activeStage, postCommitVerifier)
            committed = true

            return CompletedBackupSummary(
                backupId = createdEnvelope.header.backupId,
                createdAtEpochMillis = createdEnvelope.header.createdAtEpochMillis,
                plaintextByteCount = plaintextBytesEncrypted,
                plaintextSha256Hex = stagedVerification.plaintextSha256Hex,
                headerLengthBytes = createdEnvelope.header.totalLengthBytes,
                slot1KdfAlgorithm = createdEnvelope.header.slot1KdfSpec.algorithm,
                slot1BackendUsed = createdEnvelope.slot1BackendUsed,
                storageKind = destinationStore.storageKind,
            )
        } catch (t: Throwable) {
            if (!committed && stagedWrite != null) {
                runCatching { destinationStore.abortStagedWrite(stagedWrite) }
            }
            throw t
        } finally {
            SecretMemory.zeroize(buffer)
            SecretMemory.zeroize(passphraseCopy)
            SecretMemory.zeroize(passphrase)
        }
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyBackup(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
    ): BackupVerificationResult {
        try {
            enforceTransportPolicy(sourceStore)
            return sourceStore.openInputStream().use { cipherStream ->
                verifyBackupStream(cipherStream, credential)
            }
        } finally {
            zeroizeCredential(credential)
        }
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyBackupStream(
        encryptedInputStream: InputStream,
        credential: BackupUnlockCredential,
    ): BackupVerificationResult {
        val passphraseCopy = (credential as? BackupUnlockCredential.Passphrase)?.chars?.copyOf()
        val recoveryKey = (credential as? BackupUnlockCredential.PrintableRecoveryKey)?.recoveryKey
        try {
            return verifyBackupStreamInternal(
                encryptedInputStream = encryptedInputStream,
                passphraseOverride = passphraseCopy,
                recoveryKeyOverride = recoveryKey,
            )
        } finally {
            SecretMemory.zeroize(passphraseCopy)
            zeroizeCredential(credential)
        }
    }

    /**
     * Authenticates every 1 MiB segment and final EOF tag of [sourceStore] through `newDecryptingStream`,
     * re-encrypting on the fly under an ephemeral in-memory `AES256_GCM_HKDF_1MB` `StreamingAead` key
     * into `verified-restore-<uuid>.enc.tmp` inside [stagingDirectory] (`noBackupFilesDir`) BEFORE
     * stream-decrypting into [restorer].
     *
     * Any wrong passphrase/recovery key, header bit flip, ciphertext bit flip, or truncated stream
     * fails inside `newDecryptingStream` and wipes the staging file before [restorer] executes;
     * `SIGKILL` mid-restore leaves only unreadable ciphertext whose RAM-only key has vanished.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun <T> restoreBackup(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        stagingDirectory: File = requireNotNull(defaultStagingDirectory) {
            "stagingDirectory (noBackupFilesDir) must be provided when StreamingBackupEngine is not constructed with Context"
        },
        expectedPlaintextSha256Hex: String? = null,
        restorer: BackupArchiveRestorer<T>,
    ): T {
        val passphraseCopy = (credential as? BackupUnlockCredential.Passphrase)?.chars?.copyOf()
        val recoveryKey = (credential as? BackupUnlockCredential.PrintableRecoveryKey)?.recoveryKey
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        var ephemeralAad: ByteArray? = null
        var stagedFile: File? = null

        try {
            enforceTransportPolicy(sourceStore)
            TinkInitializer.ensureRegistered()
            if (!stagingDirectory.exists() && !stagingDirectory.mkdirs() && !stagingDirectory.exists()) {
                throw IOException("Unable to create restore staging directory '${stagingDirectory.path}'")
            }

            val candidateStagedFile = File(
                stagingDirectory,
                "${BackupStagingCleaner.VERIFIED_RESTORE_PREFIX}${UUID.randomUUID()}.enc.tmp",
            )
            stagedFile = candidateStagedFile

            // Ephemeral in-memory-only AES256_GCM_HKDF_1MB StreamingAead key (never persisted or wrapped).
            val ephemeralKeysetHandle = KeysetHandle.newBuilder()
                .addEntry(
                    KeysetHandle.generateEntryFromParameters(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB)
                        .withRandomId()
                        .makePrimary()
                )
                .build()
            val ephemeralStreamingAead = ephemeralKeysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )

            val metadata = sourceStore.openInputStream().use { encryptedStream ->
                val header = BackupEnvelopeHeader.readFrom(encryptedStream)
                val opened = unlockEnvelopeWithCopiedSecret(
                    header = header,
                    passphraseCopy = passphraseCopy,
                    recoveryKey = recoveryKey,
                )
                val aad = buildEphemeralRestoreAssociatedData(header.backupId)
                ephemeralAad = aad

                val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
                var plaintextBytes = 0L

                FileOutputStream(candidateStagedFile).use { stagedOut ->
                    val nonClosingStagedOut = NonClosingOutputStream(stagedOut)
                    val ephemeralEncryptingOut = ephemeralStreamingAead.newEncryptingStream(
                        nonClosingStagedOut,
                        aad,
                    )
                    var sourceAuthenticatedCleanly = false
                    try {
                        opened.streamingAead
                            .newDecryptingStream(encryptedStream, opened.associatedData)
                            .use { decryptingStream ->
                                while (true) {
                                    val read = decryptingStream.read(buffer)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    digestCalculator.update(buffer, 0, read)
                                    ephemeralEncryptingOut.write(buffer, 0, read)
                                    plaintextBytes += read
                                }
                            }
                        sourceAuthenticatedCleanly = true
                    } finally {
                        if (sourceAuthenticatedCleanly) {
                            ephemeralEncryptingOut.close()
                        }
                    }
                    stagedOut.flush()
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

            // Zeroize the 1 MiB staging buffer before handing off to restorer to keep peak heap minimal.
            SecretMemory.zeroize(buffer)

            val activeAad = requireNotNull(ephemeralAad)
            return FileInputStream(candidateStagedFile).use { encryptedStagedIn ->
                ephemeralStreamingAead.newDecryptingStream(encryptedStagedIn, activeAad)
                    .use { verifiedPlaintextStream ->
                        restorer.applyVerifiedArchive(verifiedPlaintextStream, metadata)
                    }
            }
        } finally {
            SecretMemory.zeroize(buffer)
            SecretMemory.zeroize(ephemeralAad)
            SecretMemory.zeroize(passphraseCopy)
            zeroizeCredential(credential)
            stagedFile?.let(BackupStagingCleaner::secureZeroWipeAndDelete)
        }
    }

    private fun verifyBackupStreamInternal(
        encryptedInputStream: InputStream,
        passphraseOverride: CharArray?,
        recoveryKeyOverride: RecoveryKey?,
    ): BackupVerificationResult {
        val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
        val opened = unlockEnvelopeWithCopiedSecret(
            header = header,
            passphraseCopy = passphraseOverride,
            recoveryKey = recoveryKeyOverride,
        )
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

    private fun assertVerificationMatchesExpected(
        verification: BackupVerificationResult,
        expectedBackupId: UUID,
        expectedPlaintextByteCount: Long,
        expectedPlaintextSha256: ByteArray,
    ) {
        if (verification.backupId != expectedBackupId) {
            throw GeneralSecurityException(
                "Post-backup verification failed: header backupId mismatch " +
                    "(expected $expectedBackupId, got ${verification.backupId})"
            )
        }
        if (verification.plaintextByteCount != expectedPlaintextByteCount) {
            throw GeneralSecurityException(
                "Post-backup verification failed: plaintext byte count mismatch " +
                    "(expected $expectedPlaintextByteCount, got ${verification.plaintextByteCount})"
            )
        }
        if (!SecretMemory.constantTimeEquals(expectedPlaintextSha256, verification.plaintextSha256)) {
            throw GeneralSecurityException(
                "Post-backup verification failed: decrypted SHA-256 digest does not match source archive"
            )
        }
    }

    private fun unlockEnvelopeWithCopiedSecret(
        header: BackupEnvelopeHeader,
        passphraseCopy: CharArray?,
        recoveryKey: RecoveryKey?,
    ): OpenedBackupEnvelope = when {
        passphraseCopy != null -> envelopeManager.unwrapWithPassphrase(header, passphraseCopy)
        recoveryKey != null -> envelopeManager.unwrapWithRecoveryKey(header, recoveryKey)
        else -> throw GeneralSecurityException("Missing unlock credential")
    }

    private fun zeroizeCredential(credential: BackupUnlockCredential) {
        if (credential is BackupUnlockCredential.Passphrase) {
            SecretMemory.zeroize(credential.chars)
        }
    }

    private fun buildEphemeralRestoreAssociatedData(backupId: UUID): ByteArray {
        val randomNonce = ByteArray(16).also { EPHEMERAL_SECURE_RANDOM.nextBytes(it) }
        return try {
            ByteBuffer.allocate(EPHEMERAL_RESTORE_AAD_DOMAIN.size + 16 + randomNonce.size)
                .order(ByteOrder.BIG_ENDIAN)
                .put(EPHEMERAL_RESTORE_AAD_DOMAIN)
                .putLong(backupId.mostSignificantBits)
                .putLong(backupId.leastSignificantBits)
                .put(randomNonce)
                .array()
        } finally {
            SecretMemory.zeroize(randomNonce)
        }
    }

    private fun enforceTransportPolicy(store: BackupArtifactStore) {
        if (store.storageKind == BackupStorageKind.GOOGLE_DRIVE_APPDATA && !allowCloudBackup) {
            throw CloudBackupDisabledException(
                "Cloud backup to Google Drive appDataFolder is disabled in the offline build flavor"
            )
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
        private const val SHA256_ALGORITHM = "SHA-256"
        private val EPHEMERAL_SECURE_RANDOM = SecureRandom()
        private val EPHEMERAL_RESTORE_AAD_DOMAIN =
            "PSMSBK01-EPHEMERAL-RESTORE-V1".toByteArray(StandardCharsets.US_ASCII)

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
