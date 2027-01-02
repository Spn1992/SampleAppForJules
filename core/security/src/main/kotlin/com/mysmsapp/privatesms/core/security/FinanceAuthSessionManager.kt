package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private var lastActivityMillis: Long = 0L
    private var persistedFinanceLockEnabled: Boolean = false
    private var financeLockMutatedBeforeHydration: Boolean = false
    private var sessionUnlockedBeforeHydration: Boolean = false
    private var externalPickerGraceDeadlineMillis: Long? = null
    private var externalPickerBackgroundDeferred: Boolean = false

    private val _isFinanceLockEnabled = MutableStateFlow(false)
    val isFinanceLockEnabled: StateFlow<Boolean> = _isFinanceLockEnabled.asStateFlow()

    private val _isFinanceUnlocked = MutableStateFlow(false)
    val isFinanceUnlocked: StateFlow<Boolean> = _isFinanceUnlocked.asStateFlow()

    private val sessionCore =
        PinAuthSessionCore(
            adapter = FinancePinSessionAdapter(),
            clockMillis = clockMillis,
            pbkdf2Iterations = pbkdf2Iterations,
            ioDispatcher = ioDispatcher,
        )

    val isPinConfigured: StateFlow<Boolean> = sessionCore.isPinConfigured
    val hasPinStorageReadError: StateFlow<Boolean> = sessionCore.hasPinStorageReadError
    val failedAttempts: StateFlow<Int> = sessionCore.failedAttempts
    val throttledUntilMillis: StateFlow<Long> = sessionCore.throttledUntilMillis
    val unacknowledgedFailedAttempts: StateFlow<Int> = sessionCore.unacknowledgedFailedAttempts
    val intrusionAuditEntries: StateFlow<List<PinIntrusionAuditEntry>> = sessionCore.intrusionAuditEntries
    val isAuthStateHydrated: StateFlow<Boolean> = sessionCore.isAuthStateHydrated

    fun acknowledgeIntrusionAlerts() {
        sessionCore.acknowledgeIntrusionAlerts()
    }

    fun clearIntrusionAuditLog() {
        sessionCore.clearIntrusionAuditLog()
    }

    suspend fun awaitHydration() {
        sessionCore.awaitHydration()
    }

    suspend fun flushPendingPersistence() {
        sessionCore.flushPendingPersistence()
    }

    fun setFinanceLockEnabled(
        enabled: Boolean,
        unlockCurrentSession: Boolean = false,
    ) {
        sessionCore.mutateDomainAndEnqueueWrite {
            enforceExpiredTimeoutsLocked()
            val requiresAuthorization = !enabled || unlockCurrentSession
            if (requiresAuthorization) {
                val unauthenticatedSetupAllowed =
                    sessionCore.isHydratedOnceLocked &&
                        !sessionCore.hasReadErrorLocked &&
                        !persistedFinanceLockEnabled
                check(_isFinanceUnlocked.value || unauthenticatedSetupAllowed) {
                    "Authenticate to unlock Finance Passbook before disabling or unlocking Finance Lock."
                }
            }
            persistedFinanceLockEnabled = enabled
            if (enabled && unlockCurrentSession) {
                lastActivityMillis = clockMillis()
            }
            val shouldUnlock = !enabled || unlockCurrentSession
            if (!sessionCore.isHydratedOnceLocked) {
                financeLockMutatedBeforeHydration = true
                if (shouldUnlock) {
                    sessionUnlockedBeforeHydration = true
                }
            }
            if (!enabled || !unlockCurrentSession) {
                clearExternalPickerGraceLocked()
            }
            _isFinanceUnlocked.value = shouldUnlock
        }
    }

    fun configureFinancePin(pin: CharArray) {
        sessionCore.configurePin(
            pin = pin,
            domainLabel = "Finance PIN",
            requireAuthorizedLocked = {
                enforceExpiredTimeoutsLocked()
                val lockNotEnforcingPin = !persistedFinanceLockEnabled || !sessionCore.hasPinMaterialLocked
                val unauthenticatedSetupAllowed =
                    sessionCore.isHydratedOnceLocked &&
                        !sessionCore.hasReadErrorLocked &&
                        lockNotEnforcingPin
                check(_isFinanceUnlocked.value || unauthenticatedSetupAllowed) {
                    "Authenticate to unlock Finance Passbook before setting or changing the Finance PIN."
                }
            },
        )
    }

    fun unlockWithBiometricSuccess() {
        sessionCore.recordBiometricSuccess { now ->
            lastActivityMillis = now
            if (!sessionCore.isHydratedOnceLocked) {
                sessionUnlockedBeforeHydration = true
            }
            _isFinanceUnlocked.value = true
        }
    }

    fun unlockWithPin(pin: CharArray): Boolean =
        sessionCore.verifyPin(
            pin = pin,
            surface = PinIntrusionSurface.FINANCE,
        ) { matched, postNow ->
            if (!sessionCore.isHydratedOnceLocked && matched) {
                sessionUnlockedBeforeHydration = true
            }
            if (matched) {
                lastActivityMillis = postNow
            }
            _isFinanceUnlocked.value = matched
        }

    fun verifyPinWithoutChangingSessionLock(pin: CharArray): Boolean =
        sessionCore.verifyPin(
            pin = pin,
            surface = PinIntrusionSurface.FINANCE,
        ) { _, _ -> }

    fun remainingThrottleMillis(nowMillis: Long = clockMillis()): Long = sessionCore.remainingThrottleMillis(nowMillis)

    fun isThrottled(nowMillis: Long = clockMillis()): Boolean = sessionCore.isThrottled(nowMillis)

    fun onUserInteraction() {
        sessionCore.withStateLock {
            val now = clockMillis()
            val lockActive = persistedFinanceLockEnabled || sessionCore.hasReadErrorLocked
            if (enforceExpiredGraceLocked(now, lockActive)) {
                return@withStateLock
            }
            if (_isFinanceUnlocked.value &&
                lockActive &&
                now - lastActivityMillis > inactivityTimeoutMillis
            ) {
                clearExternalPickerGraceLocked()
                _isFinanceUnlocked.value = false
            } else if (_isFinanceUnlocked.value) {
                lastActivityMillis = now
            }
        }
    }

    fun checkAutoLockOnTimeout() {
        sessionCore.withStateLock {
            enforceExpiredTimeoutsLocked()
        }
    }

    fun isCurrentlyLocked(): Boolean =
        sessionCore.withStateLock {
            checkAutoLockOnTimeout()
            !isAuthStateHydrated.value ||
                ((isFinanceLockEnabled.value || hasPinStorageReadError.value) && !isFinanceUnlocked.value)
        }

    private fun enforceExpiredTimeoutsLocked() {
        val now = clockMillis()
        val lockActive = persistedFinanceLockEnabled || sessionCore.hasReadErrorLocked
        if (enforceExpiredGraceLocked(now, lockActive)) {
            return
        }
        if (_isFinanceUnlocked.value &&
            lockActive &&
            now - lastActivityMillis >= inactivityTimeoutMillis
        ) {
            clearExternalPickerGraceLocked()
            _isFinanceUnlocked.value = false
        }
    }

    fun nextAutoLockDelayMillis(): Long? =
        sessionCore.withStateLock {
            val lockActive = persistedFinanceLockEnabled || sessionCore.hasReadErrorLocked
            if (!_isFinanceUnlocked.value || !lockActive) {
                return@withStateLock null
            }
            val now = clockMillis()
            val inactivityRemaining = (inactivityTimeoutMillis - (now - lastActivityMillis)).coerceAtLeast(0L)
            val graceDeadline = externalPickerGraceDeadlineMillis
            if (externalPickerBackgroundDeferred && graceDeadline != null) {
                minOf(inactivityRemaining, (graceDeadline - now).coerceAtLeast(0L))
            } else {
                inactivityRemaining
            }
        }

    fun armExternalPickerGraceWindow(graceMillis: Long = DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS): Boolean =
        sessionCore.withStateLock {
            if (graceMillis <= 0L || !_isFinanceUnlocked.value) {
                clearExternalPickerGraceLocked()
                return@withStateLock false
            }
            val now = clockMillis()
            val lockActive = persistedFinanceLockEnabled || sessionCore.hasReadErrorLocked
            if (lockActive && now - lastActivityMillis >= inactivityTimeoutMillis) {
                clearExternalPickerGraceLocked()
                _isFinanceUnlocked.value = false
                return@withStateLock false
            }
            val requestedDeadline = safeAddMillis(now, graceMillis)
            val inactivityDeadline =
                if (lockActive) {
                    safeAddMillis(lastActivityMillis, inactivityTimeoutMillis)
                } else {
                    Long.MAX_VALUE
                }
            externalPickerGraceDeadlineMillis = minOf(requestedDeadline, inactivityDeadline)
            externalPickerBackgroundDeferred = false
            true
        }

    fun lockSessionOnBackground(): Boolean =
        sessionCore.withStateLock {
            val now = clockMillis()
            val lockActive = persistedFinanceLockEnabled || sessionCore.hasReadErrorLocked
            val deadline = externalPickerGraceDeadlineMillis
            val graceActive = deadline != null && now < deadline
            val inactivityExpired = lockActive && now - lastActivityMillis >= inactivityTimeoutMillis
            if (_isFinanceUnlocked.value && graceActive && !inactivityExpired) {
                externalPickerBackgroundDeferred = true
                return@withStateLock false
            }
            clearExternalPickerGraceLocked()
            _isFinanceUnlocked.value = false
            true
        }

    fun consumeExternalPickerGraceWindow(): Boolean =
        sessionCore.withStateLock {
            val now = clockMillis()
            val lockActive = persistedFinanceLockEnabled || sessionCore.hasReadErrorLocked
            val deadline = externalPickerGraceDeadlineMillis
            val wasDeferredInBackground = externalPickerBackgroundDeferred
            clearExternalPickerGraceLocked()
            if (!_isFinanceUnlocked.value) {
                return@withStateLock false
            }
            val inactivityExpired = lockActive && now - lastActivityMillis >= inactivityTimeoutMillis
            val graceExpired = deadline != null && now >= deadline
            val expiredWhileDeferred = graceExpired && wasDeferredInBackground && lockActive
            if (inactivityExpired || expiredWhileDeferred) {
                _isFinanceUnlocked.value = false
                return@withStateLock false
            }
            deadline != null && !graceExpired
        }

    fun onForegroundResume() {
        sessionCore.withStateLock {
            val now = clockMillis()
            val lockActive = persistedFinanceLockEnabled || sessionCore.hasReadErrorLocked
            val deadline = externalPickerGraceDeadlineMillis
            val wasDeferredInBackground = externalPickerBackgroundDeferred
            clearExternalPickerGraceLocked()
            if (!_isFinanceUnlocked.value) {
                return@withStateLock
            }
            val inactivityExpired = lockActive && now - lastActivityMillis >= inactivityTimeoutMillis
            val graceExpired = deadline != null && now >= deadline
            val expiredWhileDeferred = graceExpired && wasDeferredInBackground && lockActive
            if (inactivityExpired || expiredWhileDeferred) {
                _isFinanceUnlocked.value = false
            }
        }
    }

    fun lockSession() {
        sessionCore.withStateLock {
            clearExternalPickerGraceLocked()
            _isFinanceUnlocked.value = false
        }
    }

    fun clearForErasure() {
        sessionCore.clearForErasure {
            lastActivityMillis = 0L
            persistedFinanceLockEnabled = false
            clearExternalPickerGraceLocked()
            if (!sessionCore.isHydratedOnceLocked) {
                financeLockMutatedBeforeHydration = true
                sessionUnlockedBeforeHydration = true
            }
            _isFinanceUnlocked.value = false
        }
    }

    private fun clearExternalPickerGraceLocked() {
        externalPickerGraceDeadlineMillis = null
        externalPickerBackgroundDeferred = false
    }

    private fun enforceExpiredGraceLocked(
        now: Long,
        lockActive: Boolean,
    ): Boolean {
        val deadline = externalPickerGraceDeadlineMillis ?: return false
        if (now < deadline) return false
        val wasDeferredInBackground = externalPickerBackgroundDeferred
        clearExternalPickerGraceLocked()
        if (wasDeferredInBackground && lockActive) {
            _isFinanceUnlocked.value = false
            return true
        }
        return false
    }

    private fun safeAddMillis(
        base: Long,
        delta: Long,
    ): Long = if (Long.MAX_VALUE - base < delta) Long.MAX_VALUE else base + delta

    private inner class FinancePinSessionAdapter : PinSessionAdapter<FinancePinRecord> {
        override fun readRecord(): FinancePinRecord = pinStore.read()

        override fun writeRecord(record: FinancePinRecord) = pinStore.write(record)

        override fun clearRecord() = pinStore.clear()

        override fun extractSnapshot(record: FinancePinRecord): PinCredentialSnapshot =
            PinCredentialSnapshot(
                saltBase64 = record.saltBase64,
                pinHashBase64 = record.pinHashBase64,
                pbkdf2Iterations = record.pbkdf2Iterations,
                failedAttempts = record.failedAttempts,
                throttledUntilMillis = record.throttledUntilMillis,
                unacknowledgedFailedAttempts = record.unacknowledgedFailedAttempts,
                intrusionAuditEntries = record.intrusionAuditEntries,
            )

        override fun buildRecord(snapshot: PinCredentialSnapshot): FinancePinRecord =
            FinancePinRecord(
                financeLockEnabled = persistedFinanceLockEnabled,
                saltBase64 = snapshot.saltBase64,
                pinHashBase64 = snapshot.pinHashBase64,
                pbkdf2Iterations = snapshot.pbkdf2Iterations,
                failedAttempts = snapshot.failedAttempts,
                throttledUntilMillis = snapshot.throttledUntilMillis,
                unacknowledgedFailedAttempts = snapshot.unacknowledgedFailedAttempts,
                intrusionAuditEntries = snapshot.intrusionAuditEntries,
            )

        override fun onHydratedFailureLocked() {
            if (!financeLockMutatedBeforeHydration) {
                persistedFinanceLockEnabled = true
            }
            if (!sessionUnlockedBeforeHydration) {
                _isFinanceUnlocked.value = false
            }
        }

        override fun onHydratedRecordLocked(
            record: FinancePinRecord,
            hasReadError: Boolean,
        ) {
            if (!financeLockMutatedBeforeHydration) {
                persistedFinanceLockEnabled = hasReadError || record.financeLockEnabled
            }
            if (!sessionUnlockedBeforeHydration) {
                _isFinanceUnlocked.value = false
            }
        }

        override fun hasPersistedCredentialLocked(
            hasReadError: Boolean,
            hasPinMaterial: Boolean,
        ): Boolean = !hasReadError && (persistedFinanceLockEnabled || hasPinMaterial)

        override fun onStatePublishedLocked(hasReadError: Boolean) {
            // Fail closed: storage/decryption read errors must never reset isFinanceLockEnabled to false.
            _isFinanceLockEnabled.value = hasReadError || persistedFinanceLockEnabled
        }
    }

    companion object {
        const val MIN_PIN_LENGTH = PinAuthSessionCore.MIN_PIN_LENGTH
        const val MAX_PIN_LENGTH = PinAuthSessionCore.MAX_PIN_LENGTH
        const val DEFAULT_INACTIVITY_TIMEOUT_MILLIS = PinAuthSessionCore.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        const val DEFAULT_PBKDF2_ITERATIONS = PinAuthSessionCore.DEFAULT_PBKDF2_ITERATIONS
        const val DEFAULT_EXTERNAL_PICKER_GRACE_MILLIS = 60_000L
    }
}
