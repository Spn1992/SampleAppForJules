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
    ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
) {
    @Inject
    constructor(
        pinStore: VaultPinStore,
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
    private var lastVaultActivityMillis: Long = 0L
    private var lastAppActivityMillis: Long = 0L
    private var persistedAppLockEnabled: Boolean = false
    private var persistedReadError: Boolean = false
    private var requestedWriteGeneration: Long = 0L
    private var hydratedOnce: Boolean = false
    private var appLockMutatedBeforeHydration: Boolean = false
    private var pinMutatedBeforeHydration: Boolean = false
    private var throttleMutatedBeforeHydration: Boolean = false
    private var sessionUnlockedBeforeHydration: Boolean = false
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

    fun setAppLockEnabled(enabled: Boolean) {
        val shouldPersist =
            synchronized(lock) {
                persistedAppLockEnabled = enabled
                if (enabled) {
                    lastAppActivityMillis = clockMillis()
                }
                if (!hydratedOnce) {
                    appLockMutatedBeforeHydration = true
                    sessionUnlockedBeforeHydration = true
                }
                _isAppUnlocked.value = true
                publishStateLocked()
                queueWriteIfWritableLocked()
            }
        if (shouldPersist) {
            persistenceActor.enqueueWrite()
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

    fun canBootstrapInitialPin(hasExistingProtectedVaultItems: Boolean = false): Boolean =
        synchronized(lock) {
            canBootstrapInitialPinLocked(hasExistingProtectedVaultItems)
        }

    fun configureVaultPin(
        pin: CharArray,
        hasExistingProtectedVaultItems: Boolean = false,
    ) {
        try {
            require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }) {
                "Vault PIN must be $MIN_PIN_LENGTH to $MAX_PIN_LENGTH digits."
            }
            synchronized(lock) {
                requireVaultPinConfigAuthorizedLocked(hasExistingProtectedVaultItems)
            }
            val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
            val hash = derivePinHash(pin, salt, pbkdf2Iterations)
            var committed = false
            try {
                synchronized(lock) {
                    requireVaultPinConfigAuthorizedLocked(hasExistingProtectedVaultItems)
                    val isInitialBootstrap =
                        !_isUnlocked.value &&
                            !pinConfigurationAuthorized &&
                            canBootstrapInitialPinLocked(hasExistingProtectedVaultItems)
                    storedSalt?.let { SecretMemory.zeroize(it) }
                    storedPinHash?.let { SecretMemory.zeroize(it) }
                    storedSalt = salt
                    storedPinHash = hash
                    storedIterations = pbkdf2Iterations
                    failedAttemptsCount = 0
                    throttledUntilMs = 0L
                    persistedReadError = false
                    pinConfigurationAuthorized = false
                    if (isInitialBootstrap) {
                        val now = clockMillis()
                        lastVaultActivityMillis = now
                        lastAppActivityMillis = now
                        _isUnlocked.value = true
                        _isAppUnlocked.value = true
                    }
                    if (!hydratedOnce) {
                        pinMutatedBeforeHydration = true
                        throttleMutatedBeforeHydration = true
                    }
                    committed = true
                    requestedWriteGeneration += 1L
                    publishStateLocked()
                }
            } finally {
                if (!committed) {
                    SecretMemory.zeroize(salt)
                    SecretMemory.zeroize(hash)
                }
            }
            persistenceActor.enqueueWrite()
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    private fun canBootstrapInitialPinLocked(hasExistingProtectedVaultItems: Boolean): Boolean =
        hydratedOnce &&
            !persistedReadError &&
            storedSalt == null &&
            storedPinHash == null &&
            !persistedAppLockEnabled &&
            !hasExistingProtectedVaultItems

    private fun requireVaultPinConfigAuthorizedLocked(hasExistingProtectedVaultItems: Boolean) {
        val authorized =
            _isUnlocked.value ||
                pinConfigurationAuthorized ||
                canBootstrapInitialPinLocked(hasExistingProtectedVaultItems)
        check(authorized) {
            "Authenticate to unlock Private Vault before setting or changing the Vault PIN."
        }
    }

    fun unlockVaultWithBiometricSuccess() = handleBiometricSuccessInternal(PinVerificationScope.VAULT)

    fun unlockVaultWithPin(pin: CharArray): Boolean = verifyPinInternal(pin, PinVerificationScope.VAULT)

    fun unlockAppWithBiometricSuccess() = handleBiometricSuccessInternal(PinVerificationScope.APP)

    fun unlockAppWithPin(pin: CharArray): Boolean = verifyPinInternal(pin, PinVerificationScope.APP)

    fun verifyPinForAction(pin: CharArray): Boolean = verifyPinInternal(pin, PinVerificationScope.ACTION_ONLY)

    fun recordBiometricVerificationForAction(allowPinConfiguration: Boolean = false) =
        handleBiometricSuccessInternal(
            scope = PinVerificationScope.ACTION_ONLY,
            allowPinConfiguration = allowPinConfiguration,
        )

    private fun handleBiometricSuccessInternal(
        scope: PinVerificationScope,
        allowPinConfiguration: Boolean = false,
    ) {
        val now = clockMillis()
        val shouldPersist =
            synchronized(lock) {
                val hadThrottleState = failedAttemptsCount != 0 || throttledUntilMs != 0L
                failedAttemptsCount = 0
                throttledUntilMs = 0L
                if (!hydratedOnce) {
                    throttleMutatedBeforeHydration = true
                    if (scope != PinVerificationScope.ACTION_ONLY) {
                        sessionUnlockedBeforeHydration = true
                    }
                }
                publishStateLocked()
                applyScopeUnlockLocked(scope = scope, nowMillis = now)
                if (allowPinConfiguration) {
                    pinConfigurationAuthorized = true
                }
                if (hadThrottleState && storedSalt != null && storedPinHash != null) {
                    queueWriteIfWritableLocked()
                } else {
                    false
                }
            }
        if (shouldPersist) {
            persistenceActor.enqueueWrite()
        }
    }

    private fun verifyPinInternal(
        pin: CharArray,
        scope: PinVerificationScope,
    ): Boolean {
        try {
            val now = clockMillis()
            val saltCopy: ByteArray
            val expectedCopy: ByteArray
            val iterations: Int
            synchronized(lock) {
                if (persistedReadError || now < throttledUntilMs) return false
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
            val postNow = clockMillis()
            val shouldPersist =
                synchronized(lock) {
                    if (!hydratedOnce) {
                        throttleMutatedBeforeHydration = true
                        if (matched && scope != PinVerificationScope.ACTION_ONLY) {
                            sessionUnlockedBeforeHydration = true
                        }
                    }
                    if (matched) {
                        failedAttemptsCount = 0
                        throttledUntilMs = 0L
                    } else {
                        failedAttemptsCount += 1
                        val backoffSeconds = (1L shl failedAttemptsCount.coerceAtMost(6))
                        throttledUntilMs = postNow + backoffSeconds * 1000L
                    }
                    publishPinVerificationOutcomeLocked(
                        matched = matched,
                        scope = scope,
                        nowMillis = postNow,
                    )
                    queueWriteIfWritableLocked()
                }
            if (shouldPersist) {
                persistenceActor.enqueueWrite()
            }
            return matched
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    private fun publishPinVerificationOutcomeLocked(
        matched: Boolean,
        scope: PinVerificationScope,
        nowMillis: Long,
    ) {
        publishStateLocked()
        if (matched) {
            applyScopeUnlockLocked(scope = scope, nowMillis = nowMillis)
        } else {
            when (scope) {
                PinVerificationScope.VAULT -> _isUnlocked.value = false
                PinVerificationScope.APP -> _isAppUnlocked.value = false
                PinVerificationScope.ACTION_ONLY -> Unit
            }
        }
    }

    private fun applyScopeUnlockLocked(
        scope: PinVerificationScope,
        nowMillis: Long,
    ) {
        when (scope) {
            PinVerificationScope.VAULT -> {
                lastVaultActivityMillis = nowMillis
                _isUnlocked.value = true
            }

            PinVerificationScope.APP -> {
                lastAppActivityMillis = nowMillis
                _isAppUnlocked.value = true
            }

            PinVerificationScope.ACTION_ONLY -> Unit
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
                if (now - lastVaultActivityMillis > inactivityTimeoutMillis) {
                    _isUnlocked.value = false
                } else {
                    lastVaultActivityMillis = now
                }
            }
        }
    }

    fun onAppUserInteraction() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isAppUnlocked.value && persistedAppLockEnabled) {
                if (now - lastAppActivityMillis > inactivityTimeoutMillis) {
                    _isAppUnlocked.value = false
                } else {
                    lastAppActivityMillis = now
                }
            } else if (_isAppUnlocked.value) {
                lastAppActivityMillis = now
            }
        }
    }

    fun onUserInteraction() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isUnlocked.value) {
                if (now - lastVaultActivityMillis > inactivityTimeoutMillis) {
                    _isUnlocked.value = false
                } else {
                    lastVaultActivityMillis = now
                }
            }
            if (_isAppUnlocked.value) {
                if (now - lastAppActivityMillis > inactivityTimeoutMillis) {
                    _isAppUnlocked.value = false
                } else {
                    lastAppActivityMillis = now
                }
            }
        }
    }

    fun checkVaultAutoLockOnTimeout() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isUnlocked.value && now - lastVaultActivityMillis >= inactivityTimeoutMillis) {
                _isUnlocked.value = false
            }
        }
    }

    fun checkAppLockAutoLockOnTimeout() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isAppUnlocked.value && persistedAppLockEnabled && now - lastAppActivityMillis >= inactivityTimeoutMillis) {
                _isAppUnlocked.value = false
            }
        }
    }

    fun checkAutoLockOnTimeout() {
        synchronized(lock) {
            val now = clockMillis()
            if (_isUnlocked.value && now - lastVaultActivityMillis >= inactivityTimeoutMillis) {
                _isUnlocked.value = false
            }
            if (_isAppUnlocked.value && now - lastAppActivityMillis >= inactivityTimeoutMillis) {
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

    private fun applyHydratedResult(readResult: Result<VaultPinRecord>): Boolean =
        synchronized(lock) {
            if (readResult.isFailure) {
                applyHydratedFailureLocked()
            } else {
                applyHydratedRecordLocked(readResult.getOrThrow())
            }
            if (persistedReadError) {
                requestedWriteGeneration = 0L
            }
            hydratedOnce = true
            publishStateLocked()
            !persistedReadError && requestedWriteGeneration > 0L
        }

    private fun applyHydratedFailureLocked() {
        if (!pinMutatedBeforeHydration) {
            persistedReadError = true
            storedSalt = null
            storedPinHash = null
            storedIterations = pbkdf2Iterations
        }
        if (!throttleMutatedBeforeHydration) {
            failedAttemptsCount = 0
            throttledUntilMs = 0L
        }
        if (!sessionUnlockedBeforeHydration) {
            _isUnlocked.value = false
            _isAppUnlocked.value = false
        }
    }

    private fun applyHydratedRecordLocked(record: VaultPinRecord) {
        if (!pinMutatedBeforeHydration) {
            applyHydratedPinLocked(record)
        }
        applyHydratedThrottleLocked(record)
        if (!appLockMutatedBeforeHydration) {
            persistedAppLockEnabled = record.appLockEnabled
        }
        if (!sessionUnlockedBeforeHydration) {
            _isAppUnlocked.value = false
        }
    }

    private fun applyHydratedPinLocked(record: VaultPinRecord) {
        val decodedSalt = record.saltBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val decodedHash = record.pinHashBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val hasCorruptedBase64 =
            (record.saltBase64 != null && decodedSalt == null) ||
                (record.pinHashBase64 != null && decodedHash == null)
        persistedReadError = hasCorruptedBase64
        storedSalt = if (hasCorruptedBase64) null else decodedSalt
        storedPinHash = if (hasCorruptedBase64) null else decodedHash
        storedIterations = if (record.pbkdf2Iterations > 0) record.pbkdf2Iterations else pbkdf2Iterations
    }

    private fun applyHydratedThrottleLocked(record: VaultPinRecord) {
        if (!throttleMutatedBeforeHydration) {
            failedAttemptsCount = record.failedAttempts.coerceAtLeast(0)
            throttledUntilMs = record.throttledUntilMillis.coerceAtLeast(0L)
            return
        }
        val diskHadThrottle = record.failedAttempts > 0 || record.throttledUntilMillis > 0L
        val hasPinMaterial = storedSalt != null && storedPinHash != null
        if (diskHadThrottle && hasPinMaterial) {
            requestedWriteGeneration += 1L
        }
    }

    private fun nextSnapshotIfPending(persistedGeneration: Long): Pair<Long, VaultPinRecord>? =
        synchronized(lock) {
            if (persistedReadError || requestedWriteGeneration <= persistedGeneration) {
                null
            } else {
                requestedWriteGeneration to buildRecordLocked()
            }
        }

    private fun queueWriteIfWritableLocked(): Boolean {
        if (persistedReadError) return false
        requestedWriteGeneration += 1L
        return true
    }

    private fun buildRecordLocked(): VaultPinRecord {
        val encoder = Base64.getEncoder()
        return VaultPinRecord(
            saltBase64 = storedSalt?.let { encoder.encodeToString(it) },
            pinHashBase64 = storedPinHash?.let { encoder.encodeToString(it) },
            pbkdf2Iterations = storedIterations,
            failedAttempts = failedAttemptsCount,
            throttledUntilMillis = throttledUntilMs,
            appLockEnabled = persistedAppLockEnabled,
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

    private enum class PinVerificationScope {
        VAULT,
        APP,
        ACTION_ONLY,
    }

    companion object {
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 8
        const val DEFAULT_INACTIVITY_TIMEOUT_MILLIS = 5L * 60L * 1000L
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
    }
}
