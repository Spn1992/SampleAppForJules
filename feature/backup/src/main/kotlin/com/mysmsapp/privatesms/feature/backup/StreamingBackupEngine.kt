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
import com.mysmsapp.privatesms.core.security.KdfFallbackPolicy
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
import java.io.FilterInputStream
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
    val snapshotFileName: String? = null,
    val prunedSnapshotCount: Int = 0,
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
     * Invoked ONLY after Pass 1 has authenticated 100% of ciphertext segments and Tink's final
     * end-of-stream tag in RAM, and runs inside a reversible transaction during Pass 2.
     */
    @Throws(IOException::class)
    fun applyVerifiedArchive(verifiedArchiveStream: InputStream, metadata: RestoredBackupMetadata): T
}

/**
 * Reversible transaction boundary (e.g., Room `runInTransaction` + Telephony rollback) wrapping
 * Pass 2 of [StreamingBackupEngine.restoreBackup]. If Pass 2 detects a byte-count or SHA-256
 * mismatch caused by external ciphertext mutation, throwing aborts and rolls back all writes.
 */
interface RestoreTransactionRunner {
    fun <T> runInTransaction(block: () -> T): T

    companion object {
        val NO_OP: RestoreTransactionRunner = object : RestoreTransactionRunner {
            override fun <T> runInTransaction(block: () -> T): T = block()
        }
    }
}

