package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
@Suppress("TooManyFunctions")
class FinanceAuthSessionManager(
    private val pinStore: FinancePinStore = InMemoryFinancePinStore(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val inactivityTimeoutMillis: Long = DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    private val pbkdf2Iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
) {
    @Inject
    constructor(
        pinStore: FinancePinStore,
    ) : this(
        pinStore = pinStore,
        clockMillis = { System.currentTimeMillis() },
        inactivityTimeoutMillis = DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
        pbkdf2Iterations = DEFAULT_PBKDF2_ITERATIONS,
        ioDispatcher = Dispatchers.IO,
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
    private var requestedWriteGeneration: Long = 0L
    private var hydratedOnce: Boolean = false
    private var financeLockMutatedBeforeHydration: Boolean = false
    private var pinMutatedBeforeHydration: Boolean = false
    private var throttleMutatedBeforeHydration: Boolean = false
    private var sessionUnlockedBeforeHydration: Boolean = false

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

    private val persistenceActor =
        SerializedPinStoreActor(
            ioDispatcher = ioDispatcher,
            readFromStore = { pinStore.read() },
            writeToStore = { record -> pinStore.write(record) },
            onHydrated = ::applyHydratedResult,
            nextSnapshotToPersist = ::nextSnapshotIfPending,
        )

    val isAuthStateHydrated: StateFlow<Boolean> = persistenceActor.isHydrated

    suspend fun awaitHydration() {
        persistenceActor.awaitHydration()
    }

    suspend fun flushPendingPersistence() {
        persistenceActor.awaitHydration()
        val targetGeneration = synchronized(lock) { requestedWriteGeneration }
        persistenceActor.awaitPersistedGeneration(targetGeneration)
    }

    fun setFinanceLockEnabled(
        enabled: Boolean,
        unlockCurrentSession: Boolean = false,
    ) {
        val snapshot =
            synchronized(lock) {
                persistedFinanceLockEnabled = enabled
                if (enabled && unlockCurrentSession) {
                    lastActivityMillis = clockMillis()
                }
                if (!hydratedOnce) {
                    financeLockMutatedBeforeHydration = true
                    sessionUnlockedBeforeHydration = true
                }
                queueSnapshotLocked()
            }
        persistenceActor.enqueueWrite(snapshot)
        synchronized(lock) {
            _isFinanceUnlocked.value = !enabled || unlockCurrentSession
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
            val hash = deriveFinancePinHash(pin, salt, pbkdf2Iterations)
            var committed = false
            val snapshot =
                try {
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
                        if (!hydratedOnce) {
                            pinMutatedBeforeHydration = true
                            throttleMutatedBeforeHydration = true
                        }
                        committed = true
                        queueSnapshotLocked()
                    }
                } finally {
                    if (!committed) {
                        SecretMemory.zeroize(salt)
                        SecretMemory.zeroize(hash)
                    }
                }
            persistenceActor.enqueueWrite(snapshot)
            synchronized(lock) {
                publishStateLocked()
            }
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    fun unlockWithBiometricSuccess() {
        val snapshot =
            synchronized(lock) {
                val hadThrottleState = failedAttemptsCount != 0 || throttledUntilMs != 0L
                val hasPersistedCredential = persistedFinanceLockEnabled || (storedSalt != null && storedPinHash != null)
                failedAttemptsCount = 0
                throttledUntilMs = 0L
                lastActivityMillis = clockMillis()
                if (!hydratedOnce) {
                    throttleMutatedBeforeHydration = true
                    sessionUnlockedBeforeHydration = true
                }
                if (hadThrottleState && hasPersistedCredential) {
                    queueSnapshotLocked()
                } else {
                    null
                }
            }
        snapshot?.let { persistenceActor.enqueueWrite(it) }
        synchronized(lock) {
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
            val candidate = deriveFinancePinHash(pin, saltCopy, iterations)
            val matched =
                try {
                    MessageDigest.isEqual(expectedCopy, candidate)
                } finally {
                    SecretMemory.zeroize(candidate)
                    SecretMemory.zeroize(saltCopy)
                    SecretMemory.zeroize(expectedCopy)
                }
            val snapshot =
                synchronized(lock) {
                    val postNow = clockMillis()
                    if (!hydratedOnce) {
                        throttleMutatedBeforeHydration = true
                        if (matched) {
                            sessionUnlockedBeforeHydration = true
                        }
                    }
                    if (matched) {
                        failedAttemptsCount = 0
                        throttledUntilMs = 0L
                        lastActivityMillis = postNow
                    } else {
                        failedAttemptsCount += 1
                        val backoffSeconds = (1L shl failedAttemptsCount.coerceAtMost(6))
                        throttledUntilMs = postNow + backoffSeconds * 1000L
                    }
                    queueSnapshotLocked()
                }
            persistenceActor.enqueueWrite(snapshot)
            synchronized(lock) {
                publishStateLocked()
                _isFinanceUnlocked.value = matched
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
            if (_isFinanceUnlocked.value &&
                persistedFinanceLockEnabled &&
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
            if (_isFinanceUnlocked.value &&
                persistedFinanceLockEnabled &&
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

    private fun applyHydratedResult(readResult: Result<FinancePinRecord>): Boolean =
        synchronized(lock) {
            val record = readResult.getOrElse { FinancePinRecord() }
            if (!pinMutatedBeforeHydration) {
                storedSalt = record.saltBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                storedPinHash = record.pinHashBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                storedIterations = if (record.pbkdf2Iterations > 0) record.pbkdf2Iterations else pbkdf2Iterations
            }
            if (!throttleMutatedBeforeHydration) {
                failedAttemptsCount = record.failedAttempts.coerceAtLeast(0)
                throttledUntilMs = record.throttledUntilMillis.coerceAtLeast(0L)
            } else if (record.failedAttempts > 0 || record.throttledUntilMillis > 0L) {
                requestedWriteGeneration += 1L
            }
            if (!financeLockMutatedBeforeHydration) {
                persistedFinanceLockEnabled = record.financeLockEnabled
            }
            if (!sessionUnlockedBeforeHydration) {
                _isFinanceUnlocked.value = false
            }
            hydratedOnce = true
            publishStateLocked()
            requestedWriteGeneration > 0L
        }

    private fun nextSnapshotIfPending(persistedGeneration: Long): Pair<Long, FinancePinRecord>? =
        synchronized(lock) {
            if (requestedWriteGeneration <= persistedGeneration) {
                null
            } else {
                requestedWriteGeneration to buildRecordLocked()
            }
        }

    private fun queueSnapshotLocked(): FinancePinRecord {
        requestedWriteGeneration += 1L
        return buildRecordLocked()
    }

    private fun buildRecordLocked(): FinancePinRecord {
        val encoder = Base64.getEncoder()
        return FinancePinRecord(
            financeLockEnabled = persistedFinanceLockEnabled,
            saltBase64 = storedSalt?.let { encoder.encodeToString(it) },
            pinHashBase64 = storedPinHash?.let { encoder.encodeToString(it) },
            pbkdf2Iterations = storedIterations,
            failedAttempts = failedAttemptsCount,
            throttledUntilMillis = throttledUntilMs,
        )
    }

    private fun publishStateLocked() {
        _isPinConfigured.value = storedSalt != null && storedPinHash != null
        _failedAttempts.value = failedAttemptsCount
        _throttledUntilMillis.value = throttledUntilMs
        _isFinanceLockEnabled.value = persistedFinanceLockEnabled
    }

    companion object {
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 8
        const val DEFAULT_INACTIVITY_TIMEOUT_MILLIS = 5L * 60L * 1000L
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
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
