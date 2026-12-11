package com.mysmsapp.privatesms.core.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Enforces `SPEC.md` Section 5.1:
 * SQLCipher master key and Tink keyset wrapping keys MUST NOT be bound to biometric enrollment
 * or user authentication (`userAuthenticationRequired = false`), preventing permanent data loss
 * via `KeyPermanentlyInvalidatedException` when device biometrics change.
 */
object KeystoreMasterKeyPolicy {
    const val SQLCIPHER_WRAPPER_ALIAS = "privatesms_sqlcipher_master_key_v1"
    const val TINK_KEYSET_WRAPPER_ALIAS = "privatesms_tink_streaming_keyset_v1"

    data class KeyPolicyDescriptor(
        val alias: String,
        val keySizeBits: Int,
        val blockMode: String,
        val encryptionPadding: String,
        val userAuthenticationRequired: Boolean,
        val invalidatedByBiometricEnrollment: Boolean,
    )

    fun describePolicy(alias: String): KeyPolicyDescriptor =
        KeyPolicyDescriptor(
            alias = alias,
            keySizeBits = 256,
            blockMode = KeyProperties.BLOCK_MODE_GCM,
            encryptionPadding = KeyProperties.ENCRYPTION_PADDING_NONE,
            userAuthenticationRequired = false,
            invalidatedByBiometricEnrollment = false,
        )

    fun buildKeyGenParameterSpec(
        alias: String,
        preferStrongBox: Boolean = false,
    ): KeyGenParameterSpec {
        val policy = describePolicy(alias)
        val builder =
            KeyGenParameterSpec
                .Builder(
                    policy.alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setKeySize(policy.keySizeBits)
                .setBlockModes(policy.blockMode)
                .setEncryptionPaddings(policy.encryptionPadding)
                .setUserAuthenticationRequired(false)
                .setRandomizedEncryptionRequired(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setInvalidatedByBiometricEnrollment(false)
        }
        if (preferStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        return builder.build()
    }
}

/**
 * Abstraction for wrapping/unwrapping raw key material with AES-256-GCM so Android Keystore
 * is used on device while JVM/Robolectric tests can run deterministically without hardware Keystore.
 */
interface MasterKeyWrapper {
    fun wrap(
        plaintextKey: ByteArray,
        associatedData: ByteArray,
    ): ByteArray

    fun unwrap(
        wrappedBlob: ByteArray,
        associatedData: ByteArray,
    ): ByteArray
}

class AndroidKeystoreMasterKeyWrapper(
    private val alias: String = KeystoreMasterKeyPolicy.SQLCIPHER_WRAPPER_ALIAS,
) : MasterKeyWrapper {
    private val keyStoreType = "AndroidKeyStore"

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(keyStoreType).apply { load(null) }
        val existing = ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, keyStoreType)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                keyGenerator.init(KeystoreMasterKeyPolicy.buildKeyGenParameterSpec(alias, preferStrongBox = true))
                keyGenerator.generateKey()
            } else {
                keyGenerator.init(KeystoreMasterKeyPolicy.buildKeyGenParameterSpec(alias, preferStrongBox = false))
                keyGenerator.generateKey()
            }
        } catch (_: Exception) {
            // StrongBox may be unavailable on mid-range devices; fall back to TEE-backed Keystore.
            keyGenerator.init(KeystoreMasterKeyPolicy.buildKeyGenParameterSpec(alias, preferStrongBox = false))
            keyGenerator.generateKey()
        }
    }

    override fun wrap(
        plaintextKey: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        cipher.updateAAD(associatedData)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintextKey)
        return byteArrayOf(iv.size.toByte()) + iv + ciphertext
    }

    override fun unwrap(
        wrappedBlob: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        require(wrappedBlob.size > 13) { "Corrupted wrapped key blob." }
        val ivLength = wrappedBlob[0].toInt() and 0xFF
        val iv = wrappedBlob.copyOfRange(1, 1 + ivLength)
        val ciphertext = wrappedBlob.copyOfRange(1 + ivLength, wrappedBlob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(ciphertext)
    }
}

/**
 * Software AES-256-GCM key wrapper used solely in non-hardware JVM tests or fallback tests.
 */
class EphemeralAesGcmKeyWrapper(
    rawKeyBytes: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) },
) : MasterKeyWrapper {
    private val secretKey: SecretKey = javax.crypto.spec.SecretKeySpec(rawKeyBytes, "AES")
    private val secureRandom = SecureRandom()

    override fun wrap(
        plaintextKey: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        cipher.updateAAD(associatedData)
        val ciphertext = cipher.doFinal(plaintextKey)
        return byteArrayOf(iv.size.toByte()) + iv + ciphertext
    }

    override fun unwrap(
        wrappedBlob: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        require(wrappedBlob.size > 13) { "Corrupted wrapped key blob." }
        val ivLength = wrappedBlob[0].toInt() and 0xFF
        val iv = wrappedBlob.copyOfRange(1, 1 + ivLength)
        val ciphertext = wrappedBlob.copyOfRange(1 + ivLength, wrappedBlob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(ciphertext)
    }
}

/**
 * Manages the random 256-bit SQLCipher database encryption key persisted in app-private storage
 * wrapped by [MasterKeyWrapper] (Android Keystore AES-256-GCM in production).
 */
class SqlCipherPassphraseManager(
    private val storageDirectory: File,
    private val keyWrapper: MasterKeyWrapper,
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    private val wrappedKeyFile = File(storageDirectory, "sqlcipher_db_key_v1.bin")
    private val associatedData = "privatesms:sqlcipher:db-key:v1".encodeToByteArray()

    @Synchronized
    fun getOrCreateDatabaseKey(): ByteArray {
        if (!storageDirectory.exists() && !storageDirectory.mkdirs()) {
            throw IllegalStateException("Unable to create key storage directory.")
        }
        if (wrappedKeyFile.exists()) {
            return keyWrapper.unwrap(wrappedKeyFile.readBytes(), associatedData)
        }
        val rawKey = ByteArray(32).also { secureRandom.nextBytes(it) }
        val wrapped = keyWrapper.wrap(rawKey, associatedData)
        val tempFile = File(storageDirectory, "sqlcipher_db_key_v1.bin.tmp")
        tempFile.outputStream().use { fos ->
            fos.write(wrapped)
            fos.flush()
            fos.fd.sync()
        }
        if (!tempFile.renameTo(wrappedKeyFile)) {
            tempFile.copyTo(wrappedKeyFile, overwrite = true)
            tempFile.delete()
        }
        return rawKey
    }
}
