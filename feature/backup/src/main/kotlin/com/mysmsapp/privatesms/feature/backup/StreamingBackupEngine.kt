package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.CreatedBackupEnvelopeSession
import com.mysmsapp.privatesms.core.security.DerivedSlot1Kek
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.KdfFallbackPolicy
import com.mysmsapp.privatesms.core.security.OpenedBackupEnvelope
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.UnlockSlot
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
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

/**
 * Short-lived [Closeable] session holding the authenticated Pass 1 scan result and unlocked
 * [OpenedBackupEnvelope] so Pass 2 can resume directly without re-running Argon2id.
 */
class PreparedStreamingRestore<S>
    @Suppress("LongParameterList")
    internal constructor(
        val scanResult: S,
        val metadata: RestoredBackupMetadata,
        private val expectedHeader: BackupEnvelopeHeader,
        private val openedEnvelope: OpenedBackupEnvelope,
        private val expectedPlaintextBytes: Long,
        private val expectedPlaintextSha256: ByteArray,
        private val sourceStore: BackupArtifactStore,
        private val cloudCiphertextCache: File?,
        private val engine: StreamingBackupEngine,
    ) : Closeable {
        @Volatile
        private var closed: Boolean = false

        @Throws(IOException::class, GeneralSecurityException::class)
        suspend fun <T> executePass2Suspend(
            transactionRunner: SuspendRestoreTransactionRunner = SuspendRestoreTransactionRunner.NO_OP,
            restorer: suspend (InputStream, RestoredBackupMetadata) -> T,
        ): T {
            check(!closed) { "PreparedStreamingRestore session has already been closed" }
            val openCiphertextStream: suspend () -> InputStream = {
                val cached = cloudCiphertextCache
                if (cached != null) FileInputStream(cached) else sourceStore.openInputStreamSuspend()
            }
            return engine.executePreparedPass2Suspend(
                openCiphertextStream = openCiphertextStream,
                expectedHeader = expectedHeader,
                openedEnvelope = openedEnvelope,
                expectedPlaintextBytes = expectedPlaintextBytes,
                expectedPlaintextSha256 = expectedPlaintextSha256,
                metadata = metadata,
                transactionRunner = transactionRunner,
                restorer = restorer,
            )
        }

        override fun close() {
            if (closed) return
            closed = true
            cloudCiphertextCache?.let { cacheFile ->
                if (cacheFile.exists()) {
                    cacheFile.delete()
                }
            }
        }
    }

fun interface BackupArchiveRestorer<T> {
    /**
     * Invoked ONLY after Pass 1 has authenticated 100% of ciphertext segments and Tink's final
     * end-of-stream tag in RAM, and runs inside a reversible transaction during Pass 2.
     */
    @Throws(IOException::class)
    fun applyVerifiedArchive(
        verifiedArchiveStream: InputStream,
        metadata: RestoredBackupMetadata,
    ): T
}

/**
 * Reversible transaction boundary (e.g., Room `runInTransaction` + Telephony rollback) wrapping
 * Pass 2 of [StreamingBackupEngine.restoreBackup]. If Pass 2 detects a byte-count or SHA-256
 * mismatch caused by external ciphertext mutation, throwing aborts and rolls back all writes.
 */
interface RestoreTransactionRunner {
    fun <T> runInTransaction(block: () -> T): T

    companion object {
        val NO_OP: RestoreTransactionRunner =
            object : RestoreTransactionRunner {
                override fun <T> runInTransaction(block: () -> T): T = block()
            }
    }
}

/**
 * Coroutine-friendly reversible transaction boundary (e.g., Room `withTransaction`) wrapping Pass 2
 * of [PreparedStreamingRestore.executePass2Suspend]. Any midway I/O error, cancellation, or
 * ciphertext tamper detected before or during `finishAndVerify()` aborts and rolls back all writes.
 */
interface SuspendRestoreTransactionRunner {
    suspend fun <T> runInTransaction(block: suspend () -> T): T

    companion object {
        val NO_OP: SuspendRestoreTransactionRunner =
            object : SuspendRestoreTransactionRunner {
                override suspend fun <T> runInTransaction(block: suspend () -> T): T = block()
            }
    }
}

