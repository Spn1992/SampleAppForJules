package com.mysmsapp.privatesms.core.security

import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import com.mysmsapp.privatesms.core.model.BackupPayload
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64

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
    class Passphrase(val value: CharArray) : BackupUnlockCredential
    class RecoveryKey(val formattedKey: String) : BackupUnlockCredential
}

data class VerifiedArchiveResult(
    val header: PsmsbakHeader,
    val payload: BackupPayload,
)

object PsmsbakArchiveCodec {
    val MAGIC_BYTES: ByteArray = "PSMSBAK1".toByteArray(StandardCharsets.US_ASCII)
    private val PASSPHRASE_SLOT_AAD = "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII)
    private val RECOVERY_SLOT_AAD = "psmsbak-v1-dek-slot-recovery".toByteArray(StandardCharsets.US_ASCII)
    private const val MAX_HEADER_BYTES = 64 * 1024

    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        AeadConfig.register()
    }

    @Deprecated(
        message = "Legacy PSMSBAK1 write path is deprecated; use StreamingBackupEngine with PSMSBK01 format instead.",
    )
    @Suppress("DEPRECATION")
    fun encryptArchive(
        payload: BackupPayload,
        passphrase: CharArray,
        printableRecoveryKey: String? = null,
        kdfSpec: KdfSpec = KdfSpec(),
    ): ByteArray {
        require(passphrase.isNotEmpty()) { "Backup passphrase must not be empty" }

        val dek = ByteArray(KdfSpec.KEY_BYTES)
        secureRandom.nextBytes(dek)

        val passphraseSalt = KeyDerivationEngine.generateSalt()
        val passphraseKek = KeyDerivationEngine.deriveKey(passphrase, passphraseSalt, kdfSpec)

        var recoverySalt: ByteArray? = null
        var recoveryKek: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            val wrappedDekPassphrase = AesGcmJce(passphraseKek).encrypt(dek, PASSPHRASE_SLOT_AAD)

            val wrappedDekRecovery = if (printableRecoveryKey != null) {
                normalizedRecovery = RecoveryKeyGenerator.normalize(printableRecoveryKey)
                val rSalt = KeyDerivationEngine.generateSalt()
                recoverySalt = rSalt
                val rKek = KeyDerivationEngine.deriveKey(normalizedRecovery, rSalt, kdfSpec)
                recoveryKek = rKek
                AesGcmJce(rKek).encrypt(dek, RECOVERY_SLOT_AAD)
            } else {
                null
            }

            val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
            val payloadSha256 = sha256Hex(payloadBytes)

            val header = PsmsbakHeader(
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
            // Bind headerBytes as AEAD Associated Data so any header modification invalidates the GCM tag.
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
            Arrays.fill(dek, 0.toByte())
            Arrays.fill(passphraseKek, 0.toByte())
            recoveryKek?.let { Arrays.fill(it, 0.toByte()) }
            normalizedRecovery?.let { Arrays.fill(it, '\u0000') }
        }
    }

    fun inspectHeader(archiveBytes: ByteArray): PsmsbakHeader {
        return parseSections(archiveBytes).first
    }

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

        var kek: ByteArray? = null
        var dek: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            dek = when (credential) {
                is BackupUnlockCredential.Passphrase -> {
                    val salt = Base64.getDecoder().decode(header.passphraseSaltBase64)
                    val wrappedDek = Base64.getDecoder().decode(header.wrappedDekPassphraseBase64)
                    val derivedKek = KeyDerivationEngine.deriveKey(credential.value, salt, header.kdfSpec)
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
                    val derivedKek = KeyDerivationEngine.deriveKey(normalized, salt, header.kdfSpec)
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
            val header = try {
                json.decodeFromString<PsmsbakHeader>(String(headerBytes, StandardCharsets.UTF_8))
            } catch (e: Exception) {
                throw GeneralSecurityException("Malformed .psmsbak header JSON", e)
            }
            return Triple(header, headerBytes, ciphertext)
        }
    }
}
