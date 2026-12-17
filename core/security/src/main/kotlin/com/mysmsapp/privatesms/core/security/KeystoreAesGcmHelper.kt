package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Shared validation for non-biometric AES-256-GCM wrapping key policies across `:core:security`.
 */
internal fun validateNonBiometricAesGcmPolicy(
    userAuthenticationRequired: Boolean,
    keySizeBits: Int,
    gcmTagLengthBits: Int,
    domainLabel: String,
) {
    require(!userAuthenticationRequired) {
        "$domainLabel MUST NOT require user authentication or biometric enrollment."
    }
    require(keySizeBits == 256) {
        "$domainLabel requires 256-bit AES-GCM."
    }
    require(gcmTagLengthBits == 128) {
        "AES-GCM authentication tag must be 128 bits."
    }
}

/**
 * Shared Android Keystore AES-256-GCM wrapping key lookup and generation helper with
 * StrongBox-to-TEE fallback and optional JVM fallback for headless unit tests.
 */
internal object KeystoreAesGcmHelper {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    fun getOrCreateWrappingKey(
        alias: String,
        keySizeBits: Int = 256,
        preferStrongBoxWhenAvailable: Boolean = true,
        context: Context? = null,
        allowJvmFallback: Boolean = false,
    ): SecretKey {
        require(keySizeBits == 256) {
            "Android Keystore AES-GCM wrapping key requires 256-bit key size."
        }
        val keyStore =
            if (allowJvmFallback) {
                runCatching {
                    KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                }.getOrNull()
            } else {
                KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            }

        if (keyStore == null) {
            return KeyGenerator
                .getInstance("AES")
                .apply { init(keySizeBits) }
                .generateKey()
        }

        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) {
            return existing
        }

        return generateWithStrongBoxFallback(
            alias = alias,
            preferStrongBoxWhenAvailable = preferStrongBoxWhenAvailable,
            context = context,
        )
    }

    fun getExistingWrappingKey(alias: String): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    fun createWrappingKey(
        alias: String,
        keySizeBits: Int = 256,
        preferStrongBoxWhenAvailable: Boolean = true,
        context: Context? = null,
    ): SecretKey {
        require(keySizeBits == 256) {
            "Android Keystore AES-GCM wrapping key requires 256-bit key size."
        }
        return generateWithStrongBoxFallback(
            alias = alias,
            preferStrongBoxWhenAvailable = preferStrongBoxWhenAvailable,
            context = context,
        )
    }

    fun deleteWrappingKey(alias: String): Boolean {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(alias)) {
            return false
        }
        keyStore.deleteEntry(alias)
        return true
    }

    private fun generateWithStrongBoxFallback(
        alias: String,
        preferStrongBoxWhenAvailable: Boolean,
        context: Context?,
    ): SecretKey {
        val canTryStrongBox =
            preferStrongBoxWhenAvailable &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                (context == null || context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE))

        if (canTryStrongBox) {
            runCatching { return generateAndroidKeystoreKey(alias, preferStrongBox = true) }
        }
        return generateAndroidKeystoreKey(alias, preferStrongBox = false)
    }

    private fun generateAndroidKeystoreKey(
        alias: String,
        preferStrongBox: Boolean,
    ): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        keyGenerator.init(
            KeystoreMasterKeyPolicy.buildKeyGenParameterSpec(
                alias = alias,
                preferStrongBox = preferStrongBox,
            ),
        )
        return keyGenerator.generateKey()
    }
}