/**
 * Streaming end-to-end backup encryption, SHA-256 decrypt verification, and zero-disk-plaintext
 * two-pass streaming restore engine.
 *
 * - Pipes backup archives through Tink `StreamingAead.newEncryptingStream` in 1 MiB (`1,048,576`-byte)
 *   buffers matching `AES256_GCM_HKDF_1MB` so multi-hundred-MB MMS archives never exceed 256 MiB heap.
 * - Guards `newEncryptingStream` so source `IOException` deletes staged `.tmp` files without sealing
 *   a final AEAD tag.
 * - Zeroizes caller `passphrase` and [BackupUnlockCredential.Passphrase] buffers in `finally`.
 * - Restores via two-pass `StreamingAead` reads directly over ciphertext (zero plaintext files on disk),
 *   caching only encrypted `.psmsbak` cloud bytes when reading from Google Drive.
 */
@Singleton
class StreamingBackupEngine(
    private val envelopeManager: DualSlotEnvelopeManager = DualSlotEnvelopeManager(),
    private val allowCloudBackup: Boolean = BuildConfig.ALLOW_CLOUD_BACKUP,
) {
    @Inject
    constructor(envelopeManager: DualSlotEnvelopeManager) : this(
        envelopeManager = envelopeManager,
        allowCloudBackup = BuildConfig.ALLOW_CLOUD_BACKUP,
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
    ): CompletedBackupSummary =
        createAndVerifyBackup(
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
     * into [destinationStore] without buffering the archive in RAM, then performs mandatory
     * post-backup decrypt + SHA-256 checksum verification.
     */
    @Suppress("UnusedParameter")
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
        try {
            enforceTransportPolicy(destinationStore)

            envelopeManager
                .createEnvelopeSession(
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = argon2Config,
                    backupId = backupId,
                    createdAtEpochMillis = createdAtEpochMillis,
                    kdfFallbackPolicy = kdfFallbackPolicy,
                ).use { envelopeSession ->
                    val createdEnvelope = envelopeSession.envelope

                    val expectedDigestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
                    var plaintextBytesEncrypted = 0L

                    destinationStore.openOutputStream().use { rawDestinationOut ->
                        rawDestinationOut.write(createdEnvelope.header.rawHeaderBytes)
                        val nonClosingOut = NonClosingOutputStream(rawDestinationOut)
                        val encryptingStream =
                            createdEnvelope.streamingAead
                                .newEncryptingStream(nonClosingOut, createdEnvelope.associatedData)

                        // Guard newEncryptingStream: only call encryptingStream.close() (which seals
                        // Tink's final AEAD EOF tag) if writePlaintext completes normally.
                        val digestingSink =
                            DigestingEncryptingOutputStream(
                                encryptingStream = encryptingStream,
                                digestCalculator = expectedDigestCalculator,
                                onPlaintextBytesEncrypted = onPlaintextBytesEncrypted,
                            )
                        writePlaintext(digestingSink)
                        digestingSink.flush()
                        plaintextBytesEncrypted = digestingSink.plaintextBytesEncrypted
                        encryptingStream.close()
                        rawDestinationOut.flush()
                    }

                    val expectedPlaintextSha256 = expectedDigestCalculator.digest()

                    // Mandatory post-backup decrypt + SHA-256 verification.
                    val verification = verifyBackupWithSession(destinationStore, envelopeSession)
                    assertVerificationMatches(
                        verification = verification,
                        expectedBackupId = createdEnvelope.header.backupId,
                        expectedPlaintextBytes = plaintextBytesEncrypted,
                        expectedPlaintextSha256 = expectedPlaintextSha256,
                    )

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
        } finally {
            SecretMemory.zeroize(passphrase)
        }
    }

    /**
     * Suspending counterpart to [createAndVerifyBackup] allowing callers to stream plaintext
     * records from suspending/Flow data sources without nested `runBlocking` bridges.
     */
    @Suppress("UnusedParameter", "LongParameterList")
    @Throws(IOException::class, GeneralSecurityException::class)
    suspend fun createAndVerifyBackupSuspend(
        destinationStore: BackupArtifactStore,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        createdAtEpochMillis: Long = System.currentTimeMillis(),
        kdfFallbackPolicy: KdfFallbackPolicy = KdfFallbackPolicy.STRICT_ARGON2ID,
        keepLastN: Int = DEFAULT_KEEP_LAST_N,
        onPlaintextBytesEncrypted: ((Long) -> Unit)? = null,
        writePlaintext: suspend (OutputStream) -> Unit,
    ): CompletedBackupSummary {
        try {
            enforceTransportPolicy(destinationStore)

            envelopeManager
                .createEnvelopeSession(
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = argon2Config,
                    backupId = backupId,
                    createdAtEpochMillis = createdAtEpochMillis,
                    kdfFallbackPolicy = kdfFallbackPolicy,
                ).use { envelopeSession ->
                    val createdEnvelope = envelopeSession.envelope

                    val expectedDigestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
                    var plaintextBytesEncrypted = 0L

                    destinationStore.openOutputStream().use { rawDestinationOut ->
                        rawDestinationOut.write(createdEnvelope.header.rawHeaderBytes)
                        val nonClosingOut = NonClosingOutputStream(rawDestinationOut)
                        val encryptingStream =
                            createdEnvelope.streamingAead
                                .newEncryptingStream(nonClosingOut, createdEnvelope.associatedData)

                        val digestingSink =
                            DigestingEncryptingOutputStream(
                                encryptingStream = encryptingStream,
                                digestCalculator = expectedDigestCalculator,
                                onPlaintextBytesEncrypted = onPlaintextBytesEncrypted,
                            )
                        writePlaintext(digestingSink)
                        digestingSink.flush()
                        plaintextBytesEncrypted = digestingSink.plaintextBytesEncrypted
                        encryptingStream.close()
                        rawDestinationOut.flush()
                    }

                    val expectedPlaintextSha256 = expectedDigestCalculator.digest()

                    val verification = verifyBackupWithSession(destinationStore, envelopeSession)
                    assertVerificationMatches(
                        verification = verification,
                        expectedBackupId = createdEnvelope.header.backupId,
                        expectedPlaintextBytes = plaintextBytesEncrypted,
                        expectedPlaintextSha256 = expectedPlaintextSha256,
                    )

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
        } finally {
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

    /**
     * Zero-disk-plaintext two-pass streaming restore:
     *
     * - **Pass 1**: Reads directly from ciphertext (caching ONLY encrypted `.psmsbak` bytes in
     *   `ciphertext-cache-*.tmp` for cloud stores; zero temporary files for local SAF), verifies
     *   every 1 MiB segment and final EOF tag through `StreamingAead.newDecryptingStream`, and
     *   computes the expected `SHA-256` digest and plaintext byte count strictly in RAM.
     * - **Pass 2**: Re-opens the ciphertext stream, verifies header equality and `HMAC_SHA256_256BITTAG`
     *   via [DualSlotEnvelopeManager], streams decrypted bytes directly into [restorer] inside
     *   [transactionRunner], and verifies exact byte count and `SHA-256` match before the
     *   transaction commits.
     * - Zeroizes [BackupUnlockCredential.Passphrase] buffers in `finally`.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun <T> restoreBackup(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        expectedPlaintextSha256Hex: String? = null,
        transactionRunner: RestoreTransactionRunner = RestoreTransactionRunner.NO_OP,
        restorer: BackupArchiveRestorer<T>,
    ): T {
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
            val pass1Opened: OpenedBackupEnvelope
            val pass1PlaintextBytes: Long
            val pass1Sha256: ByteArray
            val pass1Sha256Hex: String

            val pass1Buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
            try {
                openCiphertextStream().use { encryptedStream ->
                    pass1Header = BackupEnvelopeHeader.readFrom(encryptedStream)
                    pass1Opened = unlockEnvelope(pass1Header, credential)
                    zeroizeCredentialIfPassphrase(credential)
                    val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
                    var plaintextBytes = 0L

                    pass1Opened.streamingAead
                        .newDecryptingStream(encryptedStream, pass1Opened.associatedData)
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
                    "Restore verification failed: decrypted archive SHA-256 does not match expected checksum",
                )
            }

            val metadata =
                RestoredBackupMetadata(
                    backupId = pass1Header.backupId,
                    createdAtEpochMillis = pass1Header.createdAtEpochMillis,
                    unlockedSlot = pass1Opened.unlockedSlot,
                    plaintextByteCount = pass1PlaintextBytes,
                    plaintextSha256Hex = pass1Sha256Hex,
                )

            // Pass 2: Re-open ciphertext, confirm constant-time header byte equality, reuse the unlocked
            // Pass 1 envelope, and stream directly into BackupArchiveRestorer inside a reversible transaction.
            return transactionRunner.runInTransaction {
                openCiphertextStream().use { pass2CiphertextStream ->
                    val pass2Header = BackupEnvelopeHeader.readFrom(pass2CiphertextStream)
                    if (!SecretMemory.constantTimeEquals(pass1Header.rawHeaderBytes, pass2Header.rawHeaderBytes)) {
                        throw GeneralSecurityException(
                            "Pass 2 restore aborted: backup envelope header mutated between Pass 1 and Pass 2",
                        )
                    }
                    pass1Opened.streamingAead
                        .newDecryptingStream(pass2CiphertextStream, pass1Opened.associatedData)
                        .use { pass2DecryptingStream ->
                            val verifyingStream =
                                Pass2VerifyingInputStream(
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
            zeroizeCredentialIfPassphrase(credential)
            cloudCiphertextCache?.let { cacheFile ->
                if (cacheFile.exists()) {
                    cacheFile.delete()
                }
            }
        }
    }

    /**
     * Executes Pass 1 of a two-phase streaming restore: unlocks the envelope once, streams decrypted
     * plaintext into read-only [pass1Scanner] while computing SHA-256 and byte count, and drains to
     * EOF so Tink authenticates every segment and the final EOF tag before returning.
     *
     * If Tink EOF authentication or [expectedPlaintextSha256Hex] fails, all scan state is discarded
     * and any cloud ciphertext cache is deleted. Callers MUST close the returned
     * [PreparedStreamingRestore] after Pass 2 completes or on cancellation.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    suspend fun <S> beginRestorePass1Suspend(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        expectedPlaintextSha256Hex: String? = null,
        pass1Scanner: suspend (InputStream, BackupEnvelopeHeader) -> S,
    ): PreparedStreamingRestore<S> {
        var cloudCiphertextCache: File? = null
        try {
            enforceTransportPolicy(sourceStore)
            cloudCiphertextCache = stageCloudCiphertextIfNeededSuspend(sourceStore, stagingDirectory)
            val openCiphertextStream: suspend () -> InputStream = {
                val cached = cloudCiphertextCache
                if (cached != null) FileInputStream(cached) else sourceStore.openInputStreamSuspend()
            }
            return runPreparedPass1Scan(
                sourceStore = sourceStore,
                cloudCiphertextCache = cloudCiphertextCache,
                openCiphertextStream = openCiphertextStream,
                credential = credential,
                expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                pass1Scanner = pass1Scanner,
            )
        } catch (t: Throwable) {
            deleteFileIfExists(cloudCiphertextCache)
            throw t
        } finally {
            zeroizeCredentialIfPassphrase(credential)
        }
    }

    @Suppress("LongParameterList")
    private suspend fun <S> runPreparedPass1Scan(
        sourceStore: BackupArtifactStore,
        cloudCiphertextCache: File?,
        openCiphertextStream: suspend () -> InputStream,
        credential: BackupUnlockCredential,
        expectedPlaintextSha256Hex: String?,
        pass1Scanner: suspend (InputStream, BackupEnvelopeHeader) -> S,
    ): PreparedStreamingRestore<S> {
        val header: BackupEnvelopeHeader
        val opened: OpenedBackupEnvelope
        val scanResult: S
        val plaintextBytes: Long
        val sha256Bytes: ByteArray
        val sha256Hex: String

        openCiphertextStream().use { encryptedStream ->
            header = BackupEnvelopeHeader.readFrom(encryptedStream)
            opened = unlockEnvelope(header, credential)
            zeroizeCredentialIfPassphrase(credential)

            opened.streamingAead
                .newDecryptingStream(encryptedStream, opened.associatedData)
                .use { decryptingStream ->
                    val digestingStream = Pass1DigestingInputStream(decryptingStream)
                    scanResult = pass1Scanner(digestingStream, header)
                    digestingStream.drainToEof()
                    plaintextBytes = digestingStream.bytesRead
                    sha256Bytes = digestingStream.digest()
                    sha256Hex = sha256Bytes.toHexLower()
                }
        }

        validateExpectedSha256(expectedPlaintextSha256Hex, sha256Hex)

        val metadata =
            RestoredBackupMetadata(
                backupId = header.backupId,
                createdAtEpochMillis = header.createdAtEpochMillis,
                unlockedSlot = opened.unlockedSlot,
                plaintextByteCount = plaintextBytes,
                plaintextSha256Hex = sha256Hex,
            )
        return PreparedStreamingRestore(
            scanResult = scanResult,
            metadata = metadata,
            expectedHeader = header,
            openedEnvelope = opened,
            expectedPlaintextBytes = plaintextBytes,
            expectedPlaintextSha256 = sha256Bytes,
            sourceStore = sourceStore,
            cloudCiphertextCache = cloudCiphertextCache,
            engine = this,
        )
    }

    private fun validateExpectedSha256(
        expectedPlaintextSha256Hex: String?,
        actualSha256Hex: String,
    ) {
        if (expectedPlaintextSha256Hex != null &&
            !SecretMemory.constantTimeEquals(
                expectedPlaintextSha256Hex.lowercase().encodeToByteArray(),
                actualSha256Hex.encodeToByteArray(),
            )
        ) {
            throw GeneralSecurityException(
                "Restore verification failed: decrypted archive SHA-256 does not match expected checksum",
            )
        }
    }

    private fun deleteFileIfExists(file: File?) {
        if (file != null && file.exists()) {
            file.delete()
        }
    }

    @Suppress("LongParameterList")
    internal suspend fun <T> executePreparedPass2Suspend(
        openCiphertextStream: suspend () -> InputStream,
        expectedHeader: BackupEnvelopeHeader,
        openedEnvelope: OpenedBackupEnvelope,
        expectedPlaintextBytes: Long,
        expectedPlaintextSha256: ByteArray,
        metadata: RestoredBackupMetadata,
        transactionRunner: SuspendRestoreTransactionRunner = SuspendRestoreTransactionRunner.NO_OP,
        restorer: suspend (InputStream, RestoredBackupMetadata) -> T,
    ): T =
        openCiphertextStream().use { pass2CiphertextStream ->
            val pass2Header = BackupEnvelopeHeader.readFrom(pass2CiphertextStream)
            if (!SecretMemory.constantTimeEquals(expectedHeader.rawHeaderBytes, pass2Header.rawHeaderBytes)) {
                throw GeneralSecurityException(
                    "Pass 2 restore aborted: backup envelope header mutated between Pass 1 and Pass 2",
                )
            }
            openedEnvelope.streamingAead
                .newDecryptingStream(pass2CiphertextStream, openedEnvelope.associatedData)
                .use { pass2DecryptingStream ->
                    val verifyingStream =
                        Pass2VerifyingInputStream(
                            delegate = pass2DecryptingStream,
                            expectedPlaintextBytes = expectedPlaintextBytes,
                            expectedPlaintextSha256 = expectedPlaintextSha256,
                        )
                    transactionRunner.runInTransaction {
                        val result = restorer(verifyingStream, metadata)
                        verifyingStream.finishAndVerify()
                        result
                    }
                }
        }

    private suspend fun stageCloudCiphertextIfNeededSuspend(
        sourceStore: BackupArtifactStore,
        stagingDirectory: File,
    ): File? {
        if (sourceStore.storageKind != BackupStorageKind.GOOGLE_DRIVE_APPDATA) return null
        stagingDirectory.mkdirs()
        val cacheFile = File(stagingDirectory, "$CIPHERTEXT_CACHE_PREFIX${UUID.randomUUID()}$TMP_SUFFIX")
        val copyBuffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        try {
            sourceStore.openInputStreamSuspend().use { remoteCiphertext ->
                FileOutputStream(cacheFile, false).use { cacheOut ->
                    FileDescriptorSyncHelper.truncateToZero(cacheOut.fd, cacheOut)
                    copyStreamWithBuffer(remoteCiphertext, cacheOut, copyBuffer)
                    cacheOut.flush()
                    FileDescriptorSyncHelper.fsync(cacheOut.fd)
                }
            }
            return cacheFile
        } catch (t: Throwable) {
            if (cacheFile.exists()) {
                cacheFile.delete()
            }
            throw t
        } finally {
            SecretMemory.zeroize(copyBuffer)
        }
    }

    private fun copyStreamWithBuffer(
        input: InputStream,
        output: OutputStream,
        buffer: ByteArray,
    ) {
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
        }
    }

    /**
     * Authenticates and streams an existing `PSMSBK01` archive through 1 MiB buffers
     * ([STREAM_BUFFER_SIZE_BYTES]), computing its plaintext SHA-256 digest without writing any
     * plaintext bytes to disk. Always zeroizes passphrase credentials in `finally`.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyArchiveStream(
        encryptedInputStream: InputStream,
        credential: BackupUnlockCredential,
    ): BackupVerificationResult =
        try {
            val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
            val opened = unlockEnvelope(header, credential)
            verifyDecryptedStream(encryptedInputStream, header, opened)
        } finally {
            zeroizeCredentialIfPassphrase(credential)
        }

    /**
     * Authenticates and streams an existing `PSMSBK01` archive in a single pass through
     * [Pass1DigestingInputStream], invoking [reader] on the decrypted plaintext stream, draining
     * any remaining bytes to EOF so Tink authenticates the final segment tag, and returning both
     * the [BackupVerificationResult] and the reader output. Always zeroizes passphrase credentials
     * in `finally`.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun <T> verifyArchiveStream(
        encryptedInputStream: InputStream,
        credential: BackupUnlockCredential,
        reader: (InputStream) -> T,
    ): Pair<BackupVerificationResult, T> =
        try {
            val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
            val opened = unlockEnvelope(header, credential)
            zeroizeCredentialIfPassphrase(credential)
            verifyDecryptedStreamWithReader(encryptedInputStream, header, opened, reader)
        } finally {
            zeroizeCredentialIfPassphrase(credential)
        }

    private fun <T> verifyDecryptedStreamWithReader(
        encryptedInputStream: InputStream,
        header: BackupEnvelopeHeader,
        opened: OpenedBackupEnvelope,
        reader: (InputStream) -> T,
    ): Pair<BackupVerificationResult, T> =
        opened.streamingAead
            .newDecryptingStream(encryptedInputStream, opened.associatedData)
            .use { decryptingStream ->
                val digestingStream = Pass1DigestingInputStream(decryptingStream)
                val readerOutput = reader(digestingStream)
                digestingStream.drainToEof()
                val sha256 = digestingStream.digest()
                val verification =
                    BackupVerificationResult(
                        backupId = header.backupId,
                        createdAtEpochMillis = header.createdAtEpochMillis,
                        unlockedSlot = opened.unlockedSlot,
                        plaintextByteCount = digestingStream.bytesRead,
                        plaintextSha256 = sha256,
                        plaintextSha256Hex = sha256.toHexLower(),
                    )
                verification to readerOutput
            }

    private fun verifyBackupWithSession(
        sourceStore: BackupArtifactStore,
        envelopeSession: CreatedBackupEnvelopeSession,
    ): BackupVerificationResult {
        enforceTransportPolicy(sourceStore)
        return sourceStore.openInputStream().use { cipherStream ->
            verifyBackupStreamWithSession(cipherStream, envelopeSession)
        }
    }

    private fun verifyBackupStreamWithSession(
        encryptedInputStream: InputStream,
        envelopeSession: CreatedBackupEnvelopeSession,
    ): BackupVerificationResult {
        val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
        val opened = envelopeSession.unwrapForVerification(header)
        return verifyDecryptedStream(encryptedInputStream, header, opened)
    }

    private fun verifyDecryptedStream(
        encryptedInputStream: InputStream,
        header: BackupEnvelopeHeader,
        opened: OpenedBackupEnvelope,
    ): BackupVerificationResult {
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        try {
            val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
            val totalPlaintextBytes =
                opened.streamingAead
                    .newDecryptingStream(encryptedInputStream, opened.associatedData)
                    .use { decryptingStream ->
                        drainAndDigest(decryptingStream, buffer, digestCalculator)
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

    private fun drainAndDigest(
        stream: InputStream,
        buffer: ByteArray,
        digest: MessageDigest,
    ): Long {
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            digest.update(buffer, 0, read)
            total += read
        }
        return total
    }

    private fun assertVerificationMatches(
        verification: BackupVerificationResult,
        expectedBackupId: UUID,
        expectedPlaintextBytes: Long,
        expectedPlaintextSha256: ByteArray,
    ) {
        if (verification.backupId != expectedBackupId) {
            throw GeneralSecurityException(
                "Post-backup verification failed: header backupId mismatch " +
                    "(expected $expectedBackupId, got ${verification.backupId})",
            )
        }
        if (verification.plaintextByteCount != expectedPlaintextBytes) {
            throw GeneralSecurityException(
                "Post-backup verification failed: plaintext byte count mismatch " +
                    "(expected $expectedPlaintextBytes, got ${verification.plaintextByteCount})",
            )
        }
        if (!SecretMemory.constantTimeEquals(expectedPlaintextSha256, verification.plaintextSha256)) {
            throw GeneralSecurityException(
                "Post-backup verification failed: decrypted SHA-256 digest does not match source archive",
            )
        }
    }

    private fun unlockEnvelope(
        header: BackupEnvelopeHeader,
        credential: BackupUnlockCredential,
    ): OpenedBackupEnvelope =
        when (credential) {
            is BackupUnlockCredential.Passphrase ->
                envelopeManager.unwrapWithPassphrase(header, credential.chars)
            is BackupUnlockCredential.PrintableRecoveryKey ->
                envelopeManager.unwrapWithRecoveryKey(header, credential.recoveryKey)
        }

    private fun zeroizeCredentialIfPassphrase(credential: BackupUnlockCredential) {
        if (credential is BackupUnlockCredential.Passphrase) {
            credential.zeroize()
        }
    }

    private fun enforceTransportPolicy(store: BackupArtifactStore) {
        if (store.storageKind == BackupStorageKind.GOOGLE_DRIVE_APPDATA && !allowCloudBackup) {
            throw CloudBackupDisabledException(
                "Cloud backup to Google Drive appDataFolder is disabled in the offline build flavor",
            )
        }
    }

    private class Pass1DigestingInputStream(
        delegate: InputStream,
    ) : FilterInputStream(delegate) {
        private val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
        var bytesRead: Long = 0L
            private set
        private var eofReached: Boolean = false

        override fun read(): Int {
            val value = `in`.read()
            if (value < 0) {
                eofReached = true
                return -1
            }
            digestCalculator.update(value.toByte())
            bytesRead++
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            val count = `in`.read(b, off, len)
            if (count < 0) {
                eofReached = true
                return -1
            }
            if (count > 0) {
                digestCalculator.update(b, off, count)
                bytesRead += count
            }
            return count
        }

        fun drainToEof() {
            if (eofReached) return
            val drainBuffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
            try {
                while (true) {
                    val read = read(drainBuffer, 0, drainBuffer.size)
                    if (read < 0) break
                }
            } finally {
                SecretMemory.zeroize(drainBuffer)
            }
        }

        fun digest(): ByteArray = digestCalculator.digest()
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

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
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
                        "(expected $expectedPlaintextBytes, got $bytesRead)",
                )
            }
            val actualDigest = digestCalculator.digest()
            if (!SecretMemory.constantTimeEquals(expectedPlaintextSha256, actualDigest)) {
                throw GeneralSecurityException(
                    "Pass 2 restore aborted: plaintext SHA-256 mismatch due to ciphertext mutation",
                )
            }
        }

        companion object {
            private const val DRAIN_BUFFER_BYTES = 65_536
        }
    }

    private class DigestingEncryptingOutputStream(
        private val encryptingStream: OutputStream,
        private val digestCalculator: MessageDigest,
        private val onPlaintextBytesEncrypted: ((Long) -> Unit)?,
    ) : OutputStream() {
        var plaintextBytesEncrypted: Long = 0L
            private set

        override fun write(b: Int) {
            val single = byteArrayOf(b.toByte())
            write(single, 0, 1)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            if (len <= 0) return
            digestCalculator.update(b, off, len)
            encryptingStream.write(b, off, len)
            plaintextBytesEncrypted += len.toLong()
            onPlaintextBytesEncrypted?.invoke(plaintextBytesEncrypted)
        }

        override fun flush() {
            encryptingStream.flush()
        }
    }

    private class NonClosingOutputStream(
        out: OutputStream,
    ) : FilterOutputStream(out) {
        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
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
