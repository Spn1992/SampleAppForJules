package com.mysmsapp.privatesms.core.security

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
import java.util.Base64

@Serializable
data class PsmsbakHeader(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val cipherAlgorithm: String = CIPHER_TINK_AES_256_GCM,
    val createdAtEpochMs: Long,
    val kdfSpec: KdfSpec,
    val passphraseSaltBase64: String,
    val wrappedDekPassphraseBase64: String = "",
    val recoverySaltBase64: String? = null,
    val wrappedDekRecoveryBase64: String? = null,
    val payloadSha256Hex: String,
    val messageCount: Int,
    val hybridAlgorithm: String? = null,
    val wrappedDekHybridBase64: String? = null,
    val wrappedPrivateKeyPassphraseBase64: String? = null,
    val wrappedPrivateKeyRecoveryBase64: String? = null,
) {
    companion object {
        const val FORMAT_VERSION_V1 = 1
        const val FORMAT_VERSION_V2 = 2
        const val CURRENT_FORMAT_VERSION = FORMAT_VERSION_V2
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

data class StructuralVerificationResult(
    val header: PsmsbakHeader,
    val archiveSha256Hex: String,
    val ciphertextSizeBytes: Int,
)

object PsmsbakArchiveCodec {
    val MAGIC_BYTES: ByteArray = "PSMSBAK1".toByteArray(StandardCharsets.US_ASCII)
    private val PASSPHRASE_SLOT_AAD = "psmsbak-v1-dek-slot-passphrase".toByteArray(StandardCharsets.US_ASCII)
    private val RECOVERY_SLOT_AAD = "psmsbak-v1-dek-slot-recovery".toByteArray(StandardCharsets.US_ASCII)
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MIN_AES_GCM_CIPHERTEXT_BYTES = 28 // 12-byte IV + 16-byte tag

    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        TinkInitializer.ensureRegistered()
    }

    /**
     * Encrypts a `.psmsbak` format version 1 archive directly with passphrase (and optional
     * recovery key) DEK wrapping. Retained for backward compatibility and v1 restore testing.
     */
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
                formatVersion = PsmsbakHeader.FORMAT_VERSION_V1,
                createdAtEpochMs = payload.createdAtEpochMs,
                kdfSpec = kdfSpec,
                passphraseSaltBase64 = Base64.getEncoder().encodeToString(passphraseSalt),
                wrappedDekPassphraseBase64 = Base64.getEncoder().encodeToString(wrappedDekPassphrase),
                recoverySaltBase64 = recoverySalt?.let { Base64.getEncoder().encodeToString(it) },
                wrappedDekRecoveryBase64 = wrappedDekRecovery?.let { Base64.getEncoder().encodeToString(it) },
                payloadSha256Hex = payloadSha256,
                messageCount = payload.messages.size,
            )

            return writeEnvelope(header, payloadBytes, dek)
        } finally {
            SecretMemory.zeroize(dek)
            SecretMemory.zeroize(passphraseKek)
            SecretMemory.zeroize(recoveryKek)
            SecretMemory.zeroize(normalizedRecovery)
        }
    }

    /**
     * Encrypts a `.psmsbak` format version 2 archive for unattended backups using only the stored
     * Tink hybrid public keyset. The per-archive DEK is wrapped with `HybridEncrypt` and the
     * passphrase-wrapped + recovery-key-wrapped hybrid private keyset bundle is embedded in the
     * header so any archive can be restored on a new device without server or keystore state.
     */
    fun encryptArchiveV2(
        payload: BackupPayload,
        publicKeysetBytes: ByteArray,
        wrappedPrivateKeyBundle: WrappedHybridPrivateKeyBundle,
    ): ByteArray {
        require(publicKeysetBytes.isNotEmpty()) { "Hybrid public keyset must not be empty" }

        val dek = ByteArray(KdfSpec.KEY_BYTES)
        secureRandom.nextBytes(dek)

        try {
            val wrappedDekHybrid = HybridBackupKeyCodec.wrapDekWithPublicKey(dek, publicKeysetBytes)
            val payloadBytes = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
            val payloadSha256 = sha256Hex(payloadBytes)

            val header = PsmsbakHeader(
                formatVersion = PsmsbakHeader.FORMAT_VERSION_V2,
                cipherAlgorithm = PsmsbakHeader.CIPHER_TINK_AES_256_GCM,
                createdAtEpochMs = payload.createdAtEpochMs,
                kdfSpec = wrappedPrivateKeyBundle.kdfSpec,
                passphraseSaltBase64 = wrappedPrivateKeyBundle.passphraseSaltBase64,
                wrappedDekPassphraseBase64 = "",
                recoverySaltBase64 = wrappedPrivateKeyBundle.recoverySaltBase64,
                wrappedDekRecoveryBase64 = null,
                payloadSha256Hex = payloadSha256,
                messageCount = payload.messages.size,
                hybridAlgorithm = wrappedPrivateKeyBundle.hybridAlgorithm,
                wrappedDekHybridBase64 = Base64.getEncoder().encodeToString(wrappedDekHybrid),
                wrappedPrivateKeyPassphraseBase64 = wrappedPrivateKeyBundle.wrappedPrivateKeyPassphraseBase64,
                wrappedPrivateKeyRecoveryBase64 = wrappedPrivateKeyBundle.wrappedPrivateKeyRecoveryBase64,
            )

            return writeEnvelope(header, payloadBytes, dek)
        } finally {
            SecretMemory.zeroize(dek)
        }
    }

    private fun writeEnvelope(
        header: PsmsbakHeader,
        payloadBytes: ByteArray,
        dek: ByteArray,
    ): ByteArray {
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
    }

    fun inspectHeader(archiveBytes: ByteArray): PsmsbakHeader {
        return parseSections(archiveBytes).first
    }

    /**
     * Unattended background verification: checks magic bytes, header JSON structure, required
     * v1/v2 cryptographic envelope fields, ciphertext length bounds, and archive file SHA-256
     * digest without requiring any decryption key on disk.
     */
    fun verifyArchiveStructureAndDigest(
        archiveBytes: ByteArray,
        expectedArchiveSha256Hex: String? = null,
    ): StructuralVerificationResult {
        val (header, _, ciphertext) = parseSections(archiveBytes)

        if (header.formatVersion != PsmsbakHeader.FORMAT_VERSION_V1 &&
            header.formatVersion != PsmsbakHeader.FORMAT_VERSION_V2
        ) {
            throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
        }
        if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES_256_GCM) {
            throw GeneralSecurityException("Unsupported cipher algorithm: ${header.cipherAlgorithm}")
        }
        if (ciphertext.size < MIN_AES_GCM_CIPHERTEXT_BYTES) {
            throw GeneralSecurityException("Truncated .psmsbak AES-GCM ciphertext")
        }
        if (header.payloadSha256Hex.length != 64 || !header.payloadSha256Hex.all { it in '0'..'9' || it in 'a'..'f' }) {
            throw GeneralSecurityException("Invalid payload SHA-256 digest in header")
        }

        val decoder = Base64.getDecoder()
        try {
            val passphraseSalt = decoder.decode(header.passphraseSaltBase64)
            if (passphraseSalt.size < KdfSpec.SALT_BYTES) {
                throw GeneralSecurityException("Invalid passphrase salt length in header")
            }
            if (header.formatVersion == PsmsbakHeader.FORMAT_VERSION_V1) {
                if (decoder.decode(header.wrappedDekPassphraseBase64).size < MIN_AES_GCM_CIPHERTEXT_BYTES) {
                    throw GeneralSecurityException("Invalid v1 wrapped DEK in header")
                }
            } else {
                if (header.hybridAlgorithm.isNullOrBlank()) {
                    throw GeneralSecurityException("Missing hybridAlgorithm in v2 header")
                }
                val wrappedDekHybrid = decoder.decode(
                    header.wrappedDekHybridBase64
                        ?: throw GeneralSecurityException("Missing wrappedDekHybridBase64 in v2 header"),
                )
                if (wrappedDekHybrid.isEmpty()) {
                    throw GeneralSecurityException("Empty wrappedDekHybridBase64 in v2 header")
                }
                val wrappedPrivPass = decoder.decode(
                    header.wrappedPrivateKeyPassphraseBase64
                        ?: throw GeneralSecurityException("Missing wrappedPrivateKeyPassphraseBase64 in v2 header"),
                )
                if (wrappedPrivPass.size < MIN_AES_GCM_CIPHERTEXT_BYTES) {
                    throw GeneralSecurityException("Invalid wrappedPrivateKeyPassphraseBase64 in v2 header")
                }
                val wrappedPrivRecB64 = header.wrappedPrivateKeyRecoveryBase64
                if (wrappedPrivRecB64 != null) {
                    val recoverySalt = decoder.decode(
                        header.recoverySaltBase64
                            ?: throw GeneralSecurityException("Missing recoverySaltBase64 in v2 header"),
                    )
                    if (recoverySalt.size < KdfSpec.SALT_BYTES) {
                        throw GeneralSecurityException("Invalid recovery salt length in v2 header")
                    }
                    if (decoder.decode(wrappedPrivRecB64).size < MIN_AES_GCM_CIPHERTEXT_BYTES) {
                        throw GeneralSecurityException("Invalid wrappedPrivateKeyRecoveryBase64 in v2 header")
                    }
                }
            }
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("Malformed Base64 field in .psmsbak header", e)
        }

        val actualArchiveSha256 = sha256Hex(archiveBytes)
        if (expectedArchiveSha256Hex != null &&
            !MessageDigest.isEqual(
                actualArchiveSha256.toByteArray(StandardCharsets.US_ASCII),
                expectedArchiveSha256Hex.toByteArray(StandardCharsets.US_ASCII),
            )
        ) {
            throw GeneralSecurityException("Archive file SHA-256 digest mismatch")
        }

        return StructuralVerificationResult(
            header = header,
            archiveSha256Hex = actualArchiveSha256,
            ciphertextSizeBytes = ciphertext.size,
        )
    }

    fun decryptAndVerify(
        archiveBytes: ByteArray,
        credential: BackupUnlockCredential,
    ): VerifiedArchiveResult {
        val (header, headerBytes, ciphertext) = parseSections(archiveBytes)
        if (header.formatVersion != PsmsbakHeader.FORMAT_VERSION_V1 &&
            header.formatVersion != PsmsbakHeader.FORMAT_VERSION_V2
        ) {
            throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
        }
        if (header.cipherAlgorithm != PsmsbakHeader.CIPHER_TINK_AES_256_GCM) {
            throw GeneralSecurityException("Unsupported cipher algorithm: ${header.cipherAlgorithm}")
        }

        var kek: ByteArray? = null
        var dek: ByteArray? = null
        var privateKeysetBytes: ByteArray? = null
        var normalizedRecovery: CharArray? = null

        try {
            dek = when (header.formatVersion) {
                PsmsbakHeader.FORMAT_VERSION_V1 -> {
                    when (credential) {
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
                }
                PsmsbakHeader.FORMAT_VERSION_V2 -> {
                    val wrappedDekHybridB64 = header.wrappedDekHybridBase64
                        ?: throw GeneralSecurityException("v2 archive is missing wrappedDekHybridBase64")
                    val wrappedDekHybrid = Base64.getDecoder().decode(wrappedDekHybridB64)

                    val unwrappedPrivateKeyset = when (credential) {
                        is BackupUnlockCredential.Passphrase -> {
                            val wrappedPrivB64 = header.wrappedPrivateKeyPassphraseBase64
                                ?: throw GeneralSecurityException("v2 archive is missing passphrase-wrapped private key")
                            val salt = Base64.getDecoder().decode(header.passphraseSaltBase64)
                            val wrappedPriv = Base64.getDecoder().decode(wrappedPrivB64)
                            val derivedKek = KeyDerivationEngine.deriveKey(credential.value, salt, header.kdfSpec)
                            kek = derivedKek
                            AesGcmJce(derivedKek).decrypt(wrappedPriv, HybridBackupKeyCodec.PASSPHRASE_PRIVKEY_AAD)
                        }
                        is BackupUnlockCredential.RecoveryKey -> {
                            val saltB64 = header.recoverySaltBase64
                                ?: throw GeneralSecurityException("v2 archive does not contain a recovery salt")
                            val wrappedPrivB64 = header.wrappedPrivateKeyRecoveryBase64
                                ?: throw GeneralSecurityException("v2 archive does not contain a recovery-wrapped private key")
                            val normalized = RecoveryKeyGenerator.normalize(credential.formattedKey)
                            normalizedRecovery = normalized
                            val salt = Base64.getDecoder().decode(saltB64)
                            val wrappedPriv = Base64.getDecoder().decode(wrappedPrivB64)
                            val derivedKek = KeyDerivationEngine.deriveKey(normalized, salt, header.kdfSpec)
                            kek = derivedKek
                            AesGcmJce(derivedKek).decrypt(wrappedPriv, HybridBackupKeyCodec.RECOVERY_PRIVKEY_AAD)
                        }
                    }
                    privateKeysetBytes = unwrappedPrivateKeyset
                    HybridBackupKeyCodec.unwrapDekWithPrivateKey(wrappedDekHybrid, unwrappedPrivateKeyset)
                }
                else -> throw GeneralSecurityException("Unsupported .psmsbak format version: ${header.formatVersion}")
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
            SecretMemory.zeroize(kek)
            SecretMemory.zeroize(dek)
            SecretMemory.zeroize(privateKeysetBytes)
            SecretMemory.zeroize(normalizedRecovery)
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
