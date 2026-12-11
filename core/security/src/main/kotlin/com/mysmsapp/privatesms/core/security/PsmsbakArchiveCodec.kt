package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.Mac
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.mac.HmacKey
import com.google.crypto.tink.mac.PredefinedMacParameters
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.subtle.AesGcmJce
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.util.SecretBytes
import com.mysmsapp.privatesms.core.model.BackupPayload
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.DigestInputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import java.util.UUID

@Serializable
enum class KdfAlgorithm {
    ARGON2ID,
    PBKDF2_HMAC_SHA256,
}

@Serializable
data class KdfSpec(
    val algorithm: KdfAlgorithm = KdfAlgorithm.ARGON2ID,
    val argon2MemoryKiB: Int = DEFAULT_ARGON2_MEMORY_KIB,
    val argon2Iterations: Int = DEFAULT_ARGON2_ITERATIONS,
    val argon2Parallelism: Int = DEFAULT_ARGON2_PARALLELISM,
    val pbkdf2Iterations: Int = MIN_PBKDF2_ITERATIONS,
) {
    init {
        when (algorithm) {
            KdfAlgorithm.ARGON2ID -> {
                require(argon2MemoryKiB >= MIN_ARGON2_MEMORY_KIB) {
                    "Argon2id memoryKiB must be at least $MIN_ARGON2_MEMORY_KIB KiB"
                }
                require(argon2Iterations >= MIN_ARGON2_ITERATIONS) {
                    "Argon2id iterations must be at least $MIN_ARGON2_ITERATIONS"
                }
                require(argon2Parallelism >= 1) {
                    "Argon2id parallelism must be >= 1"
                }
            }
            KdfAlgorithm.PBKDF2_HMAC_SHA256 -> {
                require(pbkdf2Iterations >= MIN_PBKDF2_ITERATIONS) {
                    "PBKDF2-HMAC-SHA256 requires at least $MIN_PBKDF2_ITERATIONS iterations"
                }
            }
        }
    }

    internal fun toSlot1KdfSpec(): Slot1KdfSpec = when (algorithm) {
        KdfAlgorithm.ARGON2ID -> Slot1KdfSpec(
            algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
            memoryKiB = argon2MemoryKiB,
            iterations = argon2Iterations,
            parallelism = argon2Parallelism,
        )
        KdfAlgorithm.PBKDF2_HMAC_SHA256 -> Slot1KdfSpec(
            algorithm = Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256,
            memoryKiB = 0,
            iterations = pbkdf2Iterations,
            parallelism = 1,
        )
    }

    companion object {
        const val SALT_BYTES = 16
        const val KEY_BYTES = 32
        const val MIN_ARGON2_MEMORY_KIB = 19_456
        const val DEFAULT_ARGON2_MEMORY_KIB = 65_536
        const val MIN_ARGON2_ITERATIONS = 2
        const val DEFAULT_ARGON2_ITERATIONS = 3
        const val DEFAULT_ARGON2_PARALLELISM = 2
        const val MIN_PBKDF2_ITERATIONS = 600_000
    }
}

@Serializable
data class PsmsbakHeader(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val cipherAlgorithm: String = CIPHER_TINK_AES_256_GCM,
    val backupId: String? = null,
    val createdAtEpochMs: Long,
    val kdfSpec: KdfSpec,
    val passphraseSaltBase64: String,
    val wrappedDekPassphraseBase64: String = "",
    val recoveryKdfAlgorithm: String? = null,
    val recoverySaltBase64: String? = null,
    val wrappedDekRecoveryBase64: String? = null,
    val headerMacBase64: String? = null,
    val payloadSha256Hex: String = "",
    val messageCount: Int = 0,
    val hybridAlgorithm: String? = null,
    val hybridBundleId: String? = null,
    val wrappedDekHybridBase64: String? = null,
    val wrappedPrivateKeyPassphraseBase64: String? = null,
    val wrappedPrivateKeyRecoveryBase64: String? = null,
) {
    companion object {
        const val LEGACY_FORMAT_VERSION = 1
        const val FORMAT_VERSION_V1 = LEGACY_FORMAT_VERSION
        const val CURRENT_FORMAT_VERSION = 1
        const val FORMAT_VERSION_V2 = 2
        const val CIPHER_TINK_AES_256_GCM = "TINK_AES_256_GCM"
        const val CIPHER_TINK_AES256_GCM_HKDF_1MB = "TINK_AES256_GCM_HKDF_1MB"
        const val RECOVERY_KDF_HKDF_SHA256 = "HKDF-SHA256"
    }
}

sealed interface BackupUnlockCredential {
    class Passphrase(val value: CharArray) : BackupUnlockCredential
    class RecoveryKey(val formattedKey: String) : BackupUnlockCredential
}

data class VerifiedArchiveResult(
    val header: PsmsbakHeader,
    val payload: BackupPayload,
)

