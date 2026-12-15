package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import com.mysmsapp.privatesms.core.model.BackupPayload
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Arrays
import java.util.Base64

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

    internal fun toSlot1KdfSpec(): Slot1KdfSpec =
        when (algorithm) {
            KdfAlgorithm.ARGON2ID ->
                Slot1KdfSpec(
                    algorithm = Slot1KdfAlgorithm.ARGON2ID_V13,
                    memoryKiB = argon2MemoryKiB,
                    iterations = argon2Iterations,
                    parallelism = argon2Parallelism,
                )
            KdfAlgorithm.PBKDF2_HMAC_SHA256 ->
                Slot1KdfSpec(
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
    val createdAtEpochMs: Long,
    val kdfSpec: KdfSpec,
    val passphraseSaltBase64: String,
    val wrappedDekPassphraseBase64: String,
    val recoverySaltBase64: String? = null,
    val wrappedDekRecoveryBase64: String? = null,
    val payloadSha256Hex: String,
    val messageCount: Int,
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 1
        const val CIPHER_TINK_AES_256_GCM = "TINK_AES_256_GCM"
    }
}

sealed interface BackupUnlockCredential {
    class Passphrase(
        val value: CharArray,
    ) : BackupUnlockCredential

    class RecoveryKey(
        val formattedKey: String,
    ) : BackupUnlockCredential
}

data class VerifiedArchiveResult(
    val header: PsmsbakHeader,
    val payload: BackupPayload,
)

/**
 * Legacy read-only decoder for `PSMSBAK1` single-shot `.psmsbak` archives.
 *
 * New backups MUST use `PSMSBK01` via [DualSlotEnvelopeManager] and `StreamingBackupEngine`.
 * Passphrase and recovery key derivation delegates to [BackupKeyDerivation] (`argon2kt` native JNI
 * with BouncyCastle / PBKDF2 fallback).
 */
object PsmsbakArchiveCodec {
    val MAGIC_BYTES: ByteArray = "PSMSBAK1".toByteArray(StandardCharsets.US_ASCII)
    private val PASSPHRASE_SLOT_AAD = "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII)
    private val RECOVERY_SLOT_AAD = "psmsbak-v1-dek-slot-recovery".toByteArray(StandardCharsets.US_ASCII)
    private const val MAX_HEADER_BYTES = 64 * 1024

    private val keyDerivation = BackupKeyDerivation()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    init {
        AeadConfig.register()
    }

    fun hasLegacyMagic(prefix: ByteArray): Boolean =
        prefix.size >= MAGIC_BYTES.size &&
            MAGIC_BYTES.indices.all { idx -> prefix[idx] == MAGIC_BYTES[idx] }

    fun hasStreamingMagic(prefix: ByteArray): Boolean =
        prefix.size >= BackupEnvelopeHeader.MAGIC_BYTES.size &&
            BackupEnvelopeHeader.MAGIC_BYTES.indices.all { idx ->
                prefix[idx] == BackupEnvelopeHeader.MAGIC_BYTES[idx]
            }

    fun inspectHeader(archiveBytes: ByteArray): PsmsbakHeader = parseSections(archiveBytes).first

    fun decryptAndVerify(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
    ): VerifiedArchiveResult {
        val (header, headerBytes, ciphertext) = parseSections(archiveBytes)
        if (header.formatVersion != PsmsbakHeader.CURRENT_FORMAT_VERSION) {
            throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
        }
        if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES_256_GCM) {
            throw GeneralSecurityException("Unsupported cipher algorithm: ${header.cipherAlgorithm}")
        }

        val slot1KdfSpec = header.kdfSpec.toSlot1KdfSpec()
        var kek: ByteArray? = null
        var dek: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            dek =
                when (credential) {
                    is BackupUnlockCredential.Passphrase -> {
                        val salt = Base64.getDecoder().decode(header.passphraseSaltBase64)
                        val wrappedDek = Base64.getDecoder().decode(header.wrappedDekPassphraseBase64)
                        val derivedKek =
                            keyDerivation.deriveSlot1KekFromHeader(
                                passphrase = credential.value,
                                salt = salt,
                                spec = slot1KdfSpec,
                            )
                        kek = derivedKek
                        AesGcmJce(derivedKek).decrypt(wrappedDek, PASSPHRASE_SLOT_AAD)
                    }
                    is BackupUnlockCredential.RecoveryKey -> {
                        val saltB64 =
                            header.recoverySaltBase64
                                ?: throw GeneralSecurityException("Archive does not contain a recovery key slot")
                        val wrappedDekB64 =
                            header.wrappedDekRecoveryBase64
                                ?: throw GeneralSecurityException("Archive does not contain a wrapped recovery key")
                        val normalized = RecoveryKeyGenerator.normalize(credential.formattedKey)
                        normalizedRecovery = normalized
                        val salt = Base64.getDecoder().decode(saltB64)
                        val wrappedDek = Base64.getDecoder().decode(wrappedDekB64)
                        val derivedKek =
                            keyDerivation.deriveSlot1KekFromHeader(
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

            val payload =
                json.decodeFromString<BackupPayload>(
                    String(plaintextBytes, StandardCharsets.UTF_8),
                )
            return VerifiedArchiveResult(header = header, payload = payload)
        } finally {
            kek?.let { Arrays.fill(it, 0.toByte()) }
            dek?.let { Arrays.fill(it, 0.toByte()) }
            normalizedRecovery?.let { Arrays.fill(it, '\u0000') }
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun parseSections(archiveBytes: ByteArray): Triple<PsmsbakHeader, ByteArray, ByteArray> {
        if (archiveBytes.size < MAGIC_BYTES.size + 4 + 28) {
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
            val header =
                try {
                    json.decodeFromString<PsmsbakHeader>(String(headerBytes, StandardCharsets.UTF_8))
                } catch (e: Exception) {
                    throw GeneralSecurityException("Malformed .psmsbak header JSON", e)
                }
            return Triple(header, headerBytes, ciphertext)
        }
    }
}
