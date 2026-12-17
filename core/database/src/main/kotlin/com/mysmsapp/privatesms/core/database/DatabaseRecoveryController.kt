package com.mysmsapp.privatesms.core.database

import android.content.Context
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.SecretMemory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.withLock

/**
 * Observable initialization and key-recovery state for [PrivateSmsDatabase].
 */
sealed interface DatabaseKeyRecoveryState {
    data object Healthy : DatabaseKeyRecoveryState

    data class KeyUnwrapFailed(
        val reason: DatabaseKeyFailureReason,
        val existingDatabasePreserved: Boolean,
        val preservedDatabasePath: String?,
        val message: String,
    ) : DatabaseKeyRecoveryState

    data class ResetCompleted(
        val removedDatabaseFiles: List<String>,
        val newWrappingKeyVersion: Int,
        val resetAtEpochMillis: Long,
        val requiresAppRestart: Boolean = true,
    ) : DatabaseKeyRecoveryState
}

/**
 * Typed result of an explicit user-confirmed [DatabaseRecoveryController.resetCorruptedAppDatabase] call.
 */
sealed interface DatabaseResetResult {
    data class Success(
        val removedDatabaseFiles: List<String>,
        val newWrappingKeyVersion: Int,
        val newWrappingKeyAlias: String,
    ) : DatabaseResetResult

    data class Failed(
        val message: String,
        val cause: Throwable? = null,
    ) : DatabaseResetResult
}

/**
 * Tracks [PrivateSmsDatabase] Keystore unwrap health and exposes an explicit, user-confirmed
 * recovery reset operation.
 *
 * Guardrail: This controller NEVER silently deletes `privatesms_encrypted.db` on startup failure
 * and NEVER modifies Android's TelephonyProvider (`content://sms` or `content://mms`).
 */
interface DatabaseRecoveryController {
    val recoveryState: StateFlow<DatabaseKeyRecoveryState>

    val isResetInProgress: StateFlow<Boolean>

    val isInRecoveryMode: Boolean
        get() = recoveryState.value is DatabaseKeyRecoveryState.KeyUnwrapFailed

    val requiresAppRestart: Boolean
        get() = (recoveryState.value as? DatabaseKeyRecoveryState.ResetCompleted)?.requiresAppRestart == true

    fun recordHealthyOpen()

    fun recordKeyUnwrapFailure(
        reason: DatabaseKeyFailureReason,
        existingDatabasePreserved: Boolean,
        preservedDatabasePath: String?,
        message: String,
    )

    /**
     * Cleanly clears any transient recovery or `ResetCompleted` / restart-required state back to
     * [DatabaseKeyRecoveryState.Healthy] (e.g., on successful reinitialization or explicit state reset).
     */
    fun resetRecoveryState() {
        recordHealthyOpen()
    }

    suspend fun resetCorruptedAppDatabase(): DatabaseResetResult
}

@Singleton
class DefaultDatabaseRecoveryController internal constructor(
    private val databaseFileProvider: () -> File,
    private val keyProvider: DatabaseKeyProvider,
    private val logger: AppLogger,
    private val clockMillis: () -> Long,
) : DatabaseRecoveryController {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
    ) : this(
        databaseFileProvider = { context.getDatabasePath(DatabaseMigrations.DATABASE_NAME) },
        keyProvider = keyProvider,
        logger = PrivacySafeLogger(),
        clockMillis = System::currentTimeMillis,
    )

    private val lock = ReentrantLock()
    private val mutableRecoveryState = MutableStateFlow<DatabaseKeyRecoveryState>(DatabaseKeyRecoveryState.Healthy)
    override val recoveryState: StateFlow<DatabaseKeyRecoveryState> = mutableRecoveryState.asStateFlow()
    private val mutableIsResetInProgress = MutableStateFlow(false)
    override val isResetInProgress: StateFlow<Boolean> = mutableIsResetInProgress.asStateFlow()

    override fun recordHealthyOpen() {
        lock.withLock {
            mutableRecoveryState.value = DatabaseKeyRecoveryState.Healthy
        }
    }

    override fun resetRecoveryState() {
        lock.withLock {
            mutableRecoveryState.value = DatabaseKeyRecoveryState.Healthy
            mutableIsResetInProgress.value = false
        }
    }

    override fun recordKeyUnwrapFailure(
        reason: DatabaseKeyFailureReason,
        existingDatabasePreserved: Boolean,
        preservedDatabasePath: String?,
        message: String,
    ) {
        lock.withLock {
            logger.warn(
                TAG,
                "db_key_unwrap_failed reason=${reason.name} existing_db_preserved=$existingDatabasePreserved",
            )
            mutableRecoveryState.value =
                DatabaseKeyRecoveryState.KeyUnwrapFailed(
                    reason = reason,
                    existingDatabasePreserved = existingDatabasePreserved,
                    preservedDatabasePath = preservedDatabasePath,
                    message = message,
                )
        }
    }

    /**
     * Explicit user-confirmed recovery reset for a corrupted app-local SQLCipher database.
     *
     * Deletes ONLY the unreadable app-local `privatesms_encrypted.db` (+ SQLite sidecars) and
     * provisions a fresh non-biometric Keystore-wrapped database key envelope. Never touches
     * Android TelephonyProvider SMS/MMS rows.
     */
    override suspend fun resetCorruptedAppDatabase(): DatabaseResetResult =
        withContext(Dispatchers.IO) {
            lock.withLock {
                mutableIsResetInProgress.value = true
                try {
                    val dbFile = databaseFileProvider()
                    val removedFiles = mutableListOf<String>()
                    val candidates =
                        listOf(
                            dbFile,
                            File("${dbFile.absolutePath}-wal"),
                            File("${dbFile.absolutePath}-shm"),
                            File("${dbFile.absolutePath}-journal"),
                        )
                    for (candidate in candidates) {
                        if (candidate.exists()) {
                            if (!candidate.delete()) {
                                return@withLock DatabaseResetResult.Failed(
                                    message = "Failed to delete unreadable database file: ${candidate.name}",
                                )
                            }
                            removedFiles += candidate.name
                        }
                    }

                    when (val keyReset = keyProvider.resetCorruptedKeyEnvelope()) {
                        is DatabaseKeyResult.Success -> {
                            SecretMemory.zeroize(keyReset.keyBytes)
                            val now = clockMillis()
                            mutableRecoveryState.value =
                                DatabaseKeyRecoveryState.ResetCompleted(
                                    removedDatabaseFiles = removedFiles,
                                    newWrappingKeyVersion = keyReset.wrappingKeyVersion,
                                    resetAtEpochMillis = now,
                                    requiresAppRestart = true,
                                )
                            logger.info(
                                TAG,
                                "db_corrupted_reset_completed removed_files=${removedFiles.size} " +
                                    "wrapping_key_v=${keyReset.wrappingKeyVersion}",
                            )
                            DatabaseResetResult.Success(
                                removedDatabaseFiles = removedFiles,
                                newWrappingKeyVersion = keyReset.wrappingKeyVersion,
                                newWrappingKeyAlias = keyReset.wrappingKeyAlias,
                            )
                        }
                        is DatabaseKeyResult.Failure -> {
                            logger.error(TAG, "db_corrupted_reset_key_failed reason=${keyReset.reason.name}")
                            DatabaseResetResult.Failed(
                                message = keyReset.message,
                                cause = keyReset.cause,
                            )
                        }
                    }
                } finally {
                    mutableIsResetInProgress.value = false
                }
            }
        }

    companion object {
        private const val TAG = "DatabaseRecovery"
    }
}
