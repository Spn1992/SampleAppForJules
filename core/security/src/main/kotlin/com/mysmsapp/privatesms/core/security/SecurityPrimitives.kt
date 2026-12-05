package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Provides a 256-bit random SQLCipher key wrapped by an Android Keystore AES-256-GCM master key.
 * Per Spec Section 5.1(2), the master key is NEVER bound to biometric enrollment (`setUserAuthenticationRequired(false)`)
 * to prevent `KeyPermanentlyInvalidatedException` and permanent user database loss.
 */
interface DatabaseKeyProvider {
    fun getOrCreatePassphrase(): ByteArray
}

class KeystoreDatabaseKeyProvider(
    private val context: Context,
    private val logger: PrivacySafeLogger = PrivacySafeLogger()
) : DatabaseKeyProvider {

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    @Synchronized
    override fun getOrCreatePassphrase(): ByteArray {
        val existingIvB64 = prefs.getString(KEY_WRAPPED_IV, null)
        val existingCipherB64 = prefs.getString(KEY_WRAPPED_CIPHERTEXT, null)
        val masterKey = getOrCreateMasterKey()

        if (existingIvB64 != null && existingCipherB64 != null) {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            val iv = Base64.decode(existingIvB64, Base64.NO_WRAP)
            val wrapped = Base64.decode(existingCipherB64, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(wrapped)
        }

        val rawPassphrase = ByteArray(PASSPHRASE_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val wrapped = cipher.doFinal(rawPassphrase)
        prefs.edit()
            .putString(KEY_WRAPPED_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(KEY_WRAPPED_CIPHERTEXT, Base64.encodeToString(wrapped, Base64.NO_WRAP))
            .commit()

        logger.i(TAG, "db_key_initialized")
        return rawPassphrase
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val TAG = "KeystoreDbKeyProvider"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "mysmsapp_sqlcipher_wrap_v1"
        private const val PREFS_NAME = "mysmsapp_keystore_wrapped_db"
        private const val KEY_WRAPPED_IV = "wrapped_iv_v1"
        private const val KEY_WRAPPED_CIPHERTEXT = "wrapped_ct_v1"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PASSPHRASE_BYTES = 32
    }
}

/**
 * Best-effort secure file deleter for temporary staged MMS PDU files in private cache (Spec Section 5.1.6).
 * Overwrites file contents with zeros and flushes to storage prior to unlinking. Note that flash wear-leveling
 * (UFS/eMMC FTL) limits physical block erasure guarantees, which Android mitigates via File-Based Encryption (FBE).
 */
object SecureFileDeleter {
    private const val ZERO_CHUNK_SIZE = 4096

    fun wipeAndDelete(file: File): Boolean {
        if (!file.exists()) return true
        if (file.isFile) {
            runCatching {
                val length = file.length()
                if (length > 0L) {
                    RandomAccessFile(file, "rws").use { raf ->
                        val zeros = ByteArray(ZERO_CHUNK_SIZE)
                        var remaining = length
                        raf.seek(0L)
                        while (remaining > 0L) {
                            val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
                            raf.write(zeros, 0, toWrite)
                            remaining -= toWrite
                        }
                        raf.fd.sync()
                    }
                }
            }
        }
        return file.delete() || !file.exists()
    }
}
