package com.mysmsapp.privatesms.core.security

import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Base64
import java.util.concurrent.CopyOnWriteArraySet
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Typed Vault unlock mode separating real Private Vault access from an isolated empty decoy view.
 */
enum class VaultSessionMode {
    LOCKED,
    UNLOCKED_REAL,
    UNLOCKED_DECOY,
}

/**
 * Authentication gate for Private Conversations (`VAULT_OWNED` UI access), completely decoupled
 * from the SQLCipher database key and Tink attachment keyset (`SPEC.md` Sections 4.15 & 5.1).
 *
 * PINs are stored solely as salted PBKDF2-HMAC-SHA256 (>= 600,000 iterations) hashes with
 * progressive throttling on failed attempts, persisted via Keystore-wrapped Tink AEAD in
 * `noBackupFilesDir`.
 */
@Singleton
@Suppress("TooManyFunctions", "LargeClass")
class VaultAuthSessionManager(
    private val pinStore: VaultPinStore = InMemoryVaultPinStore(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    inactivityTimeoutMillis: Long = DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
    private val pbkdf2Iterations: Int = DEFAULT_PBKDF2_ITERATIONS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    private val elapsedRealtimeMillis: () -> Long = { defaultMonotonicClockMillis() },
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
        elapsedRealtimeMillis = { SystemClock.elapsedRealtime() },
    )

    private val defaultInactivityTimeoutMillis: Long = inactivityTimeoutMillis
    private var lastVaultActivityMillis: Long = 0L
    private var lastAppActivityMillis: Long = 0L
    private var persistedAppLockEnabled: Boolean = false
    private var persistedBiometricUnlockEnabled: Boolean = true
    private var persistedInactivityTimeoutMillis: Long = inactivityTimeoutMillis
    private var persistedBackgroundGraceTimeoutMillis: Long = DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS
    private var persistedHideVaultEntryPoints: Boolean = false
    private var storedDecoySalt: ByteArray? = null
    private var storedDecoyPinHash: ByteArray? = null
    private var storedDecoyIterations: Int = pbkdf2Iterations
    private var appLockMutatedBeforeHydration: Boolean = false
    private var biometricUnlockMutatedBeforeHydration: Boolean = false
    private var timeoutMutatedBeforeHydration: Boolean = false
    private var backgroundGraceMutatedBeforeHydration: Boolean = false
    private var hideVaultEntryMutatedBeforeHydration: Boolean = false
    private var decoyPinMutatedBeforeHydration: Boolean = false
    private var sessionUnlockedBeforeHydration: Boolean = false
    private var pinConfigurationAuthorized: Boolean = false
    private var backgroundGraceArmedAtMonotonicMillis: Long? = null
    private var backgroundGraceDeadlineMonotonicMillis: Long? = null

    private val _vaultSessionMode = MutableStateFlow(VaultSessionMode.LOCKED)
    val vaultSessionMode: StateFlow<VaultSessionMode> = _vaultSessionMode.asStateFlow()

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private val _isHideVaultEntryPointsEnabled = MutableStateFlow(false)
    val isHideVaultEntryPointsEnabled: StateFlow<Boolean> = _isHideVaultEntryPointsEnabled.asStateFlow()

    private val _isDecoyPinConfigured = MutableStateFlow(false)
    val isDecoyPinConfigured: StateFlow<Boolean> = _isDecoyPinConfigured.asStateFlow()

    private val _isAppLockEnabled = MutableStateFlow(false)
    val isAppLockEnabled: StateFlow<Boolean> = _isAppLockEnabled.asStateFlow()

    private val _isBiometricUnlockEnabled = MutableStateFlow(true)
    val isBiometricUnlockEnabled: StateFlow<Boolean> = _isBiometricUnlockEnabled.asStateFlow()

    private val _isAppUnlocked = MutableStateFlow(false)
    val isAppUnlocked: StateFlow<Boolean> = _isAppUnlocked.asStateFlow()

    private val _inactivityTimeoutMillis = MutableStateFlow(inactivityTimeoutMillis)
    val inactivityTimeoutMillis: StateFlow<Long> = _inactivityTimeoutMillis.asStateFlow()

    private val _backgroundGraceTimeoutMillis = MutableStateFlow(DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS)
    val backgroundGraceTimeoutMillis: StateFlow<Long> = _backgroundGraceTimeoutMillis.asStateFlow()

    private val sessionCore =
        PinAuthSessionCore(
            adapter = VaultPinSessionAdapter(),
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

    private val isVaultSessionActiveLocked: Boolean
        get() = _vaultSessionMode.value != VaultSessionMode.LOCKED

    private val hasDecoyPinMaterialLocked: Boolean
        get() = storedDecoySalt != null && storedDecoyPinHash != null

    private val isBiometricUnlockAllowedLocked: Boolean
        get() =
            sessionCore.hasReadErrorLocked ||
                !sessionCore.hasPinMaterialLocked ||
                persistedBiometricUnlockEnabled

    private fun setVaultSessionModeLocked(mode: VaultSessionMode): Boolean {
        val previousMode = _vaultSessionMode.value
        _vaultSessionMode.value = mode
        _isUnlocked.value = mode == VaultSessionMode.UNLOCKED_REAL
        val leftRealUnlocked = previousMode == VaultSessionMode.UNLOCKED_REAL && mode != VaultSessionMode.UNLOCKED_REAL
        val enteredNonRealMode = mode == VaultSessionMode.LOCKED || mode == VaultSessionMode.UNLOCKED_DECOY
        return leftRealUnlocked || enteredNonRealMode
    }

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

    fun setAppLockEnabled(
        enabled: Boolean,
        unlockCurrentSession: Boolean = false,
    ) {
        sessionCore.mutateDomainAndEnqueueWrite {
            enforceAppLockTimeoutsLocked(clearGraceIfWithinWindow = false)
            val requiresAuthorization = !enabled || unlockCurrentSession
            if (requiresAuthorization) {
                val unauthenticatedSetupAllowed =
                    sessionCore.isHydratedOnceLocked &&
                        !sessionCore.hasReadErrorLocked &&
                        !persistedAppLockEnabled
                check(_isAppUnlocked.value || unauthenticatedSetupAllowed) {
                    "Authenticate to unlock App Lock before disabling or unlocking App Lock."
                }
            }
            persistedAppLockEnabled = enabled
            if (enabled && unlockCurrentSession) {
                lastAppActivityMillis = clockMillis()
            }
            val shouldUnlock = !enabled || unlockCurrentSession
            if (!sessionCore.isHydratedOnceLocked) {
                appLockMutatedBeforeHydration = true
                if (shouldUnlock) {
                    sessionUnlockedBeforeHydration = true
                }
            }
            clearBackgroundGraceDeadlineLocked()
            _isAppUnlocked.value = shouldUnlock
        }
    }

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        var shouldNotifyLocked = false
        try {
            sessionCore.mutateDomainAndEnqueueWrite {
                if (enforceExpiredVaultTimeoutLocked()) {
                    shouldNotifyLocked = true
                }
                if (!enabled) {
                    check(!sessionCore.hasReadErrorLocked && sessionCore.hasPinMaterialLocked) {
                        "Set up a Vault PIN before disabling biometric unlock."
                    }
                } else {
                    val requiresVaultUnlock =
                        !sessionCore.isHydratedOnceLocked ||
                            sessionCore.hasReadErrorLocked ||
                            (sessionCore.hasPinMaterialLocked && !persistedBiometricUnlockEnabled)
                    if (requiresVaultUnlock) {
                        check(_vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL) {
                            "Verify your Vault PIN or unlock Private Vault before re-enabling biometric unlock."
                        }
                    }
                }
                persistedBiometricUnlockEnabled = enabled
                if (!sessionCore.isHydratedOnceLocked) {
                    biometricUnlockMutatedBeforeHydration = true
                }
            }
        } finally {
            if (shouldNotifyLocked) {
                notifyLockListeners()
            }
        }
    }

    fun enableBiometricUnlockWithPin(pin: CharArray): Boolean {
        val verified = verifyPinInternal(pin, PinVerificationScope.ACTION_ONLY)
        if (!verified) return false
        sessionCore.mutateDomainAndEnqueueWrite {
            persistedBiometricUnlockEnabled = true
            if (!sessionCore.isHydratedOnceLocked) {
                biometricUnlockMutatedBeforeHydration = true
            }
        }
        return true
    }

    fun effectiveBackgroundGraceTimeoutMillis(): Long =
        effectiveBackgroundGraceTimeoutMillis(
            backgroundGraceTimeoutMillis = _backgroundGraceTimeoutMillis.value,
            inactivityTimeoutMillis = _inactivityTimeoutMillis.value,
        )

    fun setInactivityTimeoutMillis(timeoutMillis: Long) {
        require(timeoutMillis in SUPPORTED_INACTIVITY_TIMEOUTS_MILLIS) {
            "Unsupported inactivity timeout preset: $timeoutMillis ms."
        }
        sessionCore.mutateDomainAndEnqueueWrite {
            enforceAppLockTimeoutsLocked(clearGraceIfWithinWindow = false)
            check(
                sessionCore.isHydratedOnceLocked &&
                    !sessionCore.hasReadErrorLocked &&
                    (_isAppUnlocked.value || !persistedAppLockEnabled),
            ) {
                "Authenticate to unlock App Lock before changing the inactivity timeout."
            }
            persistedInactivityTimeoutMillis = timeoutMillis
            val clampedGrace =
                effectiveBackgroundGraceTimeoutMillis(
                    backgroundGraceTimeoutMillis = persistedBackgroundGraceTimeoutMillis,
                    inactivityTimeoutMillis = timeoutMillis,
                )
            if (clampedGrace != persistedBackgroundGraceTimeoutMillis) {
                persistedBackgroundGraceTimeoutMillis = clampedGrace
                if (clampedGrace == BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
                    clearBackgroundGraceDeadlineLocked()
                }
            }
        }
    }

    fun setBackgroundGraceTimeoutMillis(timeoutMillis: Long) {
        require(timeoutMillis in SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS) {
            "Unsupported background grace timeout preset: $timeoutMillis ms."
        }
        sessionCore.mutateDomainAndEnqueueWrite {
            enforceAppLockTimeoutsLocked(clearGraceIfWithinWindow = false)
            check(
                sessionCore.isHydratedOnceLocked &&
                    !sessionCore.hasReadErrorLocked &&
                    (_isAppUnlocked.value || !persistedAppLockEnabled),
            ) {
                "Authenticate to unlock App Lock before changing the background lock delay."
            }
            val effectiveGrace =
                effectiveBackgroundGraceTimeoutMillis(
                    backgroundGraceTimeoutMillis = timeoutMillis,
                    inactivityTimeoutMillis = persistedInactivityTimeoutMillis,
                )
            persistedBackgroundGraceTimeoutMillis = effectiveGrace
            if (effectiveGrace == BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
                clearBackgroundGraceDeadlineLocked()
            }
        }
    }

    fun setHideVaultEntryPoints(enabled: Boolean) {
        var shouldNotifyLocked = false
        try {
            sessionCore.mutateDomainAndEnqueueWrite {
                if (enforceExpiredVaultTimeoutLocked()) {
                    shouldNotifyLocked = true
                }
                check(_vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL) {
                    "Unlock Private Vault with your primary credential before changing Stealth Entry."
                }
                persistedHideVaultEntryPoints = enabled
                if (!sessionCore.isHydratedOnceLocked) {
                    hideVaultEntryMutatedBeforeHydration = true
                }
            }
        } finally {
            if (shouldNotifyLocked) {
                notifyLockListeners()
            }
        }
    }

    fun recoverHiddenVaultEntryPointsAfterBiometricVerification() {
        sessionCore.withStateLock {
            check(isBiometricUnlockAllowedLocked) {
                "Biometric unlock is disabled. Verify your Vault PIN to recover hidden Vault access."
            }
        }
        sessionCore.recordBiometricSuccess { _ ->
            check(isBiometricUnlockAllowedLocked) {
                "Biometric unlock is disabled. Verify your Vault PIN to recover hidden Vault access."
            }
            // Do not unlock Private Vault; only restore visible entry points.
        }
        sessionCore.mutateDomainAndEnqueueWrite {
            check(isBiometricUnlockAllowedLocked) {
                "Biometric unlock is disabled. Verify your Vault PIN to recover hidden Vault access."
            }
            persistedHideVaultEntryPoints = false
            if (!sessionCore.isHydratedOnceLocked) {
                hideVaultEntryMutatedBeforeHydration = true
            }
        }
    }

    fun recoverHiddenVaultEntryPointsWithPin(pin: CharArray): Boolean {
        val verified = verifyPinInternal(pin, PinVerificationScope.ACTION_ONLY)
        if (!verified) return false
        sessionCore.mutateDomainAndEnqueueWrite {
            persistedHideVaultEntryPoints = false
            if (!sessionCore.isHydratedOnceLocked) {
                hideVaultEntryMutatedBeforeHydration = true
            }
        }
        return true
    }

    fun lockVaultSession() {
        val shouldNotifyLocked =
            sessionCore.withStateLock {
                setVaultSessionModeLocked(VaultSessionMode.LOCKED)
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    fun revokePinConfigurationAuthorization() {
        sessionCore.withStateLock {
            pinConfigurationAuthorized = false
        }
    }

    fun canBootstrapInitialPin(hasExistingProtectedVaultItems: Boolean = false): Boolean =
        sessionCore.withStateLock {
            canBootstrapInitialPinLocked(hasExistingProtectedVaultItems)
        }

    fun configureVaultPin(
        pin: CharArray,
        hasExistingProtectedVaultItems: Boolean = false,
    ) {
        var isInitialBootstrap = false
        var shouldNotifyLocked = false
        val collidesWithExistingDecoy = matchesDecoyPinWithoutZeroizingInput(pin)
        try {
            sessionCore.configurePin(
                pin = pin,
                domainLabel = "Vault PIN",
                requireAuthorizedLocked = {
                    if (enforceExpiredVaultTimeoutLocked()) {
                        shouldNotifyLocked = true
                    }
                    requireVaultPinConfigAuthorizedLocked(hasExistingProtectedVaultItems)
                    isInitialBootstrap =
                        !_isUnlocked.value &&
                        !pinConfigurationAuthorized &&
                        canBootstrapInitialPinLocked(hasExistingProtectedVaultItems)
                },
                onCommittedLocked = {
                    pinConfigurationAuthorized = false
                    if (collidesWithExistingDecoy) {
                        clearDecoyPinMaterialLocked()
                        if (!sessionCore.isHydratedOnceLocked) {
                            decoyPinMutatedBeforeHydration = true
                        }
                    }
                    if (isInitialBootstrap) {
                        val now = clockMillis()
                        lastVaultActivityMillis = now
                        lastAppActivityMillis = now
                        setVaultSessionModeLocked(VaultSessionMode.UNLOCKED_REAL)
                        _isAppUnlocked.value = true
                    }
                },
            )
            if (collidesWithExistingDecoy) {
                sessionCore.mutateDomainAndEnqueueWrite {
                    clearDecoyPinMaterialLocked()
                }
            }
        } finally {
            if (shouldNotifyLocked) {
                notifyLockListeners()
            }
        }
    }

    fun configureDecoyVaultPin(pin: CharArray) {
        var committed = false
        var shouldNotifyLocked = false
        var decoySalt: ByteArray? = null
        var decoyHash: ByteArray? = null
        try {
            PinAuthSessionCore.validatePinFormat(pin = pin, domainLabel = "Decoy Vault PIN")
            sessionCore.withStateLock {
                if (enforceExpiredVaultTimeoutLocked()) {
                    shouldNotifyLocked = true
                }
                requireRealVaultUnlockedForDecoyConfigLocked()
            }
            require(!sessionCore.matchesPrimaryPinWithoutZeroizingInput(pin)) {
                "Decoy PIN must be different from your primary Vault PIN."
            }
            val salt = sessionCore.generateSalt().also { decoySalt = it }
            val hash = PinAuthSessionCore.derivePinHash(pin, salt, pbkdf2Iterations).also { decoyHash = it }
            val encoder = Base64.getEncoder()
            sessionCore.commitDomainStateAtomically(
                buildCandidateLocked = {
                    if (enforceExpiredVaultTimeoutLocked()) {
                        shouldNotifyLocked = true
                    }
                    requireRealVaultUnlockedForDecoyConfigLocked()
                    sessionCore.buildCurrentRecordLocked().copy(
                        decoySaltBase64 = encoder.encodeToString(salt),
                        decoyPinHashBase64 = encoder.encodeToString(hash),
                        decoyPbkdf2Iterations = pbkdf2Iterations,
                    )
                },
                onCommittedLocked = {
                    clearDecoyPinMaterialLocked()
                    storedDecoySalt = salt
                    storedDecoyPinHash = hash
                    storedDecoyIterations = pbkdf2Iterations
                    if (!sessionCore.isHydratedOnceLocked) {
                        decoyPinMutatedBeforeHydration = true
                    }
                    committed = true
                },
            )
        } finally {
            SecretMemory.zeroize(pin)
            if (!committed) {
                decoySalt?.let { SecretMemory.zeroize(it) }
                decoyHash?.let { SecretMemory.zeroize(it) }
            }
            if (shouldNotifyLocked) {
                notifyLockListeners()
            }
        }
    }

    fun clearDecoyVaultPin() {
        var shouldNotifyLocked = false
        try {
            sessionCore.mutateDomainAndEnqueueWrite {
                if (enforceExpiredVaultTimeoutLocked()) {
                    shouldNotifyLocked = true
                }
                check(_vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL) {
                    "Unlock Private Vault with your primary credential before removing the Decoy PIN."
                }
                clearDecoyPinMaterialLocked()
                if (!sessionCore.isHydratedOnceLocked) {
                    decoyPinMutatedBeforeHydration = true
                }
            }
        } finally {
            if (shouldNotifyLocked) {
                notifyLockListeners()
            }
        }
    }

    private fun requireRealVaultUnlockedForDecoyConfigLocked() {
        check(_vaultSessionMode.value == VaultSessionMode.UNLOCKED_REAL) {
            "Unlock Private Vault with your primary credential before configuring a Decoy PIN."
        }
        check(!sessionCore.hasReadErrorLocked && sessionCore.hasPinMaterialLocked) {
            "Set up a primary Vault PIN before configuring a Decoy PIN."
        }
    }

    private fun clearDecoyPinMaterialLocked() {
        storedDecoySalt?.let { SecretMemory.zeroize(it) }
        storedDecoyPinHash?.let { SecretMemory.zeroize(it) }
        storedDecoySalt = null
        storedDecoyPinHash = null
        storedDecoyIterations = pbkdf2Iterations
    }

    private fun matchesDecoyPinWithoutZeroizingInput(pin: CharArray): Boolean {
        val decoyCopy =
            sessionCore.withStateLock {
                val salt = storedDecoySalt ?: return@withStateLock null
                val hash = storedDecoyPinHash ?: return@withStateLock null
                SecondaryPinCredential(salt = salt.copyOf(), hash = hash.copyOf(), iterations = storedDecoyIterations)
            } ?: return false
        val candidate = PinAuthSessionCore.derivePinHash(pin, decoyCopy.salt, decoyCopy.iterations)
        return try {
            SecretMemory.constantTimeEquals(decoyCopy.hash, candidate)
        } finally {
            SecretMemory.zeroize(candidate)
            SecretMemory.zeroize(decoyCopy.salt)
            SecretMemory.zeroize(decoyCopy.hash)
        }
    }

    private fun canBootstrapInitialPinLocked(hasExistingProtectedVaultItems: Boolean): Boolean =
        sessionCore.isHydratedOnceLocked &&
            !sessionCore.hasReadErrorLocked &&
            !sessionCore.hasPinMaterialLocked &&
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

    fun unlockVaultWithPinForMode(pin: CharArray): VaultSessionMode {
        var shouldNotifyLocked = false
        val outcome =
            sessionCore.verifyPinWithSecondary(
                pin = pin,
                surface = PinIntrusionSurface.VAULT,
                evaluateSecondaryWhenAbsent = true,
                secondaryCredentialProviderLocked = {
                    val salt = storedDecoySalt
                    val hash = storedDecoyPinHash
                    if (salt != null && hash != null) {
                        SecondaryPinCredential(salt = salt, hash = hash, iterations = storedDecoyIterations)
                    } else {
                        null
                    }
                },
            ) { matchOutcome, postNow ->
                if (!sessionCore.isHydratedOnceLocked && matchOutcome != DualPinMatchOutcome.NO_MATCH) {
                    sessionUnlockedBeforeHydration = true
                }
                when (matchOutcome) {
                    DualPinMatchOutcome.PRIMARY -> {
                        lastVaultActivityMillis = postNow
                        setVaultSessionModeLocked(VaultSessionMode.UNLOCKED_REAL)
                    }

                    DualPinMatchOutcome.SECONDARY -> {
                        lastVaultActivityMillis = postNow
                        shouldNotifyLocked = setVaultSessionModeLocked(VaultSessionMode.UNLOCKED_DECOY)
                    }

                    DualPinMatchOutcome.NO_MATCH -> {
                        shouldNotifyLocked = setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                    }
                }
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
        return when (outcome) {
            DualPinMatchOutcome.PRIMARY -> VaultSessionMode.UNLOCKED_REAL
            DualPinMatchOutcome.SECONDARY -> VaultSessionMode.UNLOCKED_DECOY
            DualPinMatchOutcome.NO_MATCH -> VaultSessionMode.LOCKED
        }
    }

    fun unlockVaultWithPin(pin: CharArray): Boolean = unlockVaultWithPinForMode(pin) == VaultSessionMode.UNLOCKED_REAL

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
        sessionCore.withStateLock {
            check(isBiometricUnlockAllowedLocked) {
                "Biometric unlock is disabled. Verify your Vault PIN instead."
            }
        }
        sessionCore.recordBiometricSuccess { now ->
            check(isBiometricUnlockAllowedLocked) {
                "Biometric unlock is disabled. Verify your Vault PIN instead."
            }
            if (!sessionCore.isHydratedOnceLocked && scope != PinVerificationScope.ACTION_ONLY) {
                sessionUnlockedBeforeHydration = true
            }
            applyScopeUnlockLocked(scope = scope, nowMillis = now)
            if (allowPinConfiguration) {
                pinConfigurationAuthorized = true
            }
        }
    }

    private fun verifyPinInternal(
        pin: CharArray,
        scope: PinVerificationScope,
    ): Boolean {
        var shouldNotifyLocked = false
        val verified =
            sessionCore.verifyPin(
                pin = pin,
                surface =
                    when (scope) {
                        PinVerificationScope.VAULT -> PinIntrusionSurface.VAULT
                        PinVerificationScope.APP -> PinIntrusionSurface.APP_LOCK
                        PinVerificationScope.ACTION_ONLY -> PinIntrusionSurface.ACTION_ONLY
                    },
            ) { matched, postNow ->
                if (!sessionCore.isHydratedOnceLocked && matched && scope != PinVerificationScope.ACTION_ONLY) {
                    sessionUnlockedBeforeHydration = true
                }
                if (matched) {
                    applyScopeUnlockLocked(scope = scope, nowMillis = postNow)
                } else {
                    when (scope) {
                        PinVerificationScope.VAULT -> {
                            shouldNotifyLocked = setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                        }
                        PinVerificationScope.APP -> _isAppUnlocked.value = false
                        PinVerificationScope.ACTION_ONLY -> Unit
                    }
                }
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
        return verified
    }

    private fun applyScopeUnlockLocked(
        scope: PinVerificationScope,
        nowMillis: Long,
    ) {
        when (scope) {
            PinVerificationScope.VAULT -> {
                lastVaultActivityMillis = nowMillis
                setVaultSessionModeLocked(VaultSessionMode.UNLOCKED_REAL)
            }

            PinVerificationScope.APP -> {
                lastAppActivityMillis = nowMillis
                clearBackgroundGraceDeadlineLocked()
                _isAppUnlocked.value = true
            }

            PinVerificationScope.ACTION_ONLY -> Unit
        }
    }

    fun remainingThrottleMillis(nowMillis: Long = clockMillis()): Long = sessionCore.remainingThrottleMillis(nowMillis)

    fun isThrottled(nowMillis: Long = clockMillis()): Boolean = sessionCore.isThrottled(nowMillis)

    fun currentTimeMillis(): Long = clockMillis()

    fun onVaultUserInteraction() {
        val shouldNotifyLocked =
            sessionCore.withStateLock {
                val now = clockMillis()
                if (isVaultSessionActiveLocked) {
                    if (now - lastVaultActivityMillis > persistedInactivityTimeoutMillis) {
                        setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                    } else {
                        lastVaultActivityMillis = now
                        false
                    }
                } else {
                    false
                }
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    fun onAppUserInteraction() {
        sessionCore.withStateLock {
            if (evaluateBackgroundGraceLocked(clearIfWithinGrace = true)) {
                return@withStateLock
            }
            val now = clockMillis()
            val appLockActive = persistedAppLockEnabled || sessionCore.hasReadErrorLocked
            if (_isAppUnlocked.value && appLockActive) {
                if (now - lastAppActivityMillis > persistedInactivityTimeoutMillis) {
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
        val shouldNotifyLocked =
            sessionCore.withStateLock {
                var notifyLocked = false
                val now = clockMillis()
                if (isVaultSessionActiveLocked) {
                    if (now - lastVaultActivityMillis > persistedInactivityTimeoutMillis) {
                        notifyLocked = setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                    } else {
                        lastVaultActivityMillis = now
                    }
                }
                if (!evaluateBackgroundGraceLocked(clearIfWithinGrace = true) && _isAppUnlocked.value) {
                    if (now - lastAppActivityMillis > persistedInactivityTimeoutMillis) {
                        _isAppUnlocked.value = false
                    } else {
                        lastAppActivityMillis = now
                    }
                }
                notifyLocked
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    fun checkVaultAutoLockOnTimeout() {
        val shouldNotifyLocked =
            sessionCore.withStateLock {
                enforceExpiredVaultTimeoutLocked()
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    private fun enforceExpiredVaultTimeoutLocked(): Boolean {
        val now = clockMillis()
        return if (isVaultSessionActiveLocked && now - lastVaultActivityMillis >= persistedInactivityTimeoutMillis) {
            setVaultSessionModeLocked(VaultSessionMode.LOCKED)
        } else {
            false
        }
    }

    fun checkAppLockAutoLockOnTimeout() {
        enforceAppLockTimeouts(clearGraceIfWithinWindow = true)
    }

    fun enforceExpiredAppLockTimeouts() {
        enforceAppLockTimeouts(clearGraceIfWithinWindow = false)
    }

    private fun enforceAppLockTimeouts(clearGraceIfWithinWindow: Boolean) {
        sessionCore.withStateLock {
            enforceAppLockTimeoutsLocked(clearGraceIfWithinWindow = clearGraceIfWithinWindow)
        }
    }

    private fun enforceAppLockTimeoutsLocked(clearGraceIfWithinWindow: Boolean) {
        if (evaluateBackgroundGraceLocked(clearIfWithinGrace = clearGraceIfWithinWindow)) {
            return
        }
        val now = clockMillis()
        val appLockActive = persistedAppLockEnabled || sessionCore.hasReadErrorLocked
        if (_isAppUnlocked.value &&
            appLockActive &&
            now - lastAppActivityMillis >= persistedInactivityTimeoutMillis
        ) {
            clearBackgroundGraceDeadlineLocked()
            _isAppUnlocked.value = false
        }
    }

    fun checkAutoLockOnTimeout() {
        val shouldNotifyLocked =
            sessionCore.withStateLock {
                var notifyLocked = false
                val now = clockMillis()
                if (isVaultSessionActiveLocked && now - lastVaultActivityMillis >= persistedInactivityTimeoutMillis) {
                    notifyLocked = setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                }
                if (!evaluateBackgroundGraceLocked(clearIfWithinGrace = true) &&
                    _isAppUnlocked.value &&
                    now - lastAppActivityMillis >= persistedInactivityTimeoutMillis
                ) {
                    _isAppUnlocked.value = false
                }
                notifyLocked
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    fun nextAutoLockDelayMillis(): Long? =
        sessionCore.withStateLock {
            val now = clockMillis()
            val timeout = persistedInactivityTimeoutMillis
            var smallestRemaining: Long? = null
            if (isVaultSessionActiveLocked) {
                val remaining = (timeout - (now - lastVaultActivityMillis)).coerceAtLeast(0L)
                smallestRemaining = remaining
            }
            val appLockActive = persistedAppLockEnabled || sessionCore.hasReadErrorLocked
            if (_isAppUnlocked.value && appLockActive) {
                var remaining = (timeout - (now - lastAppActivityMillis)).coerceAtLeast(0L)
                val graceDeadline = backgroundGraceDeadlineMonotonicMillis
                if (graceDeadline != null) {
                    val nowMonotonic = elapsedRealtimeMillis()
                    val armedAt = backgroundGraceArmedAtMonotonicMillis
                    val graceRemaining =
                        if (armedAt != null && nowMonotonic < armedAt) {
                            0L
                        } else {
                            (graceDeadline - nowMonotonic).coerceAtLeast(0L)
                        }
                    remaining = minOf(remaining, graceRemaining)
                }
                smallestRemaining = smallestRemaining?.let { minOf(it, remaining) } ?: remaining
            }
            smallestRemaining
        }

    fun lockSessionOnBackground() {
        val shouldNotifyLocked =
            sessionCore.withStateLock {
                pinConfigurationAuthorized = false
                val notifyLocked = setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                val graceMillis = persistedBackgroundGraceTimeoutMillis
                val canDeferAppLock =
                    _isAppUnlocked.value &&
                        graceMillis > BACKGROUND_GRACE_IMMEDIATE_MILLIS &&
                        sessionCore.isHydratedOnceLocked &&
                        !sessionCore.hasReadErrorLocked
                if (canDeferAppLock) {
                    armOrTightenBackgroundGraceLocked(graceMillis)
                } else {
                    clearBackgroundGraceDeadlineLocked()
                    _isAppUnlocked.value = false
                }
                notifyLocked
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    fun lockSession() {
        val shouldNotifyLocked =
            sessionCore.withStateLock {
                pinConfigurationAuthorized = false
                clearBackgroundGraceDeadlineLocked()
                val notifyLocked = setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                _isAppUnlocked.value = false
                notifyLocked
            }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    private fun armOrTightenBackgroundGraceLocked(graceMillis: Long) {
        val nowWall = clockMillis()
        val elapsedInactivity = (nowWall - lastAppActivityMillis).coerceAtLeast(0L)
        val remainingInactivityMillis =
            if (persistedAppLockEnabled) {
                persistedInactivityTimeoutMillis - elapsedInactivity
            } else {
                graceMillis
            }
        if (remainingInactivityMillis <= 0L) {
            clearBackgroundGraceDeadlineLocked()
            _isAppUnlocked.value = false
            return
        }
        val effectiveGraceMillis = minOf(graceMillis, remainingInactivityMillis)
        val nowMonotonic = elapsedRealtimeMillis()
        val existingDeadline = backgroundGraceDeadlineMonotonicMillis
        val existingArmedAt = backgroundGraceArmedAtMonotonicMillis
        if (existingDeadline != null) {
            val clockRegressed = existingArmedAt != null && nowMonotonic < existingArmedAt
            if (clockRegressed || nowMonotonic >= existingDeadline) {
                clearBackgroundGraceDeadlineLocked()
                _isAppUnlocked.value = false
                return
            }
            val candidateDeadline = safeAddMillis(nowMonotonic, effectiveGraceMillis)
            backgroundGraceDeadlineMonotonicMillis = minOf(existingDeadline, candidateDeadline)
        } else {
            backgroundGraceArmedAtMonotonicMillis = nowMonotonic
            backgroundGraceDeadlineMonotonicMillis = safeAddMillis(nowMonotonic, effectiveGraceMillis)
        }
    }

    private fun evaluateBackgroundGraceLocked(clearIfWithinGrace: Boolean): Boolean {
        val deadline = backgroundGraceDeadlineMonotonicMillis ?: return false
        val armedAt = backgroundGraceArmedAtMonotonicMillis
        val nowMonotonic = elapsedRealtimeMillis()
        val clockRegressed = armedAt != null && nowMonotonic < armedAt
        val expired = nowMonotonic >= deadline
        if (sessionCore.hasReadErrorLocked || clockRegressed || expired) {
            clearBackgroundGraceDeadlineLocked()
            _isAppUnlocked.value = false
            return true
        }
        if (clearIfWithinGrace) {
            clearBackgroundGraceDeadlineLocked()
        }
        return false
    }

    private fun clearBackgroundGraceDeadlineLocked() {
        backgroundGraceArmedAtMonotonicMillis = null
        backgroundGraceDeadlineMonotonicMillis = null
    }

    private fun safeAddMillis(
        base: Long,
        delta: Long,
    ): Long = if (delta >= Long.MAX_VALUE - base) Long.MAX_VALUE else base + delta

    fun clearForErasure() {
        var shouldNotifyLocked = false
        sessionCore.clearForErasure {
            lastVaultActivityMillis = 0L
            lastAppActivityMillis = 0L
            persistedAppLockEnabled = false
            persistedBiometricUnlockEnabled = true
            persistedInactivityTimeoutMillis = defaultInactivityTimeoutMillis
            persistedBackgroundGraceTimeoutMillis = DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS
            persistedHideVaultEntryPoints = false
            clearDecoyPinMaterialLocked()
            clearBackgroundGraceDeadlineLocked()
            pinConfigurationAuthorized = false
            if (!sessionCore.isHydratedOnceLocked) {
                appLockMutatedBeforeHydration = true
                biometricUnlockMutatedBeforeHydration = true
                timeoutMutatedBeforeHydration = true
                backgroundGraceMutatedBeforeHydration = true
                hideVaultEntryMutatedBeforeHydration = true
                decoyPinMutatedBeforeHydration = true
                sessionUnlockedBeforeHydration = true
            }
            shouldNotifyLocked = setVaultSessionModeLocked(VaultSessionMode.LOCKED)
            _isAppUnlocked.value = false
        }
        if (shouldNotifyLocked) {
            notifyLockListeners()
        }
    }

    private inner class VaultPinSessionAdapter : PinSessionAdapter<VaultPinRecord> {
        override fun readRecord(): VaultPinRecord = pinStore.read()

        override fun writeRecord(record: VaultPinRecord) = pinStore.write(record)

        override fun clearRecord() = pinStore.clear()

        override fun extractSnapshot(record: VaultPinRecord): PinCredentialSnapshot =
            PinCredentialSnapshot(
                saltBase64 = record.saltBase64,
                pinHashBase64 = record.pinHashBase64,
                pbkdf2Iterations = record.pbkdf2Iterations,
                failedAttempts = record.failedAttempts,
                throttledUntilMillis = record.throttledUntilMillis,
                unacknowledgedFailedAttempts = record.unacknowledgedFailedAttempts,
                intrusionAuditEntries = record.intrusionAuditEntries,
            )

        override fun buildRecord(snapshot: PinCredentialSnapshot): VaultPinRecord {
            val encoder = Base64.getEncoder()
            return VaultPinRecord(
                saltBase64 = snapshot.saltBase64,
                pinHashBase64 = snapshot.pinHashBase64,
                pbkdf2Iterations = snapshot.pbkdf2Iterations,
                failedAttempts = snapshot.failedAttempts,
                throttledUntilMillis = snapshot.throttledUntilMillis,
                appLockEnabled = persistedAppLockEnabled,
                inactivityTimeoutMillis = persistedInactivityTimeoutMillis,
                backgroundGraceTimeoutMillis = persistedBackgroundGraceTimeoutMillis,
                unacknowledgedFailedAttempts = snapshot.unacknowledgedFailedAttempts,
                intrusionAuditEntries = snapshot.intrusionAuditEntries,
                hideVaultEntryPoints = persistedHideVaultEntryPoints,
                decoySaltBase64 = storedDecoySalt?.let { encoder.encodeToString(it) },
                decoyPinHashBase64 = storedDecoyPinHash?.let { encoder.encodeToString(it) },
                decoyPbkdf2Iterations = storedDecoyIterations,
                biometricUnlockEnabled = persistedBiometricUnlockEnabled,
            )
        }

        override fun onHydratedFailureLocked() {
            if (!appLockMutatedBeforeHydration) {
                persistedAppLockEnabled = true
            }
            if (!biometricUnlockMutatedBeforeHydration) {
                persistedBiometricUnlockEnabled = true
            }
            if (!backgroundGraceMutatedBeforeHydration) {
                persistedBackgroundGraceTimeoutMillis = DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS
            }
            clearBackgroundGraceDeadlineLocked()
            if (!decoyPinMutatedBeforeHydration) {
                clearDecoyPinMaterialLocked()
            }
            if (!sessionUnlockedBeforeHydration) {
                setVaultSessionModeLocked(VaultSessionMode.LOCKED)
                _isAppUnlocked.value = false
            }
        }

        override fun onHydratedRecordLocked(
            record: VaultPinRecord,
            hasReadError: Boolean,
        ) {
            if (!appLockMutatedBeforeHydration) {
                persistedAppLockEnabled = hasReadError || record.appLockEnabled
            }
            if (!biometricUnlockMutatedBeforeHydration) {
                persistedBiometricUnlockEnabled =
                    if (hasReadError || !record.isPinConfigured) {
                        true
                    } else {
                        record.biometricUnlockEnabled
                    }
            }
            if (!timeoutMutatedBeforeHydration) {
                val keepCustomDefault =
                    defaultInactivityTimeoutMillis != DEFAULT_INACTIVITY_TIMEOUT_MILLIS &&
                        record.inactivityTimeoutMillis == DEFAULT_INACTIVITY_TIMEOUT_MILLIS
                if (!keepCustomDefault) {
                    persistedInactivityTimeoutMillis =
                        record.inactivityTimeoutMillis.takeIf { it in SUPPORTED_INACTIVITY_TIMEOUTS_MILLIS }
                            ?: DEFAULT_INACTIVITY_TIMEOUT_MILLIS
                }
            }
            hydrateBackgroundGraceLocked(record = record, hasReadError = hasReadError)
            if (!hideVaultEntryMutatedBeforeHydration) {
                persistedHideVaultEntryPoints = record.hideVaultEntryPoints
            }
            if (!decoyPinMutatedBeforeHydration) {
                hydrateDecoyPinLocked(record = record, hasPrimaryReadError = hasReadError)
            }
            if (!sessionUnlockedBeforeHydration) {
                _isAppUnlocked.value = false
            }
        }

        private fun hydrateBackgroundGraceLocked(
            record: VaultPinRecord,
            hasReadError: Boolean,
        ) {
            if (!backgroundGraceMutatedBeforeHydration) {
                persistedBackgroundGraceTimeoutMillis =
                    if (hasReadError) {
                        DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS
                    } else {
                        val hydratedGrace =
                            record.backgroundGraceTimeoutMillis.takeIf {
                                it in SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS
                            } ?: DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS
                        effectiveBackgroundGraceTimeoutMillis(
                            backgroundGraceTimeoutMillis = hydratedGrace,
                            inactivityTimeoutMillis = persistedInactivityTimeoutMillis,
                        )
                    }
            }
            if (hasReadError) {
                clearBackgroundGraceDeadlineLocked()
            }
        }

        private fun hydrateDecoyPinLocked(
            record: VaultPinRecord,
            hasPrimaryReadError: Boolean,
        ) {
            clearDecoyPinMaterialLocked()
            if (hasPrimaryReadError) return
            val saltBase64 = record.decoySaltBase64
            val hashBase64 = record.decoyPinHashBase64
            if (saltBase64.isNullOrBlank() || hashBase64.isNullOrBlank()) return
            val decodedSalt = runCatching { Base64.getDecoder().decode(saltBase64) }.getOrNull()
            val decodedHash = runCatching { Base64.getDecoder().decode(hashBase64) }.getOrNull()
            if (decodedSalt != null && decodedHash != null) {
                storedDecoySalt = decodedSalt
                storedDecoyPinHash = decodedHash
                storedDecoyIterations =
                    if (record.decoyPbkdf2Iterations > 0) record.decoyPbkdf2Iterations else pbkdf2Iterations
            }
        }

        override fun hasPersistedCredentialLocked(
            hasReadError: Boolean,
            hasPinMaterial: Boolean,
        ): Boolean = hasPinMaterial

        override fun onStatePublishedLocked(hasReadError: Boolean) {
            // Fail closed: storage/decryption read errors must never reset isAppLockEnabled to false.
            _isAppLockEnabled.value = hasReadError || persistedAppLockEnabled
            _isBiometricUnlockEnabled.value = hasReadError || persistedBiometricUnlockEnabled
            _inactivityTimeoutMillis.value = persistedInactivityTimeoutMillis
            _backgroundGraceTimeoutMillis.value =
                if (hasReadError) {
                    DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS
                } else {
                    persistedBackgroundGraceTimeoutMillis
                }
            _isHideVaultEntryPointsEnabled.value = persistedHideVaultEntryPoints
            _isDecoyPinConfigured.value = !hasReadError && hasDecoyPinMaterialLocked
        }
    }

    private enum class PinVerificationScope {
        VAULT,
        APP,
        ACTION_ONLY,
    }

    companion object {
        const val MIN_PIN_LENGTH = PinAuthSessionCore.MIN_PIN_LENGTH
        const val MAX_PIN_LENGTH = PinAuthSessionCore.MAX_PIN_LENGTH
        const val INACTIVITY_TIMEOUT_1_MIN_MILLIS = 1L * 60L * 1000L
        const val DEFAULT_INACTIVITY_TIMEOUT_MILLIS = PinAuthSessionCore.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        const val INACTIVITY_TIMEOUT_5_MIN_MILLIS = DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        const val INACTIVITY_TIMEOUT_15_MIN_MILLIS = 15L * 60L * 1000L
        const val INACTIVITY_TIMEOUT_30_MIN_MILLIS = 30L * 60L * 1000L
        val SUPPORTED_INACTIVITY_TIMEOUTS_MILLIS: List<Long> =
            listOf(
                INACTIVITY_TIMEOUT_1_MIN_MILLIS,
                INACTIVITY_TIMEOUT_5_MIN_MILLIS,
                INACTIVITY_TIMEOUT_15_MIN_MILLIS,
                INACTIVITY_TIMEOUT_30_MIN_MILLIS,
            )
        const val BACKGROUND_GRACE_IMMEDIATE_MILLIS = 0L
        const val DEFAULT_BACKGROUND_GRACE_TIMEOUT_MILLIS = BACKGROUND_GRACE_IMMEDIATE_MILLIS
        const val BACKGROUND_GRACE_30_SEC_MILLIS = 30_000L
        const val BACKGROUND_GRACE_1_MIN_MILLIS = 60_000L
        const val BACKGROUND_GRACE_5_MIN_MILLIS = 5L * 60L * 1000L
        val SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS: List<Long> =
            listOf(
                BACKGROUND_GRACE_IMMEDIATE_MILLIS,
                BACKGROUND_GRACE_30_SEC_MILLIS,
                BACKGROUND_GRACE_1_MIN_MILLIS,
                BACKGROUND_GRACE_5_MIN_MILLIS,
            )

        fun effectiveBackgroundGraceTimeoutMillis(
            backgroundGraceTimeoutMillis: Long,
            inactivityTimeoutMillis: Long,
        ): Long {
            if (backgroundGraceTimeoutMillis <= BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
                return BACKGROUND_GRACE_IMMEDIATE_MILLIS
            }
            val cappedMillis = minOf(backgroundGraceTimeoutMillis, inactivityTimeoutMillis)
            return SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS
                .lastOrNull { it <= cappedMillis }
                ?: BACKGROUND_GRACE_IMMEDIATE_MILLIS
        }

        const val DEFAULT_PBKDF2_ITERATIONS = PinAuthSessionCore.DEFAULT_PBKDF2_ITERATIONS

        private fun defaultMonotonicClockMillis(): Long =
            try {
                SystemClock.elapsedRealtime()
            } catch (_: RuntimeException) {
                System.nanoTime() / 1_000_000L
            }

        private val lockListeners = CopyOnWriteArraySet<() -> Unit>()

        fun registerLockListener(listener: () -> Unit) {
            lockListeners.add(listener)
        }

        fun unregisterLockListener(listener: () -> Unit) {
            lockListeners.remove(listener)
        }

        private fun notifyLockListeners() {
            for (listener in lockListeners) {
                runCatching { listener() }
            }
        }
    }
}
