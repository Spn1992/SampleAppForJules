package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Authentication gate for Private Conversations (`VAULT_OWNED` UI access), completely decoupled
 * from the SQLCipher database key and Tink attachment keyset (`SPEC.md` Sections 4.15 & 5.1).
 *
 * PINs are stored solely as salted PBKDF2-HMAC-SHA256 (>= 600,000 iterations) hashes with
 * progressive throttling on failed attempts, persisted via Keystore-wrapped Tink AEAD in
 * `noBackupFilesDir`.
 */
@Singleton
class VaultAuthSessionManager(
    private val pinStore: VaultPinStore = InMemoryVaultPinStore(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val inactivityTimeoutMillis: Long = DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    private val pbkdf2Iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
) {
    @Inject
    constructor(
        pinStore: VaultPinStore,
    ) : this(
        pinStore = pinStore,
        clockMillis = { System.currentTimeMillis() },
        inactivityTimeoutMillis = DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
        pbkdf2Iterations = DEFAULT_PBKDF2_ITERATIONS,
    )

    private val lock = Any()
    private val secureRandom = SecureRandom()
    private var storedSalt: ByteArray? = null
    private var storedPinHash: ByteArray? = null
    private var storedIterations: Int = pbkdf2Iterations
    private var failedAttemptsCount: Int = 0
    private var throttledUntilMs: Long = 0L
    private var vaultLastActivityMillis: Long = 0L
    private var appLastActivityMillis: Long = 0L
    private var persistedAppLockEnabled: Boolean = false
    private var persistedReadError: Boolean = false
    private var pinConfigurationAuthorized: Boolean = false

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private val _biometricLockEnabled = MutableStateFlow(true)
    val biometricLockEnabled: StateFlow<Boolean> = _biometricLockEnabled.asStateFlow()

    private val _isPinConfigured = MutableStateFlow(false)
    val isPinConfigured: StateFlow<Boolean> = _isPinConfigured.asStateFlow()

    private val _hasPinStorageReadError = MutableStateFlow(false)
    val hasPinStorageReadError: StateFlow<Boolean> = _hasPinStorageReadError.asStateFlow()

    private val _failedAttempts = MutableStateFlow(0)
    val failedAttempts: StateFlow<Int> = _failedAttempts.asStateFlow()

    private val _throttledUntilMillis = MutableStateFlow(0L)
    val throttledUntilMillis: StateFlow<Long> = _throttledUntilMillis.asStateFlow()

    private val _isAppLockEnabled = MutableStateFlow(false)
    val isAppLockEnabled: StateFlow<Boolean> = _isAppLockEnabled.asStateFlow()

    private val _isAppUnlocked = MutableStateFlow(false)
    val isAppUnlocked: StateFlow<Boolean> = _isAppUnlocked.asStateFlow()

    init {
        loadPersistedStateLocked()
    }

    fun setAppLockEnabled(enabled: Boolean) {
        synchronized(lock) {
            persistedAppLockEnabled = enabled
            if (enabled) {
                _isAppUnlocked.value = true
                appLastActivityMillis = clockMillis()
            } else {
                _isAppUnlocked.value = true
            }
            persistStateLocked()
            publishStateLocked()
        }
    }

    fun lockVaultSession() {
        synchronized(lock) {
            _isUnlocked.value = false
        }
    }

    fun revokePinConfigurationAuthorization() {
        synchronized(lock) {
            pinConfigurationAuthorized = false
        }
    }

    fun configureVaultPin(pin: CharArray) {
        try {
            require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }) {
                "Vault PIN must be $MIN_PIN_LENGTH to $MAX_PIN_LENGTH digits."
            }
            synchronized(lock) {
                check(_isUnlocked.value || pinConfigurationAuthorized) {
                    "Authenticate to unlock Private Vault before setting or changing the Vault PIN."
                }
            }
            val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
            val hash = derivePinHash(pin, salt, pbkdf2Iterations)
            var committed = false
            try {
                synchronized(lock) {
                    check(_isUnlocked.value || pinConfigurationAuthorized) {
                        "Authenticate to unlock Private Vault before setting or changing the Vault PIN."
                    }
                    val encoder = Base64.getEncoder()
                    pinStore.write(
                        VaultPinRecord(
                            saltBase64 = encoder.encodeToString(salt),
                            pinHashBase64 = encoder.encodeToString(hash),
                            pbkdf2Iterations = pbkdf2Iterations,
                            failedAttempts = 0,
                            throttledUntilMillis = 0L,
                            appLockEnabled = persistedAppLockEnabled,
                        ),
                    )
                    storedSalt?.let { SecretMemory.zeroize(it) }
                    storedPinHash?.let { SecretMemory.zeroize(it) }
                    storedSalt = salt
                    storedPinHash = hash
                    storedIterations = pbkdf2Iterations
                    failedAttemptsCount = 0
                    throttledUntilMs = 0L
                    persistedReadError = false
                    pinConfigurationAuthorized = false
                    committed = true
                    publishStateLocked()
                }
            } finally {
                if (!committed) {
                    SecretMemory.zeroize(salt)
                    SecretMemory.zeroize(hash)
                }
            }
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    /**
     * Unlocks Whole-App Lock via biometric/device-credential verification without unlocking Private Vault.
     */
    fun unlockAppLockWithBiometricSuccess() {
        synchronized(lock) {
            resetThrottleAfterBiometricLocked()
            appLastActivityMillis = clockMillis()
            _isAppUnlocked.value = true
        }
    }

    /**
     * Unlocks Whole-App Lock via PIN verification without unlocking Private Vault.
     */
    fun unlockAppLockWithPin(pin: CharArray): Boolean =
        verifyPinWithAction(pin) { postNow ->
            appLastActivityMillis = postNow
            _isAppUnlocked.value = true
        }

    /**
     * Unlocks Private Vault via biometric/device-credential verification without altering App Lock state.
     */
    fun unlockVaultWithBiometricSuccess() {
        synchronized(lock) {
            resetThrottleAfterBiometricLocked()
            vaultLastActivityMillis = clockMillis()
            _isUnlocked.value = true
        }
    }

    /**
     * Unlocks Private Vault via PIN verification without altering App Lock state.
     */
    fun unlockVaultWithPin(pin: CharArray): Boolean =
        verifyPinWithAction(
            pin = pin,
            onMismatchLocked = { _isUnlocked.value = false },
        ) { postNow ->
            vaultLastActivityMillis = postNow
            _isUnlocked.value = true
        }

    /**
     * Records a one-shot biometric/device-credential verification (e.g., viewing a backup recovery key,
     * disabling App Lock, or authorizing a PIN change) without unlocking Private Vault or App Lock.
     */
    fun verifyBiometricSuccess(allowPinConfiguration: Boolean = false) {
        synchronized(lock) {
            resetThrottleAfterBiometricLocked()
            if (allowPinConfiguration) {
                pinConfigurationAuthorized = true
            }
        }
    }

    /**
     * One-shot PIN verification that enforces progressive throttling and zeroizes [pin] without
     * unlocking Private Vault or Whole-App Lock.
     */
    fun verifyPin(pin: CharArray): Boolean = verifyPinWithAction(pin) { _ -> }

    /**
     * Legacy combined unlock helper retained for existing callers/tests; prefer explicit domain methods:
     * [unlockVaultWithBiometricSuccess], [unlockAppLockWithBiometricSuccess], or [verifyBiometricSuccess].
     */
    fun unlockWithBiometricSuccess() {
        synchronized(lock) {
            resetThrottleAfterBiometricLocked()
            val now = clockMillis()
            vaultLastActivityMillis = now
            appLastActivityMillis = now
            _isUnlocked.value = true
            _isAppUnlocked.value = true
        }
    }

    /**
     * Legacy combined PIN unlock helper retained for existing callers/tests; prefer explicit domain methods:
     * [unlockVaultWithPin], [unlockAppLockWithPin], or [verifyPin].
     */
    fun unlockWithPin(pin: CharArray): Boolean =
        verifyPinWithAction(
            pin = pin,
            onMismatchLocked = { _isUnlocked.value = false },
        ) { postNow ->
            vaultLastActivityMillis = postNow
            appLastActivityMillis = postNow
            _isUnlocked.value = true
            _isAppUnlocked.value = true
        }

    private fun resetThrottleAfterBiometricLocked() {
        val hadThrottleState = failedAttemptsCount != 0 || throttledUntilMs != 0L
        failedAttemptsCount = 0
        throttledUntilMs = 0L
        if (hadThrottleState && storedSalt != null && storedPinHash != null) {
            persistStateLocked()
        }
        publishStateLocked()
    }

    private fun verifyPinWithAction(
        pin: CharArray,
        onMismatchLocked: () -> Unit = {},
        onMatchLocked: (Long) -> Unit,
    ): Boolean {
        try {
            val now = clockMillis()
            val saltCopy: ByteArray
            val expectedCopy: ByteArray
            val iterations: Int
            synchronized(lock) {
                if (persistedReadError) return false
                if (now < throttledUntilMs) return false
                val salt = storedSalt ?: return false
                val expected = storedPinHash ?: return false
                saltCopy = salt.copyOf()
                expectedCopy = expected.copyOf()
                iterations = storedIterations
            }
            val candidate = derivePinHash(pin, saltCopy, iterations)
            val matched =
                try {
                    MessageDigest.isEqual(expectedCopy, candidate)
                } finally {
                    SecretMemory.zeroize(candidate)
                    SecretMemory.zeroize(saltCopy)
                    SecretMemory.zeroize(expectedCopy)
                }
            synchronized(lock) {
                val postNow = clockMillis()
                if (matched) {
                    failedAttemptsCount = 0
                    throttledUntilMs = 0L
                    persistStateLocked()
                    publishStateLocked()
                    onMatchLocked(postNow)
                } else {
                    failedAttemptsCount += 1
                    val backoffSeconds = (1L shl failedAttemptsCount.coerceAtMost(6))
                    throttledUntilMs = postNow + backoffSeconds * 1000L
                    persistStateLocked()
                    publishStateLocked()
                    onMismatchLocked()
                }
            }
            return matched
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    fun remainingThrottleMillis(nowMillis: Long = clockMillis()): Long =
        synchronized(lock) { (throttledUntilMs - nowMillis).coerceAtLeast(0L) }

    fun isThrottled(nowMillis: Long = clockMillis()): Boolean = remainingThrottleMillis(nowMillis) > 0L

    fun currentTimeMillis(): Long = clockMillis()

    fun onVaultUserInteraction() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isUnlocked.value) {
                if (now - vaultLastActivityMillis > inactivityTimeoutMillis) {
                    _isUnlocked.value = false
                } else {
                    vaultLastActivityMillis = now
                }
            }
        }
    }

    fun onAppUserInteraction() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isAppUnlocked.value && persistedAppLockEnabled) {
                if (now - appLastActivityMillis > inactivityTimeoutMillis) {
                    _isAppUnlocked.value = false
                } else {
                    appLastActivityMillis = now
                }
            } else if (_isAppUnlocked.value) {
                appLastActivityMillis = now
            }
        }
    }

    fun onUserInteraction() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isUnlocked.value) {
                if (now - vaultLastActivityMillis > inactivityTimeoutMillis) {
                    _isUnlocked.value = false
                } else {
                    vaultLastActivityMillis = now
                }
            }
            if (_isAppUnlocked.value) {
                if (now - appLastActivityMillis > inactivityTimeoutMillis) {
                    _isAppUnlocked.value = false
                } else {
                    appLastActivityMillis = now
                }
            }
        }
    }

    fun checkVaultAutoLockOnTimeout() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isUnlocked.value && now - vaultLastActivityMillis >= inactivityTimeoutMillis) {
                _isUnlocked.value = false
            }
        }
    }

    fun checkAppLockAutoLockOnTimeout() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isAppUnlocked.value && persistedAppLockEnabled && now - appLastActivityMillis >= inactivityTimeoutMillis) {
                _isAppUnlocked.value = false
            }
        }
    }

    fun checkAutoLockOnTimeout() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isUnlocked.value && now - vaultLastActivityMillis >= inactivityTimeoutMillis) {
                _isUnlocked.value = false
            }
            if (_isAppUnlocked.value && now - appLastActivityMillis >= inactivityTimeoutMillis) {
                _isAppUnlocked.value = false
            }
        }
    }

    fun lockSession() {
        synchronized(lock) {
            pinConfigurationAuthorized = false
            _isUnlocked.value = false
            _isAppUnlocked.value = false
        }
    }

    private fun loadPersistedStateLocked() {
        val readResult = runCatching { pinStore.read() }
        if (readResult.isFailure) {
            persistedReadError = true
            storedSalt = null
            storedPinHash = null
            storedIterations = pbkdf2Iterations
            failedAttemptsCount = 0
            throttledUntilMs = 0L
            _isUnlocked.value = false
            _isAppUnlocked.value = false
            publishStateLocked()
            return
        }
        val record = readResult.getOrThrow()
        val decodedSalt = record.saltBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val decodedHash = record.pinHashBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val hasCorruptedBase64 =
            (record.saltBase64 != null && decodedSalt == null) ||
                (record.pinHashBase64 != null && decodedHash == null)
        if (hasCorruptedBase64) {
            persistedReadError = true
            storedSalt = null
            storedPinHash = null
        } else {
            persistedReadError = false
            storedSalt = decodedSalt
            storedPinHash = decodedHash
        }
        storedIterations = if (record.pbkdf2Iterations > 0) record.pbkdf2Iterations else pbkdf2Iterations
        failedAttemptsCount = record.failedAttempts.coerceAtLeast(0)
        throttledUntilMs = record.throttledUntilMillis.coerceAtLeast(0L)
        persistedAppLockEnabled = record.appLockEnabled
        _isAppUnlocked.value = false
        publishStateLocked()
    }

    private fun persistStateLocked() {
        val encoder = Base64.getEncoder()
        pinStore.write(
            VaultPinRecord(
                saltBase64 = storedSalt?.let { encoder.encodeToString(it) },
                pinHashBase64 = storedPinHash?.let { encoder.encodeToString(it) },
                pbkdf2Iterations = storedIterations,
                failedAttempts = failedAttemptsCount,
                throttledUntilMillis = throttledUntilMs,
                appLockEnabled = persistedAppLockEnabled,
            ),
        )
    }

    private fun publishStateLocked() {
        _hasPinStorageReadError.value = persistedReadError
        // Fail closed: storage/decryption read errors must never reset isPinConfigured to false.
        _isPinConfigured.value = persistedReadError || (storedSalt != null && storedPinHash != null)
        _failedAttempts.value = failedAttemptsCount
        _throttledUntilMillis.value = throttledUntilMs
        _isAppLockEnabled.value = persistedAppLockEnabled
    }

    private fun derivePinHash(
        pin: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        val spec = PBEKeySpec(pin, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 8
        const val DEFAULT_INACTIVITY_TIMEOUT_MILLIS = 5L * 60L * 1000L
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
    }
}
