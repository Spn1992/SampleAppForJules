package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupEnvelopeHeader
import com.mysmsapp.privatesms.core.security.DerivedSlot1Kek
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import com.mysmsapp.privatesms.core.security.KdfFallbackPolicy
import com.mysmsapp.privatesms.core.security.OpenedBackupEnvelope
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.Slot1KdfAlgorithm
import com.mysmsapp.privatesms.core.security.UnlockSlot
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
 * Streaming end-to-end backup encryption, SHA-256 decrypt verification, and zero-disk-plaintext
 * two-pass streaming restore engine.
 *
 * - Pipes backup archives through Tink `StreamingAead.newEncryptingStream` in 1 MiB (`1,048,576`-byte)
 *   buffers matching `AES256_GCM_HKDF_1MB` so multi-hundred-MB MMS archives never exceed 256 MiB heap.
 * - Guards `newEncryptingStream` so source `IOException` deletes staged `.tmp` files without sealing
 *   a final AEAD tag.
 * - For [VersionedBackupArtifactStore], verifies staged `.tmp`, renames `.tmp` -> `.psmsbak`, verifies
 *   the renamed snapshot, and prunes older snapshots beyond `keepLastN` only after verification passes.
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

            val createdEnvelope =
                envelopeManager.createEnvelope(
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    argon2Config = argon2Config,
                    backupId = backupId,
                    createdAtEpochMillis = createdAtEpochMillis,
                    kdfFallbackPolicy = kdfFallbackPolicy,
                )

            val versionedStore = destinationStore as? VersionedBackupArtifactStore
            versionedStore?.beginStagedBackup(
                backupId = createdEnvelope.header.backupId,
                createdAtEpochMillis = createdEnvelope.header.createdAtEpochMillis,
            )

            val expectedDigestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
            var plaintextBytesEncrypted = 0L
            var stagedWriteSucceeded = false

            try {
                destinationStore.openOutputStream().use { rawDestinationOut ->
                    rawDestinationOut.write(createdEnvelope.header.rawHeaderBytes)
                    val nonClosingOut = NonClosingOutputStream(rawDestinationOut)
                    val encryptingStream =
                        createdEnvelope.streamingAead
                            .newEncryptingStream(nonClosingOut, createdEnvelope.associatedData)

                    // Guard newEncryptingStream: only call encryptingStream.close() (which seals
                    // Tink's final AEAD EOF tag) if writePlaintext completes normally.
                    val digestingSink =
                        object : OutputStream() {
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
                    encryptingStream.close()
                    rawDestinationOut.flush()
                    stagedWriteSucceeded = true
                }
            } catch (t: Throwable) {
                versionedStore?.abortStagedBackup()
                throw t
            } finally {
                if (!stagedWriteSucceeded) {
                    versionedStore?.abortStagedBackup()
                }
            }

            val expectedPlaintextSha256 = expectedDigestCalculator.digest()

            val verification: BackupVerificationResult
            var snapshotFileName: String? = null
            var prunedCount = 0

            if (versionedStore != null) {
                // Step 1: Verify the staged .tmp snapshot before renaming.
                val stagedVerification =
                    try {
                        versionedStore.openStagedInputStream().use { stagedStream ->
                            verifyBackupStreamInternal(
                                encryptedInputStream = stagedStream,
                                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                                zeroizeCredential = true,
                            )
                        }
                    } catch (t: Throwable) {
                        versionedStore.abortStagedBackup()
                        throw t
                    }
                assertVerificationMatches(
                    verification = stagedVerification,
                    expectedBackupId = createdEnvelope.header.backupId,
                    expectedPlaintextBytes = plaintextBytesEncrypted,
                    expectedPlaintextSha256 = expectedPlaintextSha256,
                    onMismatch = { versionedStore.abortStagedBackup() },
                )

                // Step 2: Rename .tmp -> .psmsbak after staged verification passes.
                val committedSnapshot =
                    try {
                        versionedStore.commitStagedBackup()
                    } catch (t: Throwable) {
                        versionedStore.abortStagedBackup()
                        throw t
                    }
                snapshotFileName = committedSnapshot.displayName

                // Step 3: Verify the newly renamed .psmsbak snapshot before pruning older snapshots.
                verification =
                    verifyBackupInternal(
                        sourceStore = versionedStore,
                        credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                        zeroizeCredential = true,
                    )
                assertVerificationMatches(
                    verification = verification,
                    expectedBackupId = createdEnvelope.header.backupId,
                    expectedPlaintextBytes = plaintextBytesEncrypted,
                    expectedPlaintextSha256 = expectedPlaintextSha256,
                )

                // Step 4: Prune excess older .psmsbak snapshots only after verification passes.
                prunedCount = versionedStore.pruneSnapshots(keepLastN)
            } else {
                // Single-URI SAF or Google Drive store: mandatory post-backup decrypt + SHA-256 verification.
                verification =
                    verifyBackupInternal(
                        sourceStore = destinationStore,
                        credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                        zeroizeCredential = true,
                    )
                assertVerificationMatches(
                    verification = verification,
                    expectedBackupId = createdEnvelope.header.backupId,
                    expectedPlaintextBytes = plaintextBytesEncrypted,
                    expectedPlaintextSha256 = expectedPlaintextSha256,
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
                snapshotFileName = snapshotFileName,
                prunedSnapshotCount = prunedCount,
            )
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

    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyBackup(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
    ): BackupVerificationResult =
        verifyBackupInternal(
            sourceStore = sourceStore,
            credential = credential,
            zeroizeCredential = true,
        )

    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyBackupStream(
        encryptedInputStream: InputStream,
        credential: BackupUnlockCredential,
    ): BackupVerificationResult =
        verifyBackupStreamInternal(
            encryptedInputStream = encryptedInputStream,
            credential = credential,
            zeroizeCredential = true,
        )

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
            val pass1UnlockedSlot: UnlockSlot
            val pass1PlaintextBytes: Long
            val pass1Sha256: ByteArray
            val pass1Sha256Hex: String

            val pass1Buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
            try {
                openCiphertextStream().use { encryptedStream ->
                    pass1Header = BackupEnvelopeHeader.readFrom(encryptedStream)
                    val opened = unlockEnvelope(pass1Header, credential)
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
                    "Restore verification failed: decrypted archive SHA-256 does not match expected checksum",
                )
            }

            val metadata =
                RestoredBackupMetadata(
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
                            "Pass 2 restore aborted: backup envelope header mutated between Pass 1 and Pass 2",
                        )
                    }
                    val openedPass2 = unlockEnvelope(pass2Header, credential)
                    openedPass2.streamingAead
                        .newDecryptingStream(pass2CiphertextStream, openedPass2.associatedData)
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
     * Suspending variant of [restoreBackup] allowing Pass 2 restorers to invoke suspending
     * database and Telephony operations directly without `runBlocking`.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    suspend fun <T> restoreBackupSuspend(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        stagingDirectory: File,
        expectedPlaintextSha256Hex: String? = null,
        restorer: suspend (InputStream, RestoredBackupMetadata) -> T,
    ): T {
        var cloudCiphertextCache: File? = null
        try {
            enforceTransportPolicy(sourceStore)
            cloudCiphertextCache = stageCloudCiphertextIfNeeded(sourceStore, stagingDirectory)

            val openCiphertextStream: () -> InputStream = {
                val cached = cloudCiphertextCache
                if (cached != null) FileInputStream(cached) else sourceStore.openInputStream()
            }

            val pass1 =
                runPass1RestoreScan(
                    openCiphertextStream = openCiphertextStream,
                    credential = credential,
                    expectedPlaintextSha256Hex = expectedPlaintextSha256Hex,
                )
            return runPass2RestoreSuspend(
                openCiphertextStream = openCiphertextStream,
                credential = credential,
                pass1 = pass1,
                restorer = restorer,
            )
        } finally {
            zeroizeCredentialIfPassphrase(credential)
            cloudCiphertextCache?.let { cacheFile ->
                if (cacheFile.exists()) {
                    cacheFile.delete()
                }
            }
        }
    }

    private data class Pass1RestoreScan(
        val header: BackupEnvelopeHeader,
        val plaintextBytes: Long,
        val sha256Bytes: ByteArray,
        val metadata: RestoredBackupMetadata,
    )

    private fun stageCloudCiphertextIfNeeded(
        sourceStore: BackupArtifactStore,
        stagingDirectory: File,
    ): File? {
        if (sourceStore.storageKind != BackupStorageKind.GOOGLE_DRIVE_APPDATA) return null
        stagingDirectory.mkdirs()
        val cacheFile = File(stagingDirectory, "$CIPHERTEXT_CACHE_PREFIX${UUID.randomUUID()}$TMP_SUFFIX")
        val copyBuffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        try {
            sourceStore.openInputStream().use { remoteCiphertext ->
                FileOutputStream(cacheFile, false).use { cacheOut ->
                    FileDescriptorSyncHelper.truncateToZero(cacheOut.fd, cacheOut)
                    copyStreamWithBuffer(remoteCiphertext, cacheOut, copyBuffer)
                    cacheOut.flush()
                    FileDescriptorSyncHelper.fsync(cacheOut.fd)
                }
            }
        } catch (t: Throwable) {
            if (cacheFile.exists()) cacheFile.delete()
            throw t
        } finally {
            SecretMemory.zeroize(copyBuffer)
        }
        return cacheFile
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

    private fun runPass1RestoreScan(
        openCiphertextStream: () -> InputStream,
        credential: BackupUnlockCredential,
        expectedPlaintextSha256Hex: String?,
    ): Pass1RestoreScan {
        val pass1Buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        val header: BackupEnvelopeHeader
        val unlockedSlot: UnlockSlot
        val plaintextBytes: Long
        val sha256Bytes: ByteArray
        val sha256Hex: String

        try {
            openCiphertextStream().use { encryptedStream ->
                header = BackupEnvelopeHeader.readFrom(encryptedStream)
                val opened = unlockEnvelope(header, credential)
                unlockedSlot = opened.unlockedSlot
                val digestCalculator = MessageDigest.getInstance(SHA256_ALGORITHM)
                plaintextBytes =
                    digestDecryptedStream(
                        decryptingStream =
                            opened.streamingAead.newDecryptingStream(
                                encryptedStream,
                                opened.associatedData,
                            ),
                        buffer = pass1Buffer,
                        digest = digestCalculator,
                    )
                sha256Bytes = digestCalculator.digest()
                sha256Hex = sha256Bytes.toHexLower()
            }
        } finally {
            SecretMemory.zeroize(pass1Buffer)
        }

        if (expectedPlaintextSha256Hex != null &&
            !SecretMemory.constantTimeEquals(
                expectedPlaintextSha256Hex.lowercase().encodeToByteArray(),
                sha256Hex.encodeToByteArray(),
            )
        ) {
            throw GeneralSecurityException(
                "Restore verification failed: decrypted archive SHA-256 does not match expected checksum",
            )
        }

        val metadata =
            RestoredBackupMetadata(
                backupId = header.backupId,
                createdAtEpochMillis = header.createdAtEpochMillis,
                unlockedSlot = unlockedSlot,
                plaintextByteCount = plaintextBytes,
                plaintextSha256Hex = sha256Hex,
            )
        return Pass1RestoreScan(header, plaintextBytes, sha256Bytes, metadata)
    }

    private fun digestDecryptedStream(
        decryptingStream: InputStream,
        buffer: ByteArray,
        digest: MessageDigest,
    ): Long =
        decryptingStream.use { stream ->
            var totalBytes = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                totalBytes += read
            }
            totalBytes
        }

    private suspend fun <T> runPass2RestoreSuspend(
        openCiphertextStream: () -> InputStream,
        credential: BackupUnlockCredential,
        pass1: Pass1RestoreScan,
        restorer: suspend (InputStream, RestoredBackupMetadata) -> T,
    ): T =
        openCiphertextStream().use { pass2CiphertextStream ->
            val pass2Header = BackupEnvelopeHeader.readFrom(pass2CiphertextStream)
            if (!SecretMemory.constantTimeEquals(pass1.header.rawHeaderBytes, pass2Header.rawHeaderBytes)) {
                throw GeneralSecurityException(
                    "Pass 2 restore aborted: backup envelope header mutated between Pass 1 and Pass 2",
                )
            }
            val openedPass2 = unlockEnvelope(pass2Header, credential)
            openedPass2.streamingAead
                .newDecryptingStream(pass2CiphertextStream, openedPass2.associatedData)
                .use { pass2DecryptingStream ->
                    val verifyingStream =
                        Pass2VerifyingInputStream(
                            delegate = pass2DecryptingStream,
                            expectedPlaintextBytes = pass1.plaintextBytes,
                            expectedPlaintextSha256 = pass1.sha256Bytes,
                        )
                    val result = restorer(verifyingStream, pass1.metadata)
                    verifyingStream.finishAndVerify()
                    result
                }
        }

    private fun verifyBackupInternal(
        sourceStore: BackupArtifactStore,
        credential: BackupUnlockCredential,
        zeroizeCredential: Boolean,
    ): BackupVerificationResult {
        try {
            enforceTransportPolicy(sourceStore)
            return sourceStore.openInputStream().use { cipherStream ->
                verifyBackupStreamInternal(cipherStream, credential, zeroizeCredential = false)
            }
        } finally {
            if (zeroizeCredential) {
                zeroizeCredentialIfPassphrase(credential)
            }
        }
    }

    private fun verifyBackupStreamInternal(
        encryptedInputStream: InputStream,
        credential: BackupUnlockCredential,
        zeroizeCredential: Boolean,
    ): BackupVerificationResult {
        val buffer = ByteArray(STREAM_BUFFER_SIZE_BYTES)
        try {
            val header = BackupEnvelopeHeader.readFrom(encryptedInputStream)
            val opened = unlockEnvelope(header, credential)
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
            if (zeroizeCredential) {
                zeroizeCredentialIfPassphrase(credential)
            }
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
                    "(expected $expectedBackupId, got ${verification.backupId})",
            )
        }
        if (verification.plaintextByteCount != expectedPlaintextBytes) {
            onMismatch?.invoke()
            throw GeneralSecurityException(
                "Post-backup verification failed: plaintext byte count mismatch " +
                    "(expected $expectedPlaintextBytes, got ${verification.plaintextByteCount})",
            )
        }
        if (!SecretMemory.constantTimeEquals(expectedPlaintextSha256, verification.plaintextSha256)) {
            onMismatch?.invoke()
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