/**
 * Streaming end-to-end backup encryption, transactional staged verification, versioned SAF
 * rotation, and zero-disk-plaintext restore engine.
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
        kdfFallbackPolicy: KdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
        keepLastN: Int = DEFAULT_KEEP_LAST_N,
        onPlaintextBytesEncrypted: ((Long) -> Unit)? = null,
    ): CompletedBackupSummary = createAndVerifyBackup(
        destinationStore = destinationStore,
        passphrase = passphrase,
        recoveryKey = recoveryKey,
        argon2Config = argon2Config,
        backupId = backupId,
        createdAtEpochMillis = createdAtEpochMillis,
        kdfFallbackPolicy = kdfFallbackPolicy,
        keepLastN = keepLastN,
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
     * into a staged destination, performs mandatory pre-commit decrypt + SHA-256 checksum
     * verification, and atomically commits (with post-commit URI verification when required).
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun createAndVerifyBackup(
        destinationStore: BackupArtifactStore,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        createdAtEpochMillis: Long = System.currentTimeMillis(),
        kdfFallbackPolicy: KdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
        keepLastN: Int = DEFAULT_KEEP_LAST_N,
        onPlaintextBytesEncrypted: ((Long) -> Unit)? = null,
        writePlaintext: (OutputStream) -> Unit,
    ): CompletedBackupSummary {
        val passphraseCopy = passphrase.copyOf()
        var stagedWrite: StagedBackupWrite? = null
        var committed = false
        val versionedStore = destinationStore as? VersionedBackupArtifactStore
        var versionedStageActive = false

        try {
            enforceTransportPolicy(destinationStore)

            val createdEnvelope = envelopeManager.createEnvelope(
                passphrase = passphraseCopy,
                recoveryKey = recoveryKey,
                argon2Config = argon2Config,
                backupId = backupId,
                createdAtEpochMillis = createdAtEpochMillis,
                kdfFallbackPolicy = kdfFallbackPolicy,
            )

            val expectedDigestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
            var plaintextBytesEncrypted = 0L

            if (versionedStore != null) {
                versionedStore.beginStagedBackup(
                    backupId = createdEnvelope.header.backupId,
                    createdAtEpochMillis = createdEnvelope.header.createdAtEpochMillis,
                )
                versionedStageActive = true

                versionedStore.openOutputStream().use { rawDestinationOut ->
                    rawDestinationOut.write(createdEnvelope.header.rawHeaderBytes)
                    val nonClosingOut = NonClosingOutputStream(rawDestinationOut)
                    val encryptingStream = createdEnvelope.streamingAead
                        .newEncryptingStream(nonClosingOut, createdEnvelope.associatedData)
                    var sourceCompletedCleanly = false
                    try {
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
                        sourceCompletedCleanly = true
                    } finally {
                        if (sourceCompletedCleanly) {
                            encryptingStream.close()
                        }
                    }
                    rawDestinationOut.flush()
                }

                val expectedPlaintextSha256 = expectedDigestCalculator.digest()

                val stagedVerification = versionedStore.openStagedInputStream().use { stagedStream ->
                    verifyBackupStreamInternal(
                        encryptedInputStream = stagedStream,
                        passphraseOverride = passphraseCopy,
                        recoveryKeyOverride = null,
                    )
                }
                assertVerificationMatches(
                    verification = stagedVerification,
                    expectedBackupId = createdEnvelope.header.backupId,
                    expectedPlaintextBytes = plaintextBytesEncrypted,
                    expectedPlaintextSha256 = expectedPlaintextSha256,
                )

                val committedSnapshot = versionedStore.commitStagedBackup()
                versionedStageActive = false
                committed = true

                val verification = versionedStore.openInputStream().use { committedStream ->
                    verifyBackupStreamInternal(
                        encryptedInputStream = committedStream,
                        passphraseOverride = passphraseCopy,
                        recoveryKeyOverride = null,
                    )
                }
                assertVerificationMatches(
                    verification = verification,
                    expectedBackupId = createdEnvelope.header.backupId,
                    expectedPlaintextBytes = plaintextBytesEncrypted,
                    expectedPlaintextSha256 = expectedPlaintextSha256,
                )

                val prunedCount = versionedStore.pruneSnapshots(keepLastN)
                return CompletedBackupSummary(
                    backupId = createdEnvelope.header.backupId,
                    createdAtEpochMillis = createdEnvelope.header.createdAtEpochMillis,
                    plaintextByteCount = plaintextBytesEncrypted,
                    plaintextSha256Hex = verification.plaintextSha256Hex,
                    headerLengthBytes = createdEnvelope.header.totalLengthBytes,
                    slot1KdfAlgorithm = createdEnvelope.header.slot1KdfSpec.algorithm,
                    slot1BackendUsed = createdEnvelope.slot1BackendUsed,
                    storageKind = destinationStore.storageKind,
                    snapshotFileName = committedSnapshot.displayName,
                    prunedSnapshotCount = prunedCount,
                )
            }

            val activeStage = destinationStore.beginStagedWrite()
            stagedWrite = activeStage

            activeStage.openStagedOutputStream().use { rawStagedOut ->
                rawStagedOut.write(createdEnvelope.header.rawHeaderBytes)
                val nonClosingOut = NonClosingOutputStream(rawStagedOut)
                val encryptingStream = createdEnvelope.streamingAead
                    .newEncryptingStream(nonClosingOut, createdEnvelope.associatedData)
                var sourceCompletedCleanly = false
                try {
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
                    sourceCompletedCleanly = true
                } finally {
                    // Seal Tink's final 0x01 segment tag ONLY when plaintextArchiveSource / writePlaintext
                    // completed cleanly without throwing IOException.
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
            assertVerificationMatches(
                verification = stagedVerification,
                expectedBackupId = createdEnvelope.header.backupId,
                expectedPlaintextBytes = plaintextBytesEncrypted,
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
                    assertVerificationMatches(
                        verification = committedVerification,
                        expectedBackupId = createdEnvelope.header.backupId,
                        expectedPlaintextBytes = plaintextBytesEncrypted,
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
            if (versionedStageActive && versionedStore != null) {
                runCatching { versionedStore.abortStagedBackup() }
            }
            throw t
        } finally {
            SecretMemory.zeroize(passphraseCopy)
            SecretMemory.zeroize(passphrase)
        }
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
        val passphraseCopy = (credential as? BackupUnlockCredential.Passphrase)?.chars?.copyOf()
        val recoveryKey = (credential as? BackupUnlockCredential.PrintableRecoveryKey)?.recoveryKey
        try {
            val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
            val opened = unlockEnvelopeWithCopiedSecret(
                header = header,
                passphraseCopy = passphraseCopy,
                recoveryKey = recoveryKey,
            )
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
        } finally {
            SecretMemory.zeroize(passphraseCopy)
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
     * Pre-verified zero-disk-plaintext streaming restore:
     * - When [transactionRunner] is provided or reading from [BackupStorageKind.GOOGLE_DRIVE_APPDATA],
     *   runs a two-pass `StreamingAead` restore (caching only encrypted ciphertext in
     *   `ciphertext-cache-*.tmp` for cloud stores) with Pass 2 running inside [transactionRunner]
     *   and verifying exact byte count and `SHA-256` against Pass 1.
     * - For local single-pass restores with [RestoreTransactionRunner.NO_OP], re-encrypts the
     *   authenticated stream on the fly under an ephemeral RAM-only `AES256_GCM_HKDF_1MB` key
     *   into `verified-restore-<uuid>.enc.tmp` inside [stagingDirectory] (`noBackupFilesDir`)
     *   and stream-decrypts into [restorer], zero-wiping the staging file in `finally`.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun <T> restoreBackup(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        stagingDirectory: File = requireNotNull(defaultStagingDirectory) {
            "stagingDirectory (noBackupFilesDir) must be provided when StreamingBackupEngine is not constructed with Context"
        },
        expectedPlaintextSha256Hex: String? = null,
        transactionRunner: RestoreTransactionRunner = RestoreTransactionRunner.NO_OP,
        restorer: BackupArchiveRestorer<T>,
    ): T {
        if (transactionRunner !== RestoreTransactionRunner.NO_OP ||
            sourceStore.storageKind == BackupStorageKind.GOOGLE_DRIVE_APPDATA
        ) {
            return restoreBackupTwoPass(
                sourceStore = sourceStore,
                credential = credential,
                stagingDirectory = stagingDirectory,
                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                transactionRunner = transactionRunner,
                restorer = restorer,
            )
        }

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

    private fun <T> restoreBackupTwoPass(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        expectedPlaintextSha256Hex: String?,
        transactionRunner: RestoreTransactionRunner,
        restorer: BackupArchiveRestorer<T>,
    ): T {
        val passphraseCopy = (credential as? BackupUnlockCredential.Passphrase)?.chars?.copyOf()
        val recoveryKey = (credential as? BackupUnlockCredential.PrintableRecoveryKey)?.recoveryKey
        var cloudCiphertextCache: File? = null
        try {
            enforceTransportPolicy(sourceStore)

            // For cloud stores, cache ONLY encrypted .psmsbak ciphertext bytes so Pass 1 and Pass 2
            // avoid double network downloads while never writing any decrypted plaintext to disk.
            if (sourceStore.storageKind == BackupStorageKind.GOOGLE_DRIVE_APPDATA) {
                stagingDirectory.mkdirs()
                val cacheFile = File(stagingDirectory, "$CIPHERTEXT_CACHE_PREFIX${UUID.randomUUID()}$TMP_SUFFIX")
                cloudCiphertextCache = cacheFile
                val copyBuffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
                try {
                    sourceStore.openInputStream().use { remoteCiphertext ->
                        FileOutputStream(cacheFile, false).use { cacheOut ->
                            FileDescriptorSyncHelper.truncateToZero(cacheOut.fd, cacheOut)
                            while (true) {
                                val read = remoteCiphertext.read(copyBuffer)
                                if (read < 0) break
                                if (read == 0) continue
                                cacheOut.write(copyBuffer, 0, read)
                            }
                            cacheOut.flush()
                            FileDescriptorSyncHelper.fsync(cacheOut.fd)
                        }
                    }
                } finally {
                    SecretMemory.zeroize(copyBuffer)
                }
            }

            val openCiphertextStream: () -> InputStream = {
                val cached = cloudCiphertextCache
                if (cached != null) FileInputStream(cached) else sourceStore.openInputStream()
            }

            // Pass 1: Authenticate every 1 MiB segment + final EOF tag + SHA-256 in RAM (zero plaintext on disk).
            val pass1Header: BackupEnvelopeHeader
            val pass1UnlockedSlot: UnlockSlot
            val pass1PlaintextBytes: Long
            val pass1Sha256: ByteArray
            val pass1Sha256Hex: String

            val pass1Buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
            try {
                openCiphertextStream().use { encryptedStream ->
                    pass1Header = BackupEnvelopeHeader.readFrom(encryptedStream)
                    val opened = unlockEnvelopeWithCopiedSecret(
                        header = pass1Header,
                        passphraseCopy = passphraseCopy,
                        recoveryKey = recoveryKey,
                    )
                    pass1UnlockedSlot = opened.unlockedSlot
                    val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
                    var plaintextBytes = 0L

                    opened.streamingAead
                        .newDecryptingStream(encryptedStream, opened.associatedData)
                        .use { decryptingStream ->
                            while (true) {
                                val read = decryptingStream.read(pass1Buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                digestCalculator.update(pass1Buffer, 0, read)
                                plaintextBytes += read
                            }
                        }

                    pass1PlaintextBytes = plaintextBytes
                    pass1Sha256 = digestCalculator.digest()
                    pass1Sha256Hex = pass1Sha256.toHexLower()
                }
            } finally {
                SecretMemory.zeroize(pass1Buffer)
            }

            if (expectedPlaintextSha256Hex != null &&
                !SecretMemory.constantTimeEquals(
                    expectedPlaintextSha256Hex.lowercase().encodeToByteArray(),
                    pass1Sha256Hex.encodeToByteArray(),
                )
            ) {
                throw GeneralSecurityException(
                    "Restore verification failed: decrypted archive SHA-256 does not match expected checksum"
                )
            }

            val metadata = RestoredBackupMetadata(
                backupId = pass1Header.backupId,
                createdAtEpochMillis = pass1Header.createdAtEpochMillis,
                unlockedSlot = pass1UnlockedSlot,
                plaintextByteCount = pass1PlaintextBytes,
                plaintextSha256Hex = pass1Sha256Hex,
            )

            // Pass 2: Re-open ciphertext, verify HMAC_SHA256_256BITTAG header commitment, and stream
            // directly into BackupArchiveRestorer inside a reversible transaction.
            return transactionRunner.runInTransaction {
                openCiphertextStream().use { pass2CiphertextStream ->
                    val pass2Header = BackupEnvelopeHeader.readFrom(pass2CiphertextStream)
                    if (!SecretMemory.constantTimeEquals(pass1Header.rawHeaderBytes, pass2Header.rawHeaderBytes)) {
                        throw GeneralSecurityException(
                            "Pass 2 restore aborted: backup envelope header mutated between Pass 1 and Pass 2"
                        )
                    }
                    val openedPass2 = unlockEnvelopeWithCopiedSecret(
                        header = pass2Header,
                        passphraseCopy = passphraseCopy,
                        recoveryKey = recoveryKey,
                    )
                    openedPass2.streamingAead
                        .newDecryptingStream(pass2CiphertextStream, openedPass2.associatedData)
                        .use { pass2DecryptingStream ->
                            val verifyingStream = Pass2VerifyingInputStream(
                                delegate = pass2DecryptingStream,
                                expectedPlaintextBytes = pass1PlaintextBytes,
                                expectedPlaintextSha256 = pass1Sha256,
                            )
                            val result = restorer.applyVerifiedArchive(verifyingStream, metadata)
                            verifyingStream.finishAndVerify()
                            result
                        }
                }
            }
        } finally {
            SecretMemory.zeroize(passphraseCopy)
            zeroizeCredential(credential)
            cloudCiphertextCache?.let(BackupStagingCleaner::secureZeroWipeAndDelete)
        }
    }

    private fun verifyBackupStreamInternal(
        encryptedInputStream: InputStream,
        passphraseOverride: CharArray?,
        recoveryKeyOverride: RecoveryKey?,
    ): BackupVerificationResult {
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        try {
            val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
            val opened = unlockEnvelopeWithCopiedSecret(
                header = header,
                passphraseCopy = passphraseOverride,
                recoveryKey = recoveryKeyOverride,
            )
            val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
            var totalPlaintextBytes = 0L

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

            val sha256 = digestCalculator.digest()
            return BackupVerificationResult(
                backupId = header.backupId,
                createdAtEpochMillis = header.createdAtEpochMillis,
                unlockedSlot = opened.unlockedSlot,
                plaintextByteCount = totalPlaintextBytes,
                plaintextSha256 = sha256,
                plaintextSha256Hex = sha256.toHexLower(),
            )
        } finally {
            SecretMemory.zeroize(buffer)
        }
    }

    private fun assertVerificationMatches(
        verification: BackupVerificationResult,
        expectedBackupId: UUID,
        expectedPlaintextBytes: Long,
        expectedPlaintextSha256: ByteArray,
        onMismatch: (() -> Unit)? = null,
    ) {
        if (verification.backupId != expectedBackupId) {
            onMismatch?.invoke()
            throw GeneralSecurityException(
                "Post-backup verification failed: header backupId mismatch " +
                    "(expected $expectedBackupId, got ${verification.backupId})"
            )
        }
        if (verification.plaintextByteCount != expectedPlaintextBytes) {
            onMismatch?.invoke()
            throw GeneralSecurityException(
                "Post-backup verification failed: plaintext byte count mismatch " +
                    "(expected $expectedPlaintextBytes, got ${verification.plaintextByteCount})"
            )
        }
        if (!SecretMemory.constantTimeEquals(expectedPlaintextSha256, verification.plaintextSha256)) {
            onMismatch?.invoke()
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

    private class Pass2VerifyingInputStream(
        delegate: InputStream,
        private val expectedPlaintextBytes: Long,
        private val expectedPlaintextSha256: ByteArray,
    ) : FilterInputStream(delegate) {
        private val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
        private var bytesRead: Long = 0L
        private var eofReached: Boolean = false
        private var verified: Boolean = false

        override fun read(): Int {
            val value = `in`.read()
            if (value < 0) {
                eofReached = true
                verifyAtEof()
                return -1
            }
            digestCalculator.update(value.toByte())
            bytesRead++
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = `in`.read(b, off, len)
            if (count < 0) {
                eofReached = true
                verifyAtEof()
                return -1
            }
            if (count > 0) {
                digestCalculator.update(b, off, count)
                bytesRead += count
            }
            return count
        }

        fun finishAndVerify() {
            if (!eofReached) {
                val drainBuffer = ByteArray(DRAIN_BUFFER_BYTES)
                try {
                    while (true) {
                        val read = read(drainBuffer, 0, drainBuffer.size)
                        if (read < 0) break
                    }
                } finally {
                    SecretMemory.zeroize(drainBuffer)
                }
            }
            verifyAtEof()
        }

        private fun verifyAtEof() {
            if (verified) return
            verified = true
            if (bytesRead != expectedPlaintextBytes) {
                throw GeneralSecurityException(
                    "Pass 2 restore aborted: plaintext byte count mismatch " +
                        "(expected $expectedPlaintextBytes, got $bytesRead)"
                )
            }
            val actualDigest = digestCalculator.digest()
            if (!SecretMemory.constantTimeEquals(expectedPlaintextSha256, actualDigest)) {
                throw GeneralSecurityException(
                    "Pass 2 restore aborted: plaintext SHA-256 mismatch due to ciphertext mutation"
                )
            }
        }

        companion object {
            private const val DRAIN_BUFFER_BYTES = 65_536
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
        const val DEFAULT_KEEP_LAST_N = 3
        const val LEGACY_VERIFIED_RESTORE_PREFIX = "verified-restore-"
        const val CIPHERTEXT_CACHE_PREFIX = "ciphertext-cache-"
        const val TMP_SUFFIX = ".tmp"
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
