package com.mysmsapp.privatesms.core.security

import android.content.Context
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.subtle.AesGcmJce
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Passphrase-wrapped and recovery-key-wrapped Tink hybrid private keyset metadata.
 *
 * Neither the passphrase, recovery key, nor plaintext private key is stored here; this bundle
 * is embedded inside every `.psmsbak` v2 archive header so archives are self-contained and
 * restorable on a brand new device using only the user passphrase or printable recovery key.
 */
@Serializable
data class WrappedHybridPrivateKeyBundle(
    val hybridAlgorithm: String = HybridBackupKeyCodec.HYBRID_ALGORITHM_HPKE_X25519_AES_256_GCM,
    val kdfSpec: KdfSpec,
    val passphraseSaltBase64: String,
    val wrappedPrivateKeyPassphraseBase64: String,
    val recoverySaltBase64: String,
    val wrappedPrivateKeyRecoveryBase64: String,
    val recoveryKdfAlgorithm: String = HybridBackupKeyCodec.RECOVERY_KDF_HKDF_SHA256,
    val bundleId: String = UUID.randomUUID().toString(),
)

/**
 * One-time output of backup hybrid key setup.
 * [printableRecoveryKey] must be displayed once to the user and never persisted on disk.
 */
data class HybridBackupSetupResult(
    val publicKeysetBytes: ByteArray,
    val wrappedPrivateKeyBundle: WrappedHybridPrivateKeyBundle,
    val printableRecoveryKey: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HybridBackupSetupResult) return false
        return publicKeysetBytes.contentEquals(other.publicKeysetBytes) &&
            wrappedPrivateKeyBundle == other.wrappedPrivateKeyBundle &&
            printableRecoveryKey == other.printableRecoveryKey
    }

    override fun hashCode(): Int {
        var result = publicKeysetBytes.contentHashCode()
        result = 31 * result + wrappedPrivateKeyBundle.hashCode()
        result = 31 * result + printableRecoveryKey.hashCode()
        return result
    }
}

/**
 * Google Tink hybrid encryption helper for unattended backups.
 *
 * Uses only Tink's [com.google.crypto.tink.hybrid.HybridConfig] HPKE (`DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM`)
 * and `AesGcmJce` primitives — zero custom cryptography.
 */
object HybridBackupKeyCodec {
    const val HYBRID_KEY_TEMPLATE_NAME = "DHKEM_X25519_HKDF_SHA256_HKDF_SHA256_AES_256_GCM"
    const val HYBRID_ALGORITHM_HPKE_X25519_AES_256_GCM = "TINK_HPKE_X25519_HKDF_SHA256_AES_256_GCM"
    const val RECOVERY_KDF_HKDF_SHA256 = PsmsbakHeader.RECOVERY_KDF_HKDF_SHA256

    private val secureRandom = SecureRandom()

    internal val PASSPHRASE_PRIVKEY_AAD =
        "psmsbak-v2-privkey-slot-passphrase".toByteArray(StandardCharsets.US_ASCII)
    internal val RECOVERY_PRIVKEY_AAD =
        "psmsbak-v2-privkey-slot-recovery".toByteArray(StandardCharsets.US_ASCII)
    internal val HYBRID_DEK_CONTEXT_INFO =
        "psmsbak-v2-dek-hybrid-wrap".toByteArray(StandardCharsets.US_ASCII)

