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
 * Isolated authentication session gate for Finance Passbook (`SPEC.md` Section 4.15).
 *
 * Completely independent from [VaultAuthSessionManager]: unlocking Private Vault never unlocks
 * Finance Passbook, and unlocking Finance Passbook never unlocks Private Vault.
 *
 * Finance PINs are stored solely as salted PBKDF2-HMAC-SHA256 (>= 600,000 iterations) hashes
 * with progressive exponential backoff throttling persisted via [KeystoreFinancePinStore].
 */
@Singleton
class FinanceAuthSessionManager(
    private val pinStore: FinancePinStore = InMemoryFinancePinStore(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val inactivityTimeoutMillis: Long = DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    private val pbkdf2Iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
) {
    @Inject
    constructor(
        pinStore: FinancePinStore,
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
    private var lastActivityMillis: Long = 0L
    private var persistedFinanceLockEnabled: Boolean = false
    private var persistedReadError: Boolean = false

    private val _isFinanceLockEnabled = MutableStateFlow(false)
    val isFinanceLockEnabled: StateFlow<Boolean> = _isFinanceLockEnabled.asStateFlow()

    private val _isFinanceUnlocked = MutableStateFlow(false)
    val isFinanceUnlocked: StateFlow<Boolean> = _isFinanceUnlocked.asStateFlow()

    private val _isPinConfigured = MutableStateFlow(false)
    val isPinConfigured: StateFlow<Boolean> = _isPinConfigured.asStateFlow()

    private val _hasPinStorageReadError = MutableStateFlow(false)
    val hasPinStorageReadError: StateFlow<Boolean> = _hasPinStorageReadError.asStateFlow()

    private val _failedAttempts = MutableStateFlow(0)
    val failedAttempts: StateFlow<Int> = _failedAttempts.asStateFlow()

    private val _throttledUntilMillis = MutableStateFlow(0L)
    val throttledUntilMillis: StateFlow<Long> = _throttledUntilMillis.asStateFlow()

    init {
        val decoded = loadInitialFinancePinState(pinStore)
        persistedReadError = decoded.hasReadError
        storedSalt = decoded.salt
        storedPinHash = decoded.hash
        val record = decoded.record
        storedIterations = if (record != null && record.pbkdf2Iterations > 0) record.pbkdf2Iterations else pbkdf2Iterations
        failedAttemptsCount = record?.failedAttempts?.coerceAtLeast(0) ?: 0
        throttledUntilMs = record?.throttledUntilMillis?.coerceAtLeast(0L) ?: 0L
        persistedFinanceLockEnabled = decoded.hasReadError || (record?.financeLockEnabled == true)
        _isFinanceUnlocked.value = false
        publishStateLocked()
    }

    fun setFinanceLockEnabled(
        enabled: Boolean,
        unlockCurrentSession: Boolean = false,
    ) {
        synchronized(lock) {
            persistedFinanceLockEnabled = enabled
            if (enabled) {
                if (unlockCurrentSession) {
                    _isFinanceUnlocked.value = true
                    lastActivityMillis = clockMillis()
                } else {
                    _isFinanceUnlocked.value = false
                }
            } else {
                _isFinanceUnlocked.value = true
            }
            publishStateLocked(persist = true)
        }
    }

    fun configureFinancePin(pin: CharArray) {
        try {
            require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }) {
                "Finance PIN must be $MIN_PIN_LENGTH to $MAX_PIN_LENGTH digits."
            }
            synchronized(lock) {
                requireFinancePinConfigAuthorized(
                    isUnlocked = _isFinanceUnlocked.value,
                    persistedReadError = persistedReadError,
                    persistedFinanceLockEnabled = persistedFinanceLockEnabled,
                    hasStoredPin = storedSalt != null && storedPinHash != null,
                )
            }
            val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
            val hash = deriveFinancePinHash(pin, salt, pbkdf2Iterations)
            var committed = false
            try {
                synchronized(lock) {
                    requireFinancePinConfigAuthorized(
                        isUnlocked = _isFinanceUnlocked.value,
                        persistedReadError = persistedReadError,
                        persistedFinanceLockEnabled = persistedFinanceLockEnabled,
                        hasStoredPin = storedSalt != null && storedPinHash != null,
                    )
                    val encoder = Base64.getEncoder()
                    pinStore.write(
                        FinancePinRecord(
                            financeLockEnabled = persistedFinanceLockEnabled,
                            saltBase64 = encoder.encodeToString(salt),
                            pinHashBase64 = encoder.encodeToString(hash),
                            pbkdf2Iterations = pbkdf2Iterations,
                            failedAttempts = 0,
                            throttledUntilMillis = 0L,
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
                    committed = true
                    publishStateLocked(persist = false)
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

    fun unlockWithBiometricSuccess() {
        synchronized(lock) {
            val hadThrottleState = failedAttemptsCount != 0 || throttledUntilMs != 0L
            val hasPersistedCredential =
                !persistedReadError && (persistedFinanceLockEnabled || (storedSalt != null && storedPinHash != null))
            failedAttemptsCount = 0
            throttledUntilMs = 0L
            lastActivityMillis = clockMillis()
            publishStateLocked(persist = hadThrottleState && hasPersistedCredential)
            _isFinanceUnlocked.value = true
        }
    }

    fun unlockWithPin(pin: CharArray): Boolean {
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
            val candidate = deriveFinancePinHash(pin, saltCopy, iterations)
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
                    lastActivityMillis = postNow
                    publishStateLocked(persist = true)
                    _isFinanceUnlocked.value = true
                } else {
                    failedAttemptsCount += 1
                    val backoffSeconds = (1L shl failedAttemptsCount.coerceAtMost(6))
                    throttledUntilMs = postNow + backoffSeconds * 1000L
                    publishStateLocked(persist = true)
                    _isFinanceUnlocked.value = false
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

    fun onUserInteraction() {
        synchronized(lock) {
            val now = clockMillis()
            val lockActive = persistedFinanceLockEnabled || persistedReadError
            if (_isFinanceUnlocked.value &&
                lockActive &&
                now - lastActivityMillis > inactivityTimeoutMillis
            ) {
                _isFinanceUnlocked.value = false
            } else if (_isFinanceUnlocked.value) {
                lastActivityMillis = now
            }
        }
    }

    fun checkAutoLockOnTimeout() {
        synchronized(lock) {
            val now = clockMillis()
            val lockActive = persistedFinanceLockEnabled || persistedReadError
            if (_isFinanceUnlocked.value &&
                lockActive &&
                now - lastActivityMillis >= inactivityTimeoutMillis
            ) {
                _isFinanceUnlocked.value = false
            }
        }
    }

    fun lockSession() {
        synchronized(lock) {
            _isFinanceUnlocked.value = false
        }
    }

    private fun publishStateLocked(persist: Boolean = false) {
        if (persist) {
            val encoder = Base64.getEncoder()
            pinStore.write(
                FinancePinRecord(
                    financeLockEnabled = persistedFinanceLockEnabled,
                    saltBase64 = storedSalt?.let { encoder.encodeToString(it) },
                    pinHashBase64 = storedPinHash?.let { encoder.encodeToString(it) },
                    pbkdf2Iterations = storedIterations,
                    failedAttempts = failedAttemptsCount,
                    throttledUntilMillis = throttledUntilMs,
                ),
            )
        }
        _hasPinStorageReadError.value = persistedReadError
        // Fail closed: storage/decryption read errors must never reset isPinConfigured or isFinanceLockEnabled to false.
        _isPinConfigured.value = persistedReadError || (storedSalt != null && storedPinHash != null)
        _failedAttempts.value = failedAttemptsCount
        _throttledUntilMillis.value = throttledUntilMs
        _isFinanceLockEnabled.value = persistedReadError || persistedFinanceLockEnabled
    }

    companion object {
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 8
        const val DEFAULT_INACTIVITY_TIMEOUT_MILLIS = 5L * 60L * 1000L
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
    }
}

private class InitialFinancePinState(
    val hasReadError: Boolean,
    val record: FinancePinRecord?,
    val salt: ByteArray?,
    val hash: ByteArray?,
)

private fun loadInitialFinancePinState(pinStore: FinancePinStore): InitialFinancePinState {
    val readResult = runCatching { pinStore.read() }
    if (readResult.isFailure) {
        return InitialFinancePinState(
            hasReadError = true,
            record = null,
            salt = null,
            hash = null,
        )
    }
    val record = readResult.getOrThrow()
    val decodedSalt = record.saltBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
    val decodedHash = record.pinHashBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
    val hasCorruptedBase64 =
        (record.saltBase64 != null && decodedSalt == null) ||
            (record.pinHashBase64 != null && decodedHash == null)
    return InitialFinancePinState(
        hasReadError = hasCorruptedBase64,
        record = record,
        salt = if (hasCorruptedBase64) null else decodedSalt,
        hash = if (hasCorruptedBase64) null else decodedHash,
    )
}

private fun requireFinancePinConfigAuthorized(
    isUnlocked: Boolean,
    persistedReadError: Boolean,
    persistedFinanceLockEnabled: Boolean,
    hasStoredPin: Boolean,
) {
    val pinAlreadyConfigured = persistedReadError || hasStoredPin
    check(isUnlocked || (!persistedReadError && (!persistedFinanceLockEnabled || !pinAlreadyConfigured))) {
        "Authenticate to unlock Finance Passbook before setting or changing the Finance PIN."
    }
}

private fun deriveFinancePinHash(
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
