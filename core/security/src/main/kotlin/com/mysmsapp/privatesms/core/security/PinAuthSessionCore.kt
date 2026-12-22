package com.mysmsapp.privatesms.core.security

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal enum class DualPinMatchOutcome {
    PRIMARY,
    SECONDARY,
    NO_MATCH,
}

internal class SecondaryPinCredential(
    val salt: ByteArray,
    val hash: ByteArray,
    val iterations: Int,
) {
    fun copy(): SecondaryPinCredential =
        SecondaryPinCredential(
            salt = salt.copyOf(),
            hash = hash.copyOf(),
            iterations = iterations,
        )
}

internal data class PinCredentialSnapshot(
    val saltBase64: String?,
    val pinHashBase64: String?,
    val pbkdf2Iterations: Int,
    val failedAttempts: Int,
    val throttledUntilMillis: Long,
    val unacknowledgedFailedAttempts: Int = 0,
    val intrusionAuditEntries: List<PinIntrusionAuditEntry> = emptyList(),
)

internal interface PinSessionAdapter<R : Any> {
    fun readRecord(): R

    fun writeRecord(record: R)

    fun clearRecord() {}

    fun extractSnapshot(record: R): PinCredentialSnapshot

    fun buildRecord(snapshot: PinCredentialSnapshot): R

    fun onHydratedFailureLocked()

    fun onHydratedRecordLocked(
        record: R,
        hasReadError: Boolean,
    )

    fun hasPersistedCredentialLocked(
        hasReadError: Boolean,
        hasPinMaterial: Boolean,
    ): Boolean

    fun onStatePublishedLocked(hasReadError: Boolean)
}

/**
 * Shared internal PIN authentication engine for Private Vault and Finance Passbook.
 *
 * Owns PIN format validation, PBKDF2-HMAC-SHA256 derivation, fail-closed hydration and Base64
 * decoding, atomic persist-before-mutate PIN commits with deterministic [SecretMemory.zeroize],
 * constant-time verification, exponential backoff throttling, and serialized background writes.
 */