data class StructuralVerificationResult(
    val header: PsmsbakHeader,
    val archiveSha256Hex: String,
    val ciphertextSizeBytes: Long,
)

data class HybridStreamingEncryptionResult(
    val header: PsmsbakHeader,
    val plaintextByteCount: Long,
    val plaintextSha256Hex: String,
    val messageCount: Int,
    val senderRuleCount: Int,
    val reminderCount: Int,
    val financeRecordCount: Int,
)

/**
 * Codec for `PSMSBAK1` `.psmsbak` archives:
 * - Legacy `formatVersion = 1`: read-only backward-compatible decoder (plus internal test helper).
 * - Unattended hybrid `formatVersion = 2`: Tink `HybridEncrypt` DEK wrapping + `AES256_GCM_HKDF_1MB`
 *   `StreamingAead` + `HMAC_SHA256_256BITTAG` header commitment so unattended scheduled backups
 *   require zero decryption secrets on disk.
 *
 * Passphrase and recovery key derivation delegates to [BackupKeyDerivation] (`argon2kt` native JNI
 * with BouncyCastle / PBKDF2 fallback).
 */
object PsmsbakArchiveCodec {
    val MAGIC_BYTES: ByteArray = "PSMSBAK1".toByteArray(StandardCharsets.US_ASCII)
    private val PASSPHRASE_SLOT_AAD = "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII)
    private val RECOVERY_SLOT_AAD = "psmsbak-v1-dek-slot-recovery".toByteArray(StandardCharsets.US_ASCII)
    private val HEADER_MAC_HKDF_INFO =
        "psmsbak-v2-hybrid-header-commitment-hmac-sha256".toByteArray(StandardCharsets.UTF_8)
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MIN_AES_GCM_CIPHERTEXT_BYTES = 28 // 12-byte IV + 16-byte tag
    private const val IO_CHUNK_BYTES = 64 * 1024
    private const val HEADER_MAC_KEY_ID = 100
    private const val MAC_KEY_BYTES = 32
    private const val HKDF_HMAC_SHA256 = "HMACSHA256"

