package com.mysmsapp.privatesms.core.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private val _isFinanceLockEnabled = MutableStateFlow(false)
    val isFinanceLockEnabled: StateFlow<Boolean> = _isFinanceLockEnabled.asStateFlow()

    private val _isFinanceUnlocked = MutableStateFlow(false)
    val isFinanceUnlocked: StateFlow<Boolean> = _isFinanceUnlocked.asStateFlow()

    private val _isPinConfigured = MutableStateFlow(false)
    val isPinConfigured: StateFlow<Boolean> = _isPinConfigured.asStateFlow()

    private val _failedAttempts = MutableStateFlow(0)
    val failedAttempts: StateFlow<Int> = _failedAttempts.asStateFlow()

    private val _throttledUntilMillis = MutableStateFlow(0L)
    val throttledUntilMillis: StateFlow<Long> = _throttledUntilMillis.asStateFlow()

    init {
        loadPersistedStateLocked()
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
            persistStateLocked()
            publishStateLocked()
        }
    }

    fun configureFinancePin(pin: CharArray) {
        try {
            require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }) {
                "Finance PIN must be $MIN_PIN_LENGTH to $MAX_PIN_LENGTH digits."
            }
            synchronized(lock) {
                val pinAlreadyConfigured = storedSalt != null && storedPinHash != null
                check(_isFinanceUnlocked.value || !persistedFinanceLockEnabled || !pinAlreadyConfigured) {
                    "Authenticate to unlock Finance Passbook before setting or changing the Finance PIN."
                }
            }
            val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
            val hash = derivePinHash(pin, salt, pbkdf2Iterations)
            synchronized(lock) {
                val pinAlreadyConfigured = storedSalt != null && storedPinHash != null
                check(_isFinanceUnlocked.value || !persistedFinanceLockEnabled || !pinAlreadyConfigured) {
                    "Authenticate to unlock Finance Passbook before setting or changing the Finance PIN."
                }
                storedSalt?.let { SecretMemory.zeroize(it) }
                storedPinHash?.let { SecretMemory.zeroize(it) }
                storedSalt = salt
                storedPinHash = hash
                storedIterations = pbkdf2Iterations
                failedAttemptsCount = 0
                throttledUntilMs = 0L
                persistStateLocked()
                publishStateLocked()
            }
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    fun unlockWithBiometricSuccess() {
        synchronized(lock) {
            val hadThrottleState = failedAttemptsCount != 0 || throttledUntilMs != 0L
            failedAttemptsCount = 0
            throttledUntilMs = 0L
            lastActivityMillis = clockMillis()
            if (hadThrottleState && (persistedFinanceLockEnabled || (storedSalt != null && storedPinHash != null))) {
                persistStateLocked()
            }
            publishStateLocked()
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
                if (now < throttledUntilMs) return false
                val salt = storedSalt ?: return false
                val expected = storedPinHash ?: return false
                saltCopy = salt.copyOf()
                expectedCopy = expected.copyOf()
                iterations = storedIterations
            }
            val candidate = derivePinHash(pin, saltCopy, iterations)
            val matched = try {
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
                    persistStateLocked()
                    publishStateLocked()
                    _isFinanceUnlocked.value = true
                } else {
                    failedAttemptsCount += 1
                    val backoffSeconds = (1L shl failedAttemptsCount.coerceAtMost(6))
                    throttledUntilMs = postNow + backoffSeconds * 1000L
                    persistStateLocked()
                    publishStateLocked()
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

    fun isThrottled(nowMillis: Long = clockMillis()): Boolean =
        remainingThrottleMillis(nowMillis) > 0L

    fun currentTimeMillis(): Long = clockMillis()

    fun onUserInteraction() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isFinanceUnlocked.value && persistedFinanceLockEnabled &&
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
            if (_isFinanceUnlocked.value && persistedFinanceLockEnabled &&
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

    private fun loadPersistedStateLocked() {
        val record = runCatching { pinStore.read() }.getOrElse { FinancePinRecord() }
        storedSalt = record.saltBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        storedPinHash = record.pinHashBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        storedIterations = if (record.pbkdf2Iterations > 0) record.pbkdf2Iterations else pbkdf2Iterations
        failedAttemptsCount = record.failedAttempts.coerceAtLeast(0)
        throttledUntilMs = record.throttledUntilMillis.coerceAtLeast(0L)
        persistedFinanceLockEnabled = record.financeLockEnabled
        _isFinanceUnlocked.value = false
        publishStateLocked()
    }

    private fun persistStateLocked() {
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

    private fun publishStateLocked() {
        _isPinConfigured.value = storedSalt != null && storedPinHash != null
        _failedAttempts.value = failedAttemptsCount
        _throttledUntilMillis.value = throttledUntilMs
        _isFinanceLockEnabled.value = persistedFinanceLockEnabled
    }

    private fun derivePinHash(pin: CharArray, salt: ByteArray, iterations: Int): ByteArray {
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
