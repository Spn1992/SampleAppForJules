package com.mysmsapp.privatesms.core.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thrown when an encrypted backup is requested while no backup passphrase is unlocked in memory.
 */
class BackupPassphraseRequiredException(
    message: String = "Backup passphrase is locked; interactive unlock is required.",
) : IllegalStateException(message)

/**
 * Result of attempting to wrap or unwrap an in-memory session passphrase via the optional
 * biometric-gated Android Keystore slot.
 */
sealed interface BiometricUnlockResult {
    data class Unlocked(val passphraseChars: CharArray) : BiometricUnlockResult
    data object InvalidatedFallbackRequired : BiometricUnlockResult
    data object Unavailable : BiometricUnlockResult
    data class Failed(val reason: String) : BiometricUnlockResult
}

/**
 * Immutable snapshot of the in-memory backup passphrase session state (contains zero secret bytes).
 */
data class BackupSessionState(
    val isUnlocked: Boolean = false,
    val hasBiometricSlot: Boolean = false,
    val biometricInvalidated: Boolean = false,
)

/**
 * Optional biometric-gated Android Keystore vault that wraps a backup passphrase strictly in
 * volatile process memory (never written to disk or SharedPreferences).
 *
 * Uses a dedicated Keystore alias with `setUserAuthenticationRequired(true)`, completely separate
 * from the non-biometric SQLCipher database master key (`privatesms_sqlcipher_wrapping_key_v1`).
 */
interface BiometricPassphraseVault {
    fun hasWrappedSlot(): Boolean
    fun createEncryptCipher(): Cipher?
    fun createDecryptCipher(): Cipher?
    fun wrapPassphrase(passphrase: CharArray, authenticatedCipher: Cipher? = null): Boolean
    fun unwrapPassphrase(authenticatedCipher: Cipher? = null): BiometricUnlockResult
    fun clearSlot()
}

@Singleton
class AndroidKeystoreBiometricPassphraseVault @Inject constructor() : BiometricPassphraseVault {

    private val lock = Any()
    private var wrappedEnvelope: ByteArray? = null
    private var wrappedIv: ByteArray? = null

    override fun hasWrappedSlot(): Boolean = synchronized(lock) {
        wrappedEnvelope != null && wrappedIv != null
    }