    private val secureRandom = SecureRandom()
    private val keyDerivation = BackupKeyDerivation()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        AeadConfig.register()
        TinkInitializer.ensureRegistered()
    }

    fun hasLegacyMagic(prefix: ByteArray): Boolean =
        prefix.size >= MAGIC_BYTES.size &&
            MAGIC_BYTES.indices.all { idx -> prefix[idx] == MAGIC_BYTES[idx] }

    fun hasStreamingMagic(prefix: ByteArray): Boolean =
        prefix.size >= BackupEnvelopeHeader.MAGIC_BYTES.size &&
            BackupEnvelopeHeader.MAGIC_BYTES.indices.all { idx ->
                prefix[idx] == BackupEnvelopeHeader.MAGIC_BYTES[idx]
            }

    fun inspectHeader(archiveBytes: ByteArray): PsmsbakHeader {
        return parseSections(archiveBytes).first
    }

    /**
     * Streams a `formatVersion = 2` `.psmsbak` hybrid archive directly to [outputStream] for
     * unattended scheduled backups using ONLY the stored Tink hybrid public keyset (`HybridEncrypt`)
     * to wrap the per-archive `AES256_GCM_HKDF_1MB` `StreamingAead` keyset handle.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptArchiveV2Stream(
        payload: BackupPayload,
        outputStream: OutputStream,
        publicKeysetBytes: ByteArray,
        wrappedPrivateKeyBundle: WrappedHybridPrivateKeyBundle,
        backupId: UUID = UUID.randomUUID(),
    ): HybridStreamingEncryptionResult {
        TinkInitializer.ensureRegistered()
        require(publicKeysetBytes.isNotEmpty()) { "Hybrid public keyset must not be empty" }

        val dekKeysetHandle = KeysetHandle.newBuilder()
            .addEntry(
                KeysetHandle.generateEntryFromParameters(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB)
                    .withRandomId()
                    .makePrimary()
            )
            .build()

        val serializedDekKeyset = TinkProtoKeysetFormat.serializeKeyset(
            dekKeysetHandle,
            InsecureSecretKeyAccess.get(),
        )
        val wrappedDekHybrid = try {
            HybridBackupKeyCodec.wrapDekWithPublicKey(serializedDekKeyset, publicKeysetBytes)
        } finally {
            SecretMemory.zeroize(serializedDekKeyset)
        }

        val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
        val payloadSha256 = sha256Hex(payloadBytes)

        val headerWithoutMac = PsmsbakHeader(
            formatVersion = PsmsbakHeader.FORMAT_VERSION_V2,
            cipherAlgorithm = PsmsbakHeader.CIPHER_TINK_AES256_GCM_HKDF_1MB,
            backupId = backupId.toString(),
            createdAtEpochMs = payload.createdAtEpochMs,
            kdfSpec = wrappedPrivateKeyBundle.kdfSpec,
            passphraseSaltBase64 = wrappedPrivateKeyBundle.passphraseSaltBase64,
            wrappedDekPassphraseBase64 = "",
            recoveryKdfAlgorithm = wrappedPrivateKeyBundle.recoveryKdfAlgorithm,
            recoverySaltBase64 = wrappedPrivateKeyBundle.recoverySaltBase64,
            wrappedDekRecoveryBase64 = null,
            headerMacBase64 = null,
            payloadSha256Hex = payloadSha256,
            messageCount = payload.messages.size + payload.mmsMessages.size,
            hybridAlgorithm = wrappedPrivateKeyBundle.hybridAlgorithm,
            hybridBundleId = wrappedPrivateKeyBundle.bundleId,
            wrappedDekHybridBase64 = Base64.getEncoder().encodeToString(wrappedDekHybrid),
            wrappedPrivateKeyPassphraseBase64 = wrappedPrivateKeyBundle.wrappedPrivateKeyPassphraseBase64,
            wrappedPrivateKeyRecoveryBase64 = wrappedPrivateKeyBundle.wrappedPrivateKeyRecoveryBase64,
        )

        val headerMac = buildHeaderCommitmentMac(dekKeysetHandle, backupId)
        val canonicalHeaderForMac = json.encodeToString(headerWithoutMac).toByteArray(StandardCharsets.UTF_8)
        val headerMacTag = headerMac.computeMac(canonicalHeaderForMac)
        val finalHeader = headerWithoutMac.copy(
            headerMacBase64 = Base64.getEncoder().encodeToString(headerMacTag),
        )
        val headerBytes = json.encodeToString(finalHeader).toByteArray(StandardCharsets.UTF_8)
        if (headerBytes.size > MAX_HEADER_BYTES) {
            throw GeneralSecurityException("Serialized .psmsbak v2 hybrid header exceeds $MAX_HEADER_BYTES bytes")
        }

        val streamingAead = dekKeysetHandle.getPrimitive(
            RegistryConfiguration.get(),
            StreamingAead::class.java,
        )

        val nonClosingOut = NonClosingOutputStream(outputStream)
        val preambleOut = DataOutputStream(nonClosingOut)
        preambleOut.write(MAGIC_BYTES)
        preambleOut.writeInt(headerBytes.size)
        preambleOut.write(headerBytes)
        preambleOut.flush()

        streamingAead.newEncryptingStream(nonClosingOut, headerBytes).use { encryptingStream ->
            encryptingStream.write(payloadBytes)
            encryptingStream.flush()
        }
        outputStream.flush()

        return HybridStreamingEncryptionResult(
            header = finalHeader,
            plaintextByteCount = payloadBytes.size.toLong(),
            plaintextSha256Hex = payloadSha256,
            messageCount = payload.messages.size + payload.mmsMessages.size,
            senderRuleCount = payload.senderRules.size,
            reminderCount = payload.reminders.size,
            financeRecordCount = payload.financeTransactions.size,
        )
    }

    /**
     * Convenience helper for in-memory payloads / tests: encrypts a `.psmsbak` format version 2
     * hybrid archive using only the Tink hybrid public keyset.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun encryptArchiveV2(
        payload: BackupPayload,
        publicKeysetBytes: ByteArray,
        wrappedPrivateKeyBundle: WrappedHybridPrivateKeyBundle,
        backupId: UUID = UUID.randomUUID(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        encryptArchiveV2Stream(
            payload = payload,
            outputStream = out,
            publicKeysetBytes = publicKeysetBytes,
            wrappedPrivateKeyBundle = wrappedPrivateKeyBundle,
            backupId = backupId,
        )
        return out.toByteArray()
    }

    /**
     * Unattended bounded-memory background verification: streams [inputStream] once to validate
     * magic bytes, header JSON structure, required v1/v2 hybrid cryptographic envelope fields,
     * ciphertext length bounds, and archive file SHA-256 digest without requiring any decryption
     * key on disk.
     */
    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyArchiveStreamStructureAndDigest(
        inputStream: InputStream,
        expectedArchiveSha256Hex: String? = null,
    ): StructuralVerificationResult {
        val archiveDigest = MessageDigest.getInstance("SHA-256")
        val digestingStream = DigestInputStream(inputStream, archiveDigest)
        val (header, _) = readHeaderPrefix(digestingStream)

        val decoder = Base64.getDecoder()
        try {
            val passphraseSalt = decoder.decode(header.passphraseSaltBase64)
            if (passphraseSalt.size < KdfSpec.SALT_BYTES) {
                throw GeneralSecurityException("Invalid passphrase salt length in header")
            }

            when (header.formatVersion) {
                PsmsbakHeader.FORMAT_VERSION_V1 -> {
                    if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES_256_GCM) {
                        throw GeneralSecurityException("Unsupported v1 cipher algorithm: ${header.cipherAlgorithm}")
                    }
                    if (header.payloadSha256Hex.length != 64 ||
                        !header.payloadSha256Hex.all { it in '0'..'9' || it in 'a'..'f' }
                    ) {
                        throw GeneralSecurityException("Invalid payload SHA-256 digest in v1 header")
                    }
                    if (decoder.decode(header.wrappedDekPassphraseBase64).size < MIN_AES_GCM_CIPHERTEXT_BYTES) {
                        throw GeneralSecurityException("Invalid v1 wrapped DEK in header")
                    }
                }
                PsmsbakHeader.FORMAT_VERSION_V2 -> {
                    if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES256_GCM_HKDF_1MB) {
                        throw GeneralSecurityException("Unsupported v2 cipher algorithm: ${header.cipherAlgorithm}")
                    }
                    val backupIdStr = header.backupId
                        ?: throw GeneralSecurityException("Missing backupId in v2 header")
                    try {
                        UUID.fromString(backupIdStr)
                    } catch (e: IllegalArgumentException) {
                        throw GeneralSecurityException("Invalid backupId UUID in v2 header", e)
                    }
                    val macTag = decoder.decode(
                        header.headerMacBase64
                            ?: throw GeneralSecurityException("Missing headerMacBase64 in v2 header"),
                    )
                    if (macTag.isEmpty()) {
                        throw GeneralSecurityException("Empty headerMacBase64 in v2 header")
                    }
                    if (header.hybridAlgorithm.isNullOrBlank()) {
                        throw GeneralSecurityException("Missing hybridAlgorithm in v2 hybrid header")
                    }
                    val wrappedDekHybrid = decoder.decode(
                        header.wrappedDekHybridBase64
                            ?: throw GeneralSecurityException("Missing wrappedDekHybridBase64 in v2 hybrid header"),
                    )
                    if (wrappedDekHybrid.isEmpty()) {
                        throw GeneralSecurityException("Empty wrappedDekHybridBase64 in v2 hybrid header")
                    }
                    val wrappedPrivPass = decoder.decode(
                        header.wrappedPrivateKeyPassphraseBase64
                            ?: throw GeneralSecurityException("Missing wrappedPrivateKeyPassphraseBase64 in v2 hybrid header"),
                    )
                    if (wrappedPrivPass.size < MIN_AES_GCM_CIPHERTEXT_BYTES) {
                        throw GeneralSecurityException("Invalid wrappedPrivateKeyPassphraseBase64 in v2 hybrid header")
                    }
                    val wrappedPrivRecB64 = header.wrappedPrivateKeyRecoveryBase64
                    if (wrappedPrivRecB64 != null) {
                        val recoverySalt = decoder.decode(
                            header.recoverySaltBase64
                                ?: throw GeneralSecurityException("Missing recoverySaltBase64 in v2 hybrid header"),
                        )
                        if (recoverySalt.size < KdfSpec.SALT_BYTES) {
                            throw GeneralSecurityException("Invalid recovery salt length in v2 hybrid header")
                        }
                        if (decoder.decode(wrappedPrivRecB64).size < MIN_AES_GCM_CIPHERTEXT_BYTES) {
                            throw GeneralSecurityException("Invalid wrappedPrivateKeyRecoveryBase64 in v2 hybrid header")
                        }
                    }
                }
                else -> throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
            }
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Malformed Base64 field in .psmsbak header", e)
        }

        val buffer = ByteArray(IO_CHUNK_BYTES)
        var ciphertextBytes = 0L
        while (true) {
            val read = digestingStream.read(buffer)
            if (read < 0) break
            ciphertextBytes += read
        }
        if (ciphertextBytes < MIN_AES_GCM_CIPHERTEXT_BYTES) {
            throw GeneralSecurityException("Truncated .psmsbak ciphertext")
        }

        val actualArchiveSha256 = archiveDigest.digest().joinToString("") { "%02x".format(it) }
        if (expectedArchiveSha256Hex != null &&
            !SecretMemory.constantTimeEquals(
                actualArchiveSha256.toByteArray(StandardCharsets.US_ASCII),
                expectedArchiveSha256Hex.lowercase().toByteArray(StandardCharsets.US_ASCII),
            )
        ) {
            throw GeneralSecurityException("Archive file SHA-256 digest mismatch")
        }

        return StructuralVerificationResult(
            header = header,
            archiveSha256Hex = actualArchiveSha256,
            ciphertextSizeBytes = ciphertextBytes,
        )
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun verifyArchiveStructureAndDigest(
        archiveBytes: ByteArray,
        expectedArchiveSha256Hex: String? = null,
    ): StructuralVerificationResult = verifyArchiveStreamStructureAndDigest(
        inputStream = ByteArrayInputStream(archiveBytes),
        expectedArchiveSha256Hex = expectedArchiveSha256Hex,
    )

    fun decryptAndVerify(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
    ): VerifiedArchiveResult {
        val (header, headerBytes, ciphertext) = parseSections(archiveBytes)
        return when (header.formatVersion) {
            PsmsbakHeader.FORMAT_VERSION_V1 -> decryptLegacyV1(header, headerBytes, ciphertext, credential)
            PsmsbakHeader.FORMAT_VERSION_V2 -> decryptHybridV2(
                header = header,
                headerBytes = headerBytes,
                ciphertextStream = ByteArrayInputStream(ciphertext),
                credential = credential,
            )
            else -> throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
        }
    }

    @Throws(IOException::class, GeneralSecurityException::class)
    fun decryptPayloadFromStream(
        inputStream: InputStream,
        credential: BackupUnlockCredential,
    ): VerifiedArchiveResult {
        val (header, headerBytes) = readHeaderPrefix(inputStream)
        return when (header.formatVersion) {
            PsmsbakHeader.FORMAT_VERSION_V1 -> {
                val ciphertext = inputStream.readBytes()
                if (ciphertext.isEmpty()) {
                    throw GeneralSecurityException("Empty .psmsbak ciphertext")
                }
                decryptLegacyV1(header, headerBytes, ciphertext, credential)
            }
            PsmsbakHeader.FORMAT_VERSION_V2 -> decryptHybridV2(
                header = header,
                headerBytes = headerBytes,
                ciphertextStream = inputStream,
                credential = credential,
            )
            else -> throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
        }
    }

    /**
     * Internal helper used exclusively by tests to generate legacy `formatVersion = 1`
     * single-shot `AesGcmJce` archives and verify backward-compatible decryption.
     */
    internal fun encryptLegacyV1ArchiveForTesting(
        payload: BackupPayload,
        passphrase: CharArray,
        legacyRecoveryKey: String? = null,
        kdfSpec: KdfSpec = KdfSpec(),
    ): ByteArray {
        TinkInitializer.ensureRegistered()
        val slot1Spec = kdfSpec.toSlot1KdfSpec()
        val dek = ByteArray(KdfSpec.KEY_BYTES).also { secureRandom.nextBytes(it) }
        val passphraseSalt = ByteArray(KdfSpec.SALT_BYTES).also { secureRandom.nextBytes(it) }
        val passphraseKek = keyDerivation.deriveSlot1KekFromHeader(passphrase, passphraseSalt, slot1Spec)

        var recoverySalt: ByteArray? = null
        var recoveryKek: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            val wrappedDekPassphrase = AesGcmJce(passphraseKek).encrypt(dek, PASSPHRASE_SLOT_AAD)
            val wrappedDekRecovery = if (legacyRecoveryKey != null) {
                normalizedRecovery = RecoveryKeyGenerator.normalize(legacyRecoveryKey)
                val rSalt = ByteArray(KdfSpec.SALT_BYTES).also { secureRandom.nextBytes(it) }
                recoverySalt = rSalt
                val rKek = keyDerivation.deriveSlot1KekFromHeader(normalizedRecovery, rSalt, slot1Spec)
                recoveryKek = rKek
                AesGcmJce(rKek).encrypt(dek, RECOVERY_SLOT_AAD)
            } else {
                null
            }

            val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
            val payloadSha256 = sha256Hex(payloadBytes)
            val header = PsmsbakHeader(
                formatVersion = PsmsbakHeader.FORMAT_VERSION_V1,
                cipherAlgorithm = PsmsbakHeader.CIPHER_TINK_AES_256_GCM,
                createdAtEpochMs = payload.createdAtEpochMs,
                kdfSpec = kdfSpec,
                passphraseSaltBase64 = Base64.getEncoder().encodeToString(passphraseSalt),
                wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDekPassphrase),
                recoverySaltBase64 = recoverySalt?.let { Base64.getEncoder().encodeToString(it) },
                wrappedDekRecoveryBase64 = wrappedDekRecovery?.let { Base64.getEncoder().encodeToString(it) },
                payloadSha256Hex = payloadSha256,
                messageCount = payload.messages.size,
            )
            val headerBytes = json.encodeToString(header).toByteArray(StandardCharsets.UTF_8)
            val ciphertext = AesGcmJce(dek).encrypt(payloadBytes, headerBytes)
            val out = ByteArrayOutputStream(MAGIC_BYTES.size + 4 + headerBytes.size + ciphertext.size)
            DataOutputStream(out).use { dos ->
                dos.write(MAGIC_BYTES)
                dos.writeInt(headerBytes.size)
                dos.write(headerBytes)
                dos.write(ciphertext)
            }
            return out.toByteArray()
        } finally {
            SecretMemory.zeroize(dek)
            SecretMemory.zeroize(passphraseKek)
            SecretMemory.zeroize(recoveryKek)
            SecretMemory.zeroize(normalizedRecovery)
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    // ---- Internal v2 hybrid decryption ----

    private fun decryptHybridV2(
        header: PsmsbakHeader,
        headerBytes: ByteArray,
        ciphertextStream: InputStream,
        credential: BackupUnlockCredential,
    ): VerifiedArchiveResult {
        TinkInitializer.ensureRegistered()
        if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES256_GCM_HKDF_1MB) {
            throw GeneralSecurityException("Unsupported v2 cipher algorithm: ${header.cipherAlgorithm}")
        }
        val backupIdStr = header.backupId
            ?: throw GeneralSecurityException("Missing backupId in v2 .psmsbak header")
        val backupId = try {
            UUID.fromString(backupIdStr)
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Invalid backupId UUID in v2 .psmsbak header", e)
        }
        val headerMacB64 = header.headerMacBase64
            ?: throw GeneralSecurityException("Missing HMAC header commitment tag in v2 .psmsbak header")
        val headerMacTag = decodeBase64Strict(headerMacB64, "headerMacBase64")
        val wrappedDekHybrid = decodeBase64Strict(
            header.wrappedDekHybridBase64
                ?: throw GeneralSecurityException("v2 hybrid archive is missing wrappedDekHybridBase64"),
            "wrappedDekHybridBase64",
        )

        var kekBytes: ByteArray? = null
        var privateKeysetBytes: ByteArray? = null
        var dekKeysetBytes: ByteArray? = null
        try {
            val unwrappedPriv = when (credential) {
                is BackupUnlockCredential.Passphrase -> {
                    val wrappedPrivB64 = header.wrappedPrivateKeyPassphraseBase64
                        ?: throw GeneralSecurityException("v2 hybrid archive is missing passphrase-wrapped private key")
                    val salt = decodeBase64Strict(header.passphraseSaltBase64, "passphraseSaltBase64")
                    val wrappedPriv = decodeBase64Strict(wrappedPrivB64, "wrappedPrivateKeyPassphraseBase64")
                    val derivedKek = keyDerivation.deriveSlot1KekFromHeader(
                        passphrase = credential.value,
                        salt = salt,
                        spec = header.kdfSpec.toSlot1KdfSpec(),
                    )
                    kekBytes = derivedKek
                    AesGcmJce(derivedKek).decrypt(wrappedPriv, HybridBackupKeyCodec.PASSPHRASE_PRIVKEY_AAD)
                }
                is BackupUnlockCredential.RecoveryKey -> {
                    if (header.recoveryKdfAlgorithm != PsmsbakHeader.RECOVERY_KDF_HKDF_SHA256) {
                        throw GeneralSecurityException("Unsupported v2 hybrid recovery KDF: ${header.recoveryKdfAlgorithm}")
                    }
                    val bundleIdStr = header.hybridBundleId
                        ?: throw GeneralSecurityException("v2 hybrid archive is missing hybridBundleId")
                    val bundleUuid = try {
                        UUID.fromString(bundleIdStr)
                    } catch (e: IllegalArgumentException) {
                        throw GeneralSecurityException("Invalid hybridBundleId UUID in v2 header", e)
                    }
                    val saltB64 = header.recoverySaltBase64
                        ?: throw GeneralSecurityException("v2 hybrid archive does not contain a recovery salt")
                    val wrappedPrivB64 = header.wrappedPrivateKeyRecoveryBase64
                        ?: throw GeneralSecurityException("v2 hybrid archive does not contain a recovery-wrapped private key")
                    val salt = decodeBase64Strict(saltB64, "recoverySaltBase64")
                    val wrappedPriv = decodeBase64Strict(wrappedPrivB64, "wrappedPrivateKeyRecoveryBase64")
                    val parsedRecovery = RecoveryKey.parse(credential.formattedKey)
                    val derivedKek = keyDerivation.deriveSlot2RecoveryKek(parsedRecovery, salt, bundleUuid)
                    kekBytes = derivedKek
                    AesGcmJce(derivedKek).decrypt(wrappedPriv, HybridBackupKeyCodec.RECOVERY_PRIVKEY_AAD)
                }
            }
            privateKeysetBytes = unwrappedPriv

            val unwrappedDekKeyset = HybridBackupKeyCodec.unwrapDekWithPrivateKey(wrappedDekHybrid, unwrappedPriv)
            dekKeysetBytes = unwrappedDekKeyset
            val dekKeysetHandle = TinkProtoKeysetFormat.parseKeyset(
                unwrappedDekKeyset,
                InsecureSecretKeyAccess.get(),
            )

            verifyDekParametersAndHeaderMac(dekKeysetHandle, header, backupId, headerMacTag)
            val streamingAead = dekKeysetHandle.getPrimitive(
                RegistryConfiguration.get(),
                StreamingAead::class.java,
            )

            val plaintextBytes = streamingAead.newDecryptingStream(ciphertextStream, headerBytes).use { it.readBytes() }
            val actualSha256 = sha256Hex(plaintextBytes)
            if (header.payloadSha256Hex.isNotEmpty() &&
                !MessageDigest.isEqual(
                    actualSha256.toByteArray(StandardCharsets.US_ASCII),
                    header.payloadSha256Hex.toByteArray(StandardCharsets.US_ASCII),
                )
            ) {
                throw GeneralSecurityException("Archive payload SHA-256 checksum mismatch")
            }

            val payload = json.decodeFromString<BackupPayload>(
                String(plaintextBytes, StandardCharsets.UTF_8),
            )
            return VerifiedArchiveResult(header = header, payload = payload)
        } finally {
            SecretMemory.zeroize(kekBytes)
            SecretMemory.zeroize(privateKeysetBytes)
            SecretMemory.zeroize(dekKeysetBytes)
        }
    }

    private fun verifyDekParametersAndHeaderMac(
        dekKeysetHandle: KeysetHandle,
        header: PsmsbakHeader,
        backupId: UUID,
        headerMacTag: ByteArray,
    ) {
        if (dekKeysetHandle.size() != 1) {
            throw GeneralSecurityException("Expected exactly 1 DEK in v2 keyset, found ${dekKeysetHandle.size()}")
        }
        val primaryKey = dekKeysetHandle.primary.key
        if (primaryKey !is AesGcmHkdfStreamingKey ||
            primaryKey.parameters != PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB
        ) {
            throw GeneralSecurityException("Unwrapped v2 backup DEK does not match AES256_GCM_HKDF_1MB")
        }
        val headerWithoutMac = header.copy(headerMacBase64 = null)
        val canonicalHeader = json.encodeToString(headerWithoutMac).toByteArray(StandardCharsets.UTF_8)
        val headerMac = buildHeaderCommitmentMac(dekKeysetHandle, backupId)
        headerMac.verifyMac(headerMacTag, canonicalHeader)
    }

    private fun buildHeaderCommitmentMac(dekKeysetHandle: KeysetHandle, backupId: UUID): Mac {
        val dekKey = dekKeysetHandle.primary.key as? AesGcmHkdfStreamingKey
            ?: throw GeneralSecurityException("Primary backup DEK must be AesGcmHkdfStreamingKey")
        val dekRawBytes = dekKey.initialKeyMaterial.toByteArray(InsecureSecretKeyAccess.get())
        var macKeyBytes: ByteArray? = null
        try {
            val backupIdSalt = ByteBuffer.allocate(16)
                .order(ByteOrder.BIG_ENDIAN)
                .putLong(backupId.mostSignificantBits)
                .putLong(backupId.leastSignificantBits)
                .array()
            macKeyBytes = Hkdf.computeHkdf(
                HKDF_HMAC_SHA256,
                dekRawBytes,
                backupIdSalt,
                HEADER_MAC_HKDF_INFO,
                MAC_KEY_BYTES,
            )
            val hmacKey = HmacKey.builder()
                .setParameters(PredefinedMacParameters.HMAC_SHA256_256BITTAG)
                .setKeyBytes(SecretBytes.copyFrom(macKeyBytes, InsecureSecretKeyAccess.get()))
                .setIdRequirement(HEADER_MAC_KEY_ID)
                .build()
            val macHandle = KeysetHandle.newBuilder()
                .addEntry(KeysetHandle.importKey(hmacKey).withFixedId(HEADER_MAC_KEY_ID).makePrimary())
                .build()
            return macHandle.getPrimitive(RegistryConfiguration.get(), Mac::class.java)
        } finally {
            SecretMemory.zeroize(dekRawBytes)
            SecretMemory.zeroize(macKeyBytes)
        }
    }

    // ---- Internal legacy v1 decryption ----

    private fun decryptLegacyV1(
        header: PsmsbakHeader,
        headerBytes: ByteArray,
        ciphertext: ByteArray,
        credential: BackupUnlockCredential,
    ): VerifiedArchiveResult {
        if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES_256_GCM) {
            throw GeneralSecurityException("Unsupported cipher algorithm: ${header.cipherAlgorithm}")
        }

        val slot1KdfSpec = header.kdfSpec.toSlot1KdfSpec()
        var kek: ByteArray? = null
        var dek: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            dek = when (credential) {
                is BackupUnlockCredential.Passphrase -> {
                    val salt = Base64.getDecoder().decode(header.passphraseSaltBase64)
                    val wrappedDek = Base64.getDecoder().decode(header.wrappedDekPassphraseBase64)
                    val derivedKek = keyDerivation.deriveSlot1KekFromHeader(
                        passphrase = credential.value,
                        salt = salt,
                        spec = slot1KdfSpec,
                    )
                    kek = derivedKek
                    AesGcmJce(derivedKek).decrypt(wrappedDek, PASSPHRASE_SLOT_AAD)
                }
                is BackupUnlockCredential.RecoveryKey -> {
                    val saltB64 = header.recoverySaltBase64
                        ?: throw GeneralSecurityException("Archive does not contain a recovery key slot")
                    val wrappedDekB64 = header.wrappedDekRecoveryBase64
                        ?: throw GeneralSecurityException("Archive does not contain a wrapped recovery key")
                    val normalized = RecoveryKeyGenerator.normalize(credential.formattedKey)
                    normalizedRecovery = normalized
                    val salt = Base64.getDecoder().decode(saltB64)
                    val wrappedDek = Base64.getDecoder().decode(wrappedDekB64)
                    val derivedKek = keyDerivation.deriveSlot1KekFromHeader(
                        passphrase = normalized,
                        salt = salt,
                        spec = slot1KdfSpec,
                    )
                    kek = derivedKek
                    AesGcmJce(derivedKek).decrypt(wrappedDek, RECOVERY_SLOT_AAD)
                }
            }

            val plaintextBytes = AesGcmJce(dek).decrypt(ciphertext, headerBytes)
            val actualSha256 = sha256Hex(plaintextBytes)
            if (!MessageDigest.isEqual(
                    actualSha256.toByteArray(StandardCharsets.US_ASCII),
                    header.payloadSha256Hex.toByteArray(StandardCharsets.US_ASCII),
                )
            ) {
                throw GeneralSecurityException("Archive payload SHA-256 checksum mismatch")
            }

            val payload = json.decodeFromString<BackupPayload>(
                String(plaintextBytes, StandardCharsets.UTF_8),
            )
            return VerifiedArchiveResult(header = header, payload = payload)
        } finally {
            kek?.let { Arrays.fill(it, 0.toByte()) }
            dek?.let { Arrays.fill(it, 0.toByte()) }
            normalizedRecovery?.let { Arrays.fill(it, '\u0000') }
        }
    }

    private fun decodeBase64Strict(value: String, fieldName: String): ByteArray = try {
        Base64.getDecoder().decode(value)
    } catch (e: IllegalArgumentException) {
        throw GeneralSecurityException("Malformed Base64 in $fieldName", e)
    }

    private fun readHeaderPrefix(inputStream: InputStream): Pair<PsmsbakHeader, ByteArray> {
        val dis = DataInputStream(inputStream)
        val magic = ByteArray(MAGIC_BYTES.size)
        try {
            dis.readFully(magic)
        } catch (e: IOException) {
            throw GeneralSecurityException("Truncated or invalid .psmsbak archive", e)
        }
        if (!magic.contentEquals(MAGIC_BYTES)) {
            throw GeneralSecurityException("Invalid .psmsbak magic header")
        }
        val headerLength = try {
            dis.readInt()
        } catch (e: IOException) {
            throw GeneralSecurityException("Truncated .psmsbak header length", e)
        }
        if (headerLength <= 0 || headerLength > MAX_HEADER_BYTES) {
            throw GeneralSecurityException("Invalid .psmsbak header length")
        }
        val headerBytes = ByteArray(headerLength)
        try {
            dis.readFully(headerBytes)
        } catch (e: IOException) {
            throw GeneralSecurityException("Truncated .psmsbak header JSON", e)
        }
        val header = try {
            json.decodeFromString<PsmsbakHeader>(String(headerBytes, StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw GeneralSecurityException("Malformed .psmsbak header JSON", e)
        }
        return header to headerBytes
    }

    private fun parseSections(archiveBytes: ByteArray): Triple<PsmsbakHeader, ByteArray, ByteArray> {
        if (archiveBytes.size < MAGIC_BYTES.size + 4 + MIN_AES_GCM_CIPHERTEXT_BYTES) {
            throw GeneralSecurityException("Truncated or invalid .psmsbak archive")
        }
        DataInputStream(ByteArrayInputStream(archiveBytes)).use { dis ->
            val magic = ByteArray(MAGIC_BYTES.size)
            dis.readFully(magic)
            if (!magic.contentEquals(MAGIC_BYTES)) {
                throw GeneralSecurityException("Invalid .psmsbak magic header")
            }
            val headerLength = dis.readInt()
            if (headerLength <= 0 || headerLength > MAX_HEADER_BYTES || headerLength > dis.available()) {
                throw GeneralSecurityException("Invalid .psmsbak header length")
            }
            val headerBytes = ByteArray(headerLength)
            dis.readFully(headerBytes)
            val ciphertext = ByteArray(dis.available())
            dis.readFully(ciphertext)
            if (ciphertext.isEmpty()) {
                throw GeneralSecurityException("Empty .psmsbak ciphertext")
            }
            val header = try {
                json.decodeFromString<PsmsbakHeader>(String(headerBytes, StandardCharsets.UTF_8))
            } catch (e: Exception) {
                throw GeneralSecurityException("Malformed .psmsbak header JSON", e)
            }
            return Triple(header, headerBytes, ciphertext)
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
}