@Suppress("TooManyFunctions")
internal class PinAuthSessionCore<R : Any>(
    private val adapter: PinSessionAdapter<R>,
    private val clockMillis: () -> Long,
    private val pbkdf2Iterations: Int,
    ioDispatcher: CoroutineDispatcher,
    private val saltGenerator: () -> ByteArray = defaultSaltGenerator,
) {
    private val lock = Any()
    private var storedSalt: ByteArray? = null
    private var storedPinHash: ByteArray? = null
    private var storedIterations: Int = pbkdf2Iterations
    private var failedAttemptsCount: Int = 0
    private var throttledUntilMs: Long = 0L
    private var unacknowledgedFailedAttemptsCount: Int = 0
    private var intrusionAuditLog: List<PinIntrusionAuditEntry> = emptyList()
    private var persistedReadError: Boolean = false
    private var requestedWriteGeneration: Long = 0L
    private var hydratedOnce: Boolean = false
    private var pinMutatedBeforeHydration: Boolean = false
    private var throttleMutatedBeforeHydration: Boolean = false
    private var auditMutatedBeforeHydration: Boolean = false

    private val _isPinConfigured = MutableStateFlow(false)
    val isPinConfigured: StateFlow<Boolean> = _isPinConfigured.asStateFlow()

    private val _hasPinStorageReadError = MutableStateFlow(false)
    val hasPinStorageReadError: StateFlow<Boolean> = _hasPinStorageReadError.asStateFlow()

    private val _failedAttempts = MutableStateFlow(0)
    val failedAttempts: StateFlow<Int> = _failedAttempts.asStateFlow()

    private val _throttledUntilMillis = MutableStateFlow(0L)
    val throttledUntilMillis: StateFlow<Long> = _throttledUntilMillis.asStateFlow()

    private val _unacknowledgedFailedAttempts = MutableStateFlow(0)
    val unacknowledgedFailedAttempts: StateFlow<Int> = _unacknowledgedFailedAttempts.asStateFlow()

    private val _intrusionAuditEntries = MutableStateFlow<List<PinIntrusionAuditEntry>>(emptyList())
    val intrusionAuditEntries: StateFlow<List<PinIntrusionAuditEntry>> = _intrusionAuditEntries.asStateFlow()

    private val persistenceActor =
        SerializedPinStoreActor(
            ioDispatcher = ioDispatcher,
            readFromStore = { adapter.readRecord() },
            writeToStore = { record -> adapter.writeRecord(record) },
            onHydrated = ::applyHydratedResult,
            nextSnapshotToPersist = ::nextSnapshotIfPending,
        )

    val isAuthStateHydrated: StateFlow<Boolean> = persistenceActor.isHydrated

    val isHydratedOnceLocked: Boolean
        get() = hydratedOnce

    val hasReadErrorLocked: Boolean
        get() = persistedReadError

    val hasPinMaterialLocked: Boolean
        get() = storedSalt != null && storedPinHash != null

    fun <T> withStateLock(block: () -> T): T = synchronized(lock) { block() }

    suspend fun awaitHydration() {
        persistenceActor.awaitHydration()
    }

    suspend fun flushPendingPersistence() {
        persistenceActor.awaitHydration()
        val targetGeneration = synchronized(lock) { requestedWriteGeneration }
        persistenceActor.awaitPersistedGeneration(targetGeneration)
    }

    fun mutateDomainAndEnqueueWrite(mutationLocked: () -> Unit) {
        val shouldPersist =
            synchronized(lock) {
                mutationLocked()
                publishStateLocked()
                queueWriteIfWritableLocked()
            }
        if (shouldPersist) {
            persistenceActor.enqueueWrite()
        }
    }

    fun configurePin(
        pin: CharArray,
        domainLabel: String,
        requireAuthorizedLocked: () -> Unit,
        onCommittedLocked: () -> Unit = {},
    ) {
        try {
            validatePinFormat(pin = pin, domainLabel = domainLabel)
            synchronized(lock) {
                requireAuthorizedLocked()
            }
            val salt = saltGenerator()
            val hash = derivePinHash(pin, salt, pbkdf2Iterations)
            commitPinAtomically(
                salt = salt,
                hash = hash,
                requireAuthorizedLocked = requireAuthorizedLocked,
                onCommittedLocked = onCommittedLocked,
            )
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    private fun commitPinAtomically(
        salt: ByteArray,
        hash: ByteArray,
        requireAuthorizedLocked: () -> Unit,
        onCommittedLocked: () -> Unit,
    ) {
        var committed = false
        var shouldEnqueueFollowUpWrite = false
        try {
            persistenceActor.withSerializedWriteLock {
                val (preWriteGeneration, candidateRecord) =
                    synchronized(lock) {
                        requireAuthorizedLocked()
                        val encoder = Base64.getEncoder()
                        val snapshot =
                            PinCredentialSnapshot(
                                saltBase64 = encoder.encodeToString(salt),
                                pinHashBase64 = encoder.encodeToString(hash),
                                pbkdf2Iterations = pbkdf2Iterations,
                                failedAttempts = 0,
                                throttledUntilMillis = 0L,
                                unacknowledgedFailedAttempts = unacknowledgedFailedAttemptsCount,
                                intrusionAuditEntries = intrusionAuditLog,
                            )
                        requestedWriteGeneration to adapter.buildRecord(snapshot)
                    }
                // Persist before mutating in-memory credentials so write failures roll back cleanly.
                adapter.writeRecord(candidateRecord)
                synchronized(lock) {
                    storedSalt?.let { SecretMemory.zeroize(it) }
                    storedPinHash?.let { SecretMemory.zeroize(it) }
                    storedSalt = salt
                    storedPinHash = hash
                    storedIterations = pbkdf2Iterations
                    failedAttemptsCount = 0
                    throttledUntilMs = 0L
                    persistedReadError = false
                    if (!hydratedOnce) {
                        pinMutatedBeforeHydration = true
                        throttleMutatedBeforeHydration = true
                    }
                    onCommittedLocked()
                    committed = true
                    publishStateLocked()
                    if (requestedWriteGeneration > preWriteGeneration) {
                        shouldEnqueueFollowUpWrite = true
                    } else {
                        persistenceActor.markPersistedUpTo(preWriteGeneration)
                    }
                }
            }
        } finally {
            if (!committed) {
                SecretMemory.zeroize(salt)
                SecretMemory.zeroize(hash)
            }
        }
        if (shouldEnqueueFollowUpWrite) {
            persistenceActor.enqueueWrite()
        }
    }

    fun recordBiometricSuccess(onUnlockedLocked: (nowMillis: Long) -> Unit) {
        val now = clockMillis()
        val shouldPersist =
            synchronized(lock) {
                val hadThrottleState = failedAttemptsCount != 0 || throttledUntilMs != 0L
                val hasPersistedCredential =
                    adapter.hasPersistedCredentialLocked(
                        hasReadError = persistedReadError,
                        hasPinMaterial = hasPinMaterialLocked,
                    )
                failedAttemptsCount = 0
                throttledUntilMs = 0L
                if (!hydratedOnce) {
                    throttleMutatedBeforeHydration = true
                }
                publishStateLocked()
                onUnlockedLocked(now)
                if (hadThrottleState && hasPersistedCredential) {
                    queueWriteIfWritableLocked()
                } else {
                    false
                }
            }
        if (shouldPersist) {
            persistenceActor.enqueueWrite()
        }
    }

    fun verifyPin(
        pin: CharArray,
        surface: PinIntrusionSurface = PinIntrusionSurface.VAULT,
        onResultLocked: (matched: Boolean, nowMillis: Long) -> Unit,
    ): Boolean =
        verifyPinWithSecondary(
            pin = pin,
            surface = surface,
            secondaryCredentialProviderLocked = { null },
            onResultLocked = { outcome, postNow ->
                onResultLocked(outcome == DualPinMatchOutcome.PRIMARY, postNow)
            },
        ) == DualPinMatchOutcome.PRIMARY

    fun verifyPinWithSecondary(
        pin: CharArray,
        surface: PinIntrusionSurface = PinIntrusionSurface.VAULT,
        evaluateSecondaryWhenAbsent: Boolean = false,
        secondaryCredentialProviderLocked: () -> SecondaryPinCredential?,
        onResultLocked: (outcome: DualPinMatchOutcome, nowMillis: Long) -> Unit,
    ): DualPinMatchOutcome {
        try {
            val now = clockMillis()
            val primarySaltCopy: ByteArray
            val primaryExpectedCopy: ByteArray
            val primaryIterations: Int
            val secondaryCopy: SecondaryPinCredential?
            synchronized(lock) {
                if (persistedReadError || now < throttledUntilMs) return DualPinMatchOutcome.NO_MATCH
                val salt = storedSalt ?: return DualPinMatchOutcome.NO_MATCH
                val expected = storedPinHash ?: return DualPinMatchOutcome.NO_MATCH
                primarySaltCopy = salt.copyOf()
                primaryExpectedCopy = expected.copyOf()
                primaryIterations = storedIterations
                secondaryCopy = secondaryCredentialProviderLocked()?.copy()
            }
            val outcome =
                evaluateDualPinHashes(
                    pin = pin,
                    primaryCopy =
                        SecondaryPinCredential(
                            salt = primarySaltCopy,
                            hash = primaryExpectedCopy,
                            iterations = primaryIterations,
                        ),
                    secondaryCopy = secondaryCopy,
                    evaluateSecondaryWhenAbsent = evaluateSecondaryWhenAbsent,
                )
            val matchedAny = outcome != DualPinMatchOutcome.NO_MATCH
            val postNow = clockMillis()
            val shouldPersist =
                synchronized(lock) {
                    applyPinVerificationOutcomeLocked(
                        matchedAny = matchedAny,
                        outcome = outcome,
                        surface = surface,
                        postNow = postNow,
                        onResultLocked = onResultLocked,
                    )
                }
            if (shouldPersist) {
                persistenceActor.enqueueWrite()
            }
            return outcome
        } finally {
            SecretMemory.zeroize(pin)
        }
    }

    private fun applyPinVerificationOutcomeLocked(
        matchedAny: Boolean,
        outcome: DualPinMatchOutcome,
        surface: PinIntrusionSurface,
        postNow: Long,
        onResultLocked: (DualPinMatchOutcome, Long) -> Unit,
    ): Boolean {
        if (!hydratedOnce) {
            throttleMutatedBeforeHydration = true
            if (!matchedAny) {
                auditMutatedBeforeHydration = true
            }
        }
        if (matchedAny) {
            failedAttemptsCount = 0
            throttledUntilMs = 0L
        } else {
            failedAttemptsCount += 1
            val backoffSeconds = (1L shl failedAttemptsCount.coerceAtMost(MAX_BACKOFF_SHIFT))
            throttledUntilMs = postNow + backoffSeconds * MILLIS_PER_SECOND
            unacknowledgedFailedAttemptsCount += 1
            intrusionAuditLog =
                (intrusionAuditLog + PinIntrusionAuditEntry(timestampMillis = postNow, surface = surface))
                    .takeLast(MAX_INTRUSION_AUDIT_ENTRIES)
        }
        publishStateLocked()
        onResultLocked(outcome, postNow)
        return queueWriteIfWritableLocked()
    }

    private fun evaluateDualPinHashes(
        pin: CharArray,
        primaryCopy: SecondaryPinCredential,
        secondaryCopy: SecondaryPinCredential?,
        evaluateSecondaryWhenAbsent: Boolean,
    ): DualPinMatchOutcome {
        val primaryCandidate = derivePinHash(pin, primaryCopy.salt, primaryCopy.iterations)
        return try {
            val primaryMatched = SecretMemory.constantTimeEquals(primaryCopy.hash, primaryCandidate)
            val secondaryMatched =
                evaluateSecondaryPinHash(
                    pin = pin,
                    secondaryCopy = secondaryCopy,
                    fallbackIterations = primaryCopy.iterations,
                    evaluateWhenAbsent = evaluateSecondaryWhenAbsent,
                )
            when {
                primaryMatched -> DualPinMatchOutcome.PRIMARY
                secondaryMatched -> DualPinMatchOutcome.SECONDARY
                else -> DualPinMatchOutcome.NO_MATCH
            }
        } finally {
            SecretMemory.zeroize(primaryCandidate)
            SecretMemory.zeroize(primaryCopy.salt)
            SecretMemory.zeroize(primaryCopy.hash)
        }
    }

    private fun evaluateSecondaryPinHash(
        pin: CharArray,
        secondaryCopy: SecondaryPinCredential?,
        fallbackIterations: Int,
        evaluateWhenAbsent: Boolean,
    ): Boolean {
        if (secondaryCopy == null && !evaluateWhenAbsent) {
            return false
        }
        val saltCopy = secondaryCopy?.salt ?: dummySecondarySalt.copyOf()
        val iterations = secondaryCopy?.iterations ?: fallbackIterations
        val candidate = derivePinHash(pin, saltCopy, iterations)
        return try {
            val expected = secondaryCopy?.hash
            if (expected != null) SecretMemory.constantTimeEquals(expected, candidate) else false
        } finally {
            SecretMemory.zeroize(candidate)
            SecretMemory.zeroize(saltCopy)
            secondaryCopy?.hash?.let { SecretMemory.zeroize(it) }
        }
    }

    fun matchesPrimaryPinWithoutZeroizingInput(pin: CharArray): Boolean {
        val saltCopy: ByteArray
        val expectedCopy: ByteArray
        val iterations: Int
        synchronized(lock) {
            val salt = storedSalt ?: return false
            val expected = storedPinHash ?: return false
            saltCopy = salt.copyOf()
            expectedCopy = expected.copyOf()
            iterations = storedIterations
        }
        val candidate = derivePinHash(pin, saltCopy, iterations)
        return try {
            SecretMemory.constantTimeEquals(expectedCopy, candidate)
        } finally {
            SecretMemory.zeroize(candidate)
            SecretMemory.zeroize(saltCopy)
            SecretMemory.zeroize(expectedCopy)
        }
    }

    fun generateSalt(): ByteArray = saltGenerator()

    fun commitDomainStateAtomically(
        buildCandidateLocked: () -> R,
        onCommittedLocked: () -> Unit,
    ) {
        var shouldEnqueueFollowUpWrite = false
        persistenceActor.withSerializedWriteLock {
            val (preWriteGeneration, candidateRecord) =
                synchronized(lock) {
                    requestedWriteGeneration to buildCandidateLocked()
                }
            adapter.writeRecord(candidateRecord)
            synchronized(lock) {
                onCommittedLocked()
                publishStateLocked()
                if (requestedWriteGeneration > preWriteGeneration) {
                    shouldEnqueueFollowUpWrite = true
                } else {
                    persistenceActor.markPersistedUpTo(preWriteGeneration)
                }
            }
        }
        if (shouldEnqueueFollowUpWrite) {
            persistenceActor.enqueueWrite()
        }
    }

    fun acknowledgeIntrusionAlerts() {
        val shouldPersist =
            synchronized(lock) {
                if (persistedReadError) return@synchronized false
                if (hydratedOnce && unacknowledgedFailedAttemptsCount == 0) return@synchronized false
                unacknowledgedFailedAttemptsCount = 0
                if (!hydratedOnce) {
                    auditMutatedBeforeHydration = true
                }
                publishStateLocked()
                queueWriteIfWritableLocked()
            }
        if (shouldPersist) {
            persistenceActor.enqueueWrite()
        }
    }

    fun clearIntrusionAuditLog() {
        val shouldPersist =
            synchronized(lock) {
                if (persistedReadError) return@synchronized false
                if (hydratedOnce && unacknowledgedFailedAttemptsCount == 0 && intrusionAuditLog.isEmpty()) {
                    return@synchronized false
                }
                unacknowledgedFailedAttemptsCount = 0
                intrusionAuditLog = emptyList()
                if (!hydratedOnce) {
                    auditMutatedBeforeHydration = true
                }
                publishStateLocked()
                queueWriteIfWritableLocked()
            }
        if (shouldPersist) {
            persistenceActor.enqueueWrite()
        }
    }

    fun remainingThrottleMillis(nowMillis: Long = clockMillis()): Long =
        synchronized(lock) { (throttledUntilMs - nowMillis).coerceAtLeast(0L) }

    fun isThrottled(nowMillis: Long = clockMillis()): Boolean = remainingThrottleMillis(nowMillis) > 0L

    fun clearForErasure(onClearedLocked: () -> Unit = {}) {
        persistenceActor.withSerializedWriteLock {
            adapter.clearRecord()
            synchronized(lock) {
                storedSalt?.let { SecretMemory.zeroize(it) }
                storedPinHash?.let { SecretMemory.zeroize(it) }
                storedSalt = null
                storedPinHash = null
                storedIterations = pbkdf2Iterations
                failedAttemptsCount = 0
                throttledUntilMs = 0L
                unacknowledgedFailedAttemptsCount = 0
                intrusionAuditLog = emptyList()
                persistedReadError = false
                if (!hydratedOnce) {
                    pinMutatedBeforeHydration = true
                    throttleMutatedBeforeHydration = true
                    auditMutatedBeforeHydration = true
                }
                persistenceActor.markPersistedUpTo(requestedWriteGeneration)
                onClearedLocked()
                publishStateLocked()
            }
        }
    }

    private fun applyHydratedResult(readResult: Result<R>): Boolean =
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
        if (!auditMutatedBeforeHydration) {
            unacknowledgedFailedAttemptsCount = 0
            intrusionAuditLog = emptyList()
        }
        adapter.onHydratedFailureLocked()
    }

    private fun applyHydratedRecordLocked(record: R) {
        val snapshot = adapter.extractSnapshot(record)
        val decoded = decodePinSnapshot(snapshot)
        if (!pinMutatedBeforeHydration) {
            persistedReadError = decoded.hasReadError
            storedSalt = decoded.salt
            storedPinHash = decoded.hash
            storedIterations = if (snapshot.pbkdf2Iterations > 0) snapshot.pbkdf2Iterations else pbkdf2Iterations
        }
        applyHydratedThrottleLocked(snapshot)
        applyHydratedAuditLocked(snapshot)
        adapter.onHydratedRecordLocked(record = record, hasReadError = decoded.hasReadError)
    }

    private fun applyHydratedThrottleLocked(snapshot: PinCredentialSnapshot) {
        if (!throttleMutatedBeforeHydration) {
            failedAttemptsCount = snapshot.failedAttempts.coerceAtLeast(0)
            throttledUntilMs = snapshot.throttledUntilMillis.coerceAtLeast(0L)
            return
        }
        val diskHadThrottle = snapshot.failedAttempts > 0 || snapshot.throttledUntilMillis > 0L
        val hasPersistedCredential =
            adapter.hasPersistedCredentialLocked(
                hasReadError = persistedReadError,
                hasPinMaterial = hasPinMaterialLocked,
            )
        if (diskHadThrottle && hasPersistedCredential) {
            requestedWriteGeneration += 1L
        }
    }

    private fun applyHydratedAuditLocked(snapshot: PinCredentialSnapshot) {
        if (!auditMutatedBeforeHydration) {
            unacknowledgedFailedAttemptsCount = snapshot.unacknowledgedFailedAttempts.coerceAtLeast(0)
            intrusionAuditLog = snapshot.intrusionAuditEntries.takeLast(MAX_INTRUSION_AUDIT_ENTRIES)
            return
        }
        val diskHadAudit = snapshot.unacknowledgedFailedAttempts > 0 || snapshot.intrusionAuditEntries.isNotEmpty()
        val hasPersistedCredential =
            adapter.hasPersistedCredentialLocked(
                hasReadError = persistedReadError,
                hasPinMaterial = hasPinMaterialLocked,
            )
        if (diskHadAudit && hasPersistedCredential) {
            requestedWriteGeneration += 1L
        }
    }

    private fun nextSnapshotIfPending(persistedGeneration: Long): Pair<Long, R>? =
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

    fun buildCurrentRecordLocked(): R = buildRecordLocked()

    fun buildRecordWithSnapshotLocked(snapshot: PinCredentialSnapshot): R = adapter.buildRecord(snapshot)

    private fun buildRecordLocked(): R {
        val encoder = Base64.getEncoder()
        return adapter.buildRecord(
            PinCredentialSnapshot(
                saltBase64 = storedSalt?.let { encoder.encodeToString(it) },
                pinHashBase64 = storedPinHash?.let { encoder.encodeToString(it) },
                pbkdf2Iterations = storedIterations,
                failedAttempts = failedAttemptsCount,
                throttledUntilMillis = throttledUntilMs,
                unacknowledgedFailedAttempts = unacknowledgedFailedAttemptsCount,
                intrusionAuditEntries = intrusionAuditLog,
            ),
        )
    }

    private fun publishStateLocked() {
        _hasPinStorageReadError.value = persistedReadError
        // Fail closed: storage/decryption read errors must never reset isPinConfigured to false.
        _isPinConfigured.value = persistedReadError || hasPinMaterialLocked
        _failedAttempts.value = failedAttemptsCount
        _throttledUntilMillis.value = throttledUntilMs
        _unacknowledgedFailedAttempts.value = unacknowledgedFailedAttemptsCount
        _intrusionAuditEntries.value = intrusionAuditLog
        adapter.onStatePublishedLocked(persistedReadError)
    }

    private class DecodedPinSnapshot(
        val hasReadError: Boolean,
        val salt: ByteArray?,
        val hash: ByteArray?,
    )

    private fun decodePinSnapshot(snapshot: PinCredentialSnapshot): DecodedPinSnapshot {
        val decodedSalt = snapshot.saltBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val decodedHash = snapshot.pinHashBase64?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val hasCorruptedBase64 =
            (snapshot.saltBase64 != null && decodedSalt == null) ||
                (snapshot.pinHashBase64 != null && decodedHash == null)
        return DecodedPinSnapshot(
            hasReadError = hasCorruptedBase64,
            salt = if (hasCorruptedBase64) null else decodedSalt,
            hash = if (hasCorruptedBase64) null else decodedHash,
        )
    }

    companion object {
        const val MIN_PIN_LENGTH = 4
        const val MAX_PIN_LENGTH = 8
        const val MAX_INTRUSION_AUDIT_ENTRIES = PinIntrusionAuditEntry.MAX_AUDIT_ENTRIES
        const val DEFAULT_INACTIVITY_TIMEOUT_MILLIS = 5L * 60L * 1000L
        const val DEFAULT_PBKDF2_ITERATIONS = 600_000
        private const val SALT_BYTES = 16
        private const val PBKDF2_KEY_BITS = 256
        private const val MAX_BACKOFF_SHIFT = 6
        private const val MILLIS_PER_SECOND = 1000L
        private val secureRandom = SecureRandom()
        private val defaultSaltGenerator: () -> ByteArray = {
            ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        }
        private val dummySecondarySalt: ByteArray =
            ByteArray(SALT_BYTES) { index -> (index * 17 + 31).toByte() }

        fun validatePinFormat(
            pin: CharArray,
            domainLabel: String,
        ) {
            require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it.isDigit() }) {
                "$domainLabel must be $MIN_PIN_LENGTH to $MAX_PIN_LENGTH digits."
            }
        }

        fun derivePinHash(
            pin: CharArray,
            salt: ByteArray,
            iterations: Int,
        ): ByteArray {
            val spec = PBEKeySpec(pin, salt, iterations, PBKDF2_KEY_BITS)
            return try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }
    }
}