    override fun createEncryptCipher(): Cipher? = synchronized(lock) {
        try {
            val key = getOrCreateBiometricKey()
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, key)
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            handleInvalidatedKeyLocked()
            null
        } catch (_: InvalidKeyException) {
            handleInvalidatedKeyLocked()
            null
        } catch (_: Exception) {
            null
        }
    }

    override fun createDecryptCipher(): Cipher? = synchronized(lock) {
        val iv = wrappedIv ?: return null
        try {
            val key = getExistingBiometricKey() ?: return null
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            handleInvalidatedKeyLocked()
            null
        } catch (_: InvalidKeyException) {
            handleInvalidatedKeyLocked()
            null
        } catch (_: Exception) {
            null
        }
    }

    override fun wrapPassphrase(
        passphrase: CharArray,
        authenticatedCipher: Cipher?,
    ): Boolean = synchronized(lock) {
        if (passphrase.isEmpty()) return false
        val utf8Bytes = SecretMemory.charArrayToUtf8Bytes(passphrase)
        try {
            val cipher = authenticatedCipher ?: createEncryptCipher() ?: return false
            val ciphertext = cipher.doFinal(utf8Bytes)
            val iv = cipher.iv ?: return false
            clearEnvelopeLocked()
            wrappedIv = iv.copyOf()
            wrappedEnvelope = ciphertext
            true
        } catch (_: KeyPermanentlyInvalidatedException) {
            handleInvalidatedKeyLocked()
            false
        } catch (_: InvalidKeyException) {
            handleInvalidatedKeyLocked()
            false
        } catch (_: Exception) {
            false
        } finally {
            SecretMemory.zeroize(utf8Bytes)
        }
    }

    override fun unwrapPassphrase(authenticatedCipher: Cipher?): BiometricUnlockResult = synchronized(lock) {
        val ciphertext = wrappedEnvelope ?: return BiometricUnlockResult.Unavailable
        val iv = wrappedIv ?: return BiometricUnlockResult.Unavailable
        var decryptedBytes: ByteArray? = null
        try {
            val cipher = authenticatedCipher ?: run {
                val key = getExistingBiometricKey() ?: return BiometricUnlockResult.Unavailable
                Cipher.getInstance(TRANSFORMATION).apply {
                    init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                }
            }
            decryptedBytes = cipher.doFinal(ciphertext)
            val chars = utf8BytesToCharArray(decryptedBytes)
            BiometricUnlockResult.Unlocked(chars)
        } catch (_: KeyPermanentlyInvalidatedException) {
            handleInvalidatedKeyLocked()
            BiometricUnlockResult.InvalidatedFallbackRequired
        } catch (_: InvalidKeyException) {
            handleInvalidatedKeyLocked()
            BiometricUnlockResult.InvalidatedFallbackRequired
        } catch (_: UnrecoverableKeyException) {
            handleInvalidatedKeyLocked()
            BiometricUnlockResult.InvalidatedFallbackRequired
        } catch (_: KeyStoreException) {
            handleInvalidatedKeyLocked()
            BiometricUnlockResult.InvalidatedFallbackRequired
        } catch (e: Exception) {
            BiometricUnlockResult.Failed(e.message ?: "Biometric unlock failed")
        } finally {
            SecretMemory.zeroize(decryptedBytes)
        }
    }

    override fun clearSlot() = synchronized(lock) {
        clearEnvelopeLocked()
    }

    private fun handleInvalidatedKeyLocked() {
        clearEnvelopeLocked()
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(BIOMETRIC_KEYSTORE_ALIAS)) {
                keyStore.deleteEntry(BIOMETRIC_KEYSTORE_ALIAS)
            }
        }
    }

    private fun clearEnvelopeLocked() {
        SecretMemory.zeroize(wrappedEnvelope)
        SecretMemory.zeroize(wrappedIv)
        wrappedEnvelope = null
        wrappedIv = null
    }

    private fun getExistingBiometricKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(BIOMETRIC_KEYSTORE_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateBiometricKey(): SecretKey {
        getExistingBiometricKey()?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val specBuilder = KeyGenParameterSpec.Builder(
            BIOMETRIC_KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            specBuilder.setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_BIOMETRIC_STRONG,
            )
        } else {
            @Suppress("DEPRECATION")
            specBuilder.setUserAuthenticationValidityDurationSeconds(-1)
        }

        keyGenerator.init(specBuilder.build())
        return keyGenerator.generateKey()
    }

    private fun utf8BytesToCharArray(bytes: ByteArray): CharArray {
        val charBuffer = Charsets.UTF_8.decode(ByteBuffer.wrap(bytes))
        return CharArray(charBuffer.remaining()).also { dst ->
            charBuffer.get(dst)
        }
    }

    companion object {
        const val BIOMETRIC_KEYSTORE_ALIAS = "privatesms_backup_biometric_slot_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Session-scoped in-memory holder for the user's backup passphrase and ephemeral recovery key.
 *
 * Security invariants:
 * - Never writes passphrases or recovery keys to SharedPreferences or any file on disk.
 * - Zeroizes `CharArray` buffers via [SecretMemory.zeroize] on clear, app backgrounding, or timeout.
 * - Optionally delegates to [BiometricPassphraseVault] with graceful fallback on
 *   [KeyPermanentlyInvalidatedException].
 */
@Singleton
class BackupPassphraseSession(
    private val biometricVault: BiometricPassphraseVault? = null,
    private val timeoutMs: Long = DEFAULT_SESSION_TIMEOUT_MS,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) {
    @Inject
    constructor(
        biometricVault: BiometricPassphraseVault,
    ) : this(
        biometricVault = biometricVault,
        timeoutMs = DEFAULT_SESSION_TIMEOUT_MS,
        clockEpochMs = { System.currentTimeMillis() },
    )

    private val lock = Any()
    private var activePassphrase: CharArray? = null
    private var activeRecoveryKey: CharArray? = null
    private var lastAccessedEpochMs: Long? = null
    private var biometricInvalidated: Boolean = false

    private val _sessionState = MutableStateFlow(
        BackupSessionState(
            hasBiometricSlot = biometricVault?.hasWrappedSlot() == true,
        ),
    )
    val sessionState: StateFlow<BackupSessionState> = _sessionState.asStateFlow()

    fun unlockWithPassphrase(
        passphrase: CharArray,
        recoveryKey: CharArray? = null,
    ) = synchronized(lock) {
        require(passphrase.isNotEmpty()) { "Backup passphrase must not be empty" }
        zeroizeActiveSecretsLocked()
        activePassphrase = passphrase.copyOf()
        activeRecoveryKey = recoveryKey?.takeIf { it.isNotEmpty() }?.copyOf()
            ?: RecoveryKeyGenerator.generatePrintableRecoveryKey().toCharArray()
        lastAccessedEpochMs = clockEpochMs()
        biometricInvalidated = false
        publishStateLocked()
    }

    fun isUnlocked(): Boolean = synchronized(lock) {
        if (isExpiredLocked()) {
            zeroizeActiveSecretsLocked()
            publishStateLocked()
            return false
        }
        activePassphrase != null
    }

    fun copyPassphraseChars(): CharArray? = synchronized(lock) {
        if (isExpiredLocked()) {
            zeroizeActiveSecretsLocked()
            publishStateLocked()
            return null
        }
        val current = activePassphrase ?: return null
        lastAccessedEpochMs = clockEpochMs()
        current.copyOf()
    }

    fun copyRecoveryKeyString(): String? = synchronized(lock) {
        if (isExpiredLocked()) {
            zeroizeActiveSecretsLocked()
            publishStateLocked()
            return null
        }
        val current = activeRecoveryKey ?: return null
        lastAccessedEpochMs = clockEpochMs()
        String(current)
    }

    fun enableBiometricSlot(
        passphrase: CharArray,
        authenticatedCipher: Cipher? = null,
    ): Boolean = synchronized(lock) {
        val vault = biometricVault ?: return false
        val wrapped = vault.wrapPassphrase(passphrase, authenticatedCipher)
        if (!wrapped) {
            biometricInvalidated = true
        }
        publishStateLocked()
        wrapped
    }

    fun unlockWithBiometric(authenticatedCipher: Cipher? = null): BiometricUnlockResult = synchronized(lock) {
        val vault = biometricVault ?: return BiometricUnlockResult.Unavailable
        when (val result = vault.unwrapPassphrase(authenticatedCipher)) {
            is BiometricUnlockResult.Unlocked -> {
                try {
                    zeroizeActiveSecretsLocked()
                    activePassphrase = result.passphraseChars.copyOf()
                    activeRecoveryKey = RecoveryKeyGenerator.generatePrintableRecoveryKey().toCharArray()
                    lastAccessedEpochMs = clockEpochMs()
                    biometricInvalidated = false
                    publishStateLocked()
                    result
                } finally {
                    SecretMemory.zeroize(result.passphraseChars)
                }
            }
            BiometricUnlockResult.InvalidatedFallbackRequired -> {
                vault.clearSlot()
                biometricInvalidated = true
                publishStateLocked()
                result
            }
            BiometricUnlockResult.Unavailable,
            is BiometricUnlockResult.Failed,
            -> {
                publishStateLocked()
                result
            }
        }
    }

    fun onAppBackgrounded() {
        clear()
    }

    fun clear() = synchronized(lock) {
        zeroizeActiveSecretsLocked()
        publishStateLocked()
    }

    fun clearIncludingBiometricSlot() = synchronized(lock) {
        zeroizeActiveSecretsLocked()
        biometricVault?.clearSlot()
        biometricInvalidated = false
        publishStateLocked()
    }

    private fun isExpiredLocked(): Boolean {
        val lastAccess = lastAccessedEpochMs ?: return false
        return (clockEpochMs() - lastAccess) >= timeoutMs
    }

    private fun zeroizeActiveSecretsLocked() {
        SecretMemory.zeroize(activePassphrase)
        SecretMemory.zeroize(activeRecoveryKey)
        activePassphrase = null
        activeRecoveryKey = null
        lastAccessedEpochMs = null
    }

    private fun publishStateLocked() {
        _sessionState.value = BackupSessionState(
            isUnlocked = activePassphrase != null,
            hasBiometricSlot = biometricVault?.hasWrappedSlot() == true,
            biometricInvalidated = biometricInvalidated,
        )
    }

    companion object {
        const val DEFAULT_SESSION_TIMEOUT_MS: Long = 5 * 60 * 1000L
    }
}
