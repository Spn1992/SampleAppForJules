package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Authentication gate for Private Conversations (`VAULT_OWNED` UI access), completely decoupled
 * from the SQLCipher database key and Tink attachment keyset (`SPEC.md` Sections 4.15 & 5.1).
 *
 * PINs are stored solely as salted PBKDF2-HMAC-SHA256 (>= 600,000 iterations) hashes with
 * progressive throttling on failed attempts.
 */
class VaultAuthSessionManager(
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val inactivityTimeoutMillis: Long = 5L * 60L * 1000L,
    private val pbkdf2Iterations: Int = 600_000,
) {
    private val secureRandom = SecureRandom()
    private var storedSalt: ByteArray? = null
    private var storedPinHash: ByteArray? = null
    private var failedAttempts: Int = 0
    private var throttledUntilMillis: Long = 0L
    private var lastActivityMillis: Long = 0L

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private val _biometricLockEnabled = MutableStateFlow(true)
    val biometricLockEnabled: StateFlow<Boolean> = _biometricLockEnabled.asStateFlow()

    fun configureVaultPin(pin: CharArray) {
        require(pin.size >= 4) { "Vault PIN must be at least 4 digits." }
        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        storedSalt = salt
        storedPinHash = derivePinHash(pin, salt)
        failedAttempts = 0
        throttledUntilMillis = 0L
    }

    fun unlockWithBiometricSuccess() {
        failedAttempts = 0
        throttledUntilMillis = 0L
        lastActivityMillis = clockMillis()
        _isUnlocked.value = true
    }

    fun unlockWithPin(pin: CharArray): Boolean {
        val now = clockMillis()
        if (now < throttledUntilMillis) return false
        val salt = storedSalt ?: return false
        val expected = storedPinHash ?: return false
        val candidate = derivePinHash(pin, salt)
        val matched = MessageDigest.isEqual(expected, candidate)
        if (matched) {
            failedAttempts = 0
            throttledUntilMillis = 0L
            lastActivityMillis = now
            _isUnlocked.value = true
        } else {
            failedAttempts += 1
            val backoffSeconds = (1L shl failedAttempts.coerceAtMost(6))
            throttledUntilMillis = now + backoffSeconds * 1000L
            _isUnlocked.value = false
        }
        return matched
    }

    fun onUserInteraction() {
        val now = clockMillis()
        if (_isUnlocked.value && now - lastActivityMillis > inactivityTimeoutMillis) {
            lockSession()
        } else if (_isUnlocked.value) {
            lastActivityMillis = now
        }
    }

    fun checkAutoLockOnTimeout() {
        val now = clockMillis()
        if (_isUnlocked.value && now - lastActivityMillis >= inactivityTimeoutMillis) {
            lockSession()
        }
    }

    fun lockSession() {
        _isUnlocked.value = false
    }

    private fun derivePinHash(pin: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin, salt, pbkdf2Iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