    /**
     * Generates a fresh Tink hybrid key pair, wraps the private keyset under both [passphrase]
     * and a freshly generated printable recovery key, and zeroizes all intermediate secrets.
     *
     * Note: callers are responsible for zeroizing [passphrase] via [SecretMemory.zeroize] when done,
     * or setting [zeroizePassphrase] to `true` to zeroize it immediately after key derivation.
     */
    fun generateAndWrapKeyPair(
        passphrase: CharArray,
        printableRecoveryKey: String = RecoveryKey.generate().printableCode,
        kdfSpec: KdfSpec = KdfSpec(),
        zeroizePassphrase: Boolean = false,
        keyDerivation: BackupKeyDerivation = BackupKeyDerivation(),
    ): HybridBackupSetupResult {
        require(passphrase.isNotEmpty()) { "Backup passphrase must not be empty" }
        TinkInitializer.ensureRegistered()

        val privateHandle = KeysetHandle.generateNew(KeyTemplates.get(HYBRID_KEY_TEMPLATE_NAME))
        val publicHandle = privateHandle.publicKeysetHandle
        val publicKeysetBytes = TinkProtoKeysetFormat.serializeKeysetWithoutSecret(publicHandle)
        val privateKeysetBytes = TinkProtoKeysetFormat.serializeKeyset(
            privateHandle,
            InsecureSecretKeyAccess.get(),
        )

        val bundleUuid = UUID.randomUUID()
        val parsedRecovery = RecoveryKey.parse(printableRecoveryKey)

        val passphraseSalt = ByteArray(BackupKeyDerivation.SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val recoverySalt = ByteArray(BackupKeyDerivation.SALT_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        var passphraseKek: ByteArray? = null
        var recoveryKek: ByteArray? = null

        try {
            val effectiveSpec: KdfSpec
            if (kdfSpec.algorithm == KdfAlgorithm.ARGON2ID) {
                val derived = keyDerivation.deriveNewSlot1PassphraseKek(
                    passphrase = passphrase,
                    salt = passphraseSalt,
                    argon2Config = Argon2idConfig(
                        memoryKiB = kdfSpec.argon2MemoryKiB,
                        iterations = kdfSpec.argon2Iterations,
                        parallelism = kdfSpec.argon2Parallelism,
                    ),
                )
                passphraseKek = derived.kekBytes
                effectiveSpec = when (derived.kdfSpec.algorithm) {
                    Slot1KdfAlgorithm.ARGON2ID_V13 -> KdfSpec(
                        algorithm = KdfAlgorithm.ARGON2ID,
                        argon2MemoryKiB = derived.kdfSpec.memoryKiB,
                        argon2Iterations = derived.kdfSpec.iterations,
                        argon2Parallelism = derived.kdfSpec.parallelism,
                    )
                    Slot1KdfAlgorithm.PBKDF2_HMAC_SHA256 -> KdfSpec(
                        algorithm = KdfAlgorithm.PBKDF2_HMAC_SHA256,
                        pbkdf2Iterations = derived.kdfSpec.iterations,
                    )
                }
            } else {
                passphraseKek = keyDerivation.deriveSlot1KekFromHeader(
                    passphrase = passphrase,
                    salt = passphraseSalt,
                    spec = kdfSpec.toSlot1KdfSpec(),
                )
                effectiveSpec = kdfSpec
            }
            if (zeroizePassphrase) {
                SecretMemory.zeroize(passphrase)
            }
            recoveryKek = keyDerivation.deriveSlot2RecoveryKek(parsedRecovery, recoverySalt, bundleUuid)

            val wrappedPrivatePassphrase = AesGcmJce(passphraseKek)
                .encrypt(privateKeysetBytes, PASSPHRASE_PRIVKEY_AAD)
            val wrappedPrivateRecovery = AesGcmJce(recoveryKek)
                .encrypt(privateKeysetBytes, RECOVERY_PRIVKEY_AAD)

            val encoder = Base64.getEncoder()
            val bundle = WrappedHybridPrivateKeyBundle(
                hybridAlgorithm = HYBRID_ALGORITHM_HPKE_X25519_AES_256_GCM,
                kdfSpec = effectiveSpec,
                passphraseSaltBase64 = encoder.encodeToString(passphraseSalt),
                wrappedPrivateKeyPassphraseBase64 = encoder.encodeToString(wrappedPrivatePassphrase),
                recoverySaltBase64 = encoder.encodeToString(recoverySalt),
                wrappedPrivateKeyRecoveryBase64 = encoder.encodeToString(wrappedPrivateRecovery),
                recoveryKdfAlgorithm = RECOVERY_KDF_HKDF_SHA256,
                bundleId = bundleUuid.toString(),
            )
            return HybridBackupSetupResult(
                publicKeysetBytes = publicKeysetBytes,
                wrappedPrivateKeyBundle = bundle,
                printableRecoveryKey = printableRecoveryKey,
            )
        } finally {
            SecretMemory.zeroize(privateKeysetBytes)
            SecretMemory.zeroize(passphraseKek)
            SecretMemory.zeroize(recoveryKek)
            if (zeroizePassphrase) {
                SecretMemory.zeroize(passphrase)
            }
        }
    }

    /**
     * Wraps a random per-archive DEK using only the stored Tink hybrid public keyset.
     */
    fun wrapDekWithPublicKey(
        dek: ByteArray,
        publicKeysetBytes: ByteArray,
    ): ByteArray {
        TinkInitializer.ensureRegistered()
        val publicHandle = try {
            TinkProtoKeysetFormat.parseKeysetWithoutSecret(publicKeysetBytes)
        } catch (e: Exception) {
            throw GeneralSecurityException("Invalid Tink hybrid public keyset", e)
        }
        val hybridEncrypt = publicHandle.getPrimitive(
            RegistryConfiguration.get(),
            HybridEncrypt::class.java,
        )
        return hybridEncrypt.encrypt(dek, HYBRID_DEK_CONTEXT_INFO)
    }

    /**
     * Unwraps a per-archive DEK using the decrypted Tink hybrid private keyset.
     */
    fun unwrapDekWithPrivateKey(
        wrappedDek: ByteArray,
        privateKeysetBytes: ByteArray,
    ): ByteArray {
        TinkInitializer.ensureRegistered()
        val privateHandle = try {
            TinkProtoKeysetFormat.parseKeyset(
                privateKeysetBytes,
                InsecureSecretKeyAccess.get(),
            )
        } catch (e: Exception) {
            throw GeneralSecurityException("Invalid Tink hybrid private keyset", e)
        }
        val hybridDecrypt = privateHandle.getPrimitive(
            RegistryConfiguration.get(),
            HybridDecrypt::class.java,
        )
        return hybridDecrypt.decrypt(wrappedDek, HYBRID_DEK_CONTEXT_INFO)
    }
}

/**
 * Storage contract for unattended hybrid backup public keyset and passphrase-wrapped private key bundle.
 * Implementations MUST NEVER persist plaintext passphrases, recovery keys, or unencrypted private keys.
 */
interface HybridBackupPublicKeyStore {
    fun hasConfiguredKeys(): Boolean
    fun readPublicKeysetBytes(): ByteArray?
    fun readWrappedPrivateKeyBundle(): WrappedHybridPrivateKeyBundle?
    fun savePublicKeyAndWrappedBundle(
        publicKeysetBytes: ByteArray,
        wrappedBundle: WrappedHybridPrivateKeyBundle,
    )
    fun clearAll()
}

/**
 * Stores only the Tink hybrid public keyset and passphrase/recovery-wrapped private key bundle
 * inside [Context.getNoBackupFilesDir] so Android Backup/Auto-Backup never extracts them and
 * no plaintext decryption material exists on disk.
 */
@Singleton
class NoBackupDirHybridKeyStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : HybridBackupPublicKeyStore {

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun publicKeyFile(): File = File(context.noBackupFilesDir, PUBLIC_KEYSET_FILE_NAME)
    private fun wrappedBundleFile(): File = File(context.noBackupFilesDir, WRAPPED_BUNDLE_FILE_NAME)

    override fun hasConfiguredKeys(): Boolean = synchronized(lock) {
        publicKeyFile().isFile && wrappedBundleFile().isFile
    }

    override fun readPublicKeysetBytes(): ByteArray? = synchronized(lock) {
        val file = publicKeyFile()
        if (!file.isFile) return null
        file.readBytes().takeIf { it.isNotEmpty() }
    }

    override fun readWrappedPrivateKeyBundle(): WrappedHybridPrivateKeyBundle? = synchronized(lock) {
        val file = wrappedBundleFile()
        if (!file.isFile) return null
        runCatching {
            json.decodeFromString<WrappedHybridPrivateKeyBundle>(file.readText(StandardCharsets.UTF_8))
        }.getOrNull()
    }

    override fun savePublicKeyAndWrappedBundle(
        publicKeysetBytes: ByteArray,
        wrappedBundle: WrappedHybridPrivateKeyBundle,
    ) = synchronized(lock) {
        require(publicKeysetBytes.isNotEmpty()) { "Public keyset bytes must not be empty" }
        context.noBackupFilesDir.mkdirs()
        writeAtomically(publicKeyFile(), publicKeysetBytes)
        writeAtomically(
            wrappedBundleFile(),
            json.encodeToString(wrappedBundle).toByteArray(StandardCharsets.UTF_8),
        )
    }

    override fun clearAll() = synchronized(lock) {
        publicKeyFile().delete()
        wrappedBundleFile().delete()
        Unit
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    companion object {
        const val PUBLIC_KEYSET_FILE_NAME = "backup_hybrid_public_keyset.pb"
        const val WRAPPED_BUNDLE_FILE_NAME = "backup_hybrid_wrapped_privkey_bundle.json"
    }
}
