package com.mysmsapp.privatesms.core.database

import androidx.sqlite.db.SupportSQLiteDatabase
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyHealth
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.WrappingKeyRotationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.security.SecureRandom
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Formats 256-bit raw SQLCipher keys into standard SQLCipher hex-key pragma literals
 * (`x'<64 lowercase hex chars>'`).
 *
 * Security guardrail: NEVER log the returned SQL or hex string.
 */
object SqlCipherHexKeyFormatter {
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun formatRawHexLiteral(rawKey: ByteArray): String {
        require(rawKey.size == DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) {
            "SQLCipher raw key must be exactly ${DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES} bytes."
        }
        val chars = CharArray(3 + rawKey.size * 2)
        chars[0] = 'x'
        chars[1] = '\''
        for (i in rawKey.indices) {
            val value = rawKey[i].toInt() and 0xFF
            chars[2 + i * 2] = HEX_CHARS[value ushr 4]
            chars[2 + i * 2 + 1] = HEX_CHARS[value and 0x0F]
        }
        chars[chars.lastIndex] = '\''
        return String(chars).also { SecretMemory.zeroize(chars) }
    }

    fun buildRekeyPragmaSql(rawKey: ByteArray): String = "PRAGMA rekey = \"${formatRawHexLiteral(rawKey)}\""
}

/**
 * Re-keys an open SQLCipher database using the supplied 256-bit key material.
 *
 * Security guardrail: NEVER log [newKeyBytes] or embed key material in exception messages.
 */
fun interface SqlCipherRekeyExecutor {
    fun executeRekey(newKeyBytes: ByteArray)
}

/**
 * Production [SqlCipherRekeyExecutor] that re-keys Room's open SQLCipher [SQLiteDatabase]
 * via [SQLiteDatabase.changePassword], matching the exact `byte[]` passphrase / PBKDF2 key
 * derivation used by `SupportOpenHelperFactory(rawKeyBytes)` on open.
 */
class RoomSqlCipherRekeyExecutor(
    private val databaseProvider: () -> PrivateSmsDatabase,
) : SqlCipherRekeyExecutor {
    override fun executeRekey(newKeyBytes: ByteArray) {
        require(newKeyBytes.size == DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) {
            "SQLCipher database key must be exactly ${DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES} bytes."
        }
        val writableDb: SupportSQLiteDatabase = databaseProvider().openHelper.writableDatabase
        val sqlCipherDb =
            writableDb as? SQLiteDatabase
                ?: throw IllegalStateException(
                    "Cannot rekey database: open helper is not backed by SQLCipher SQLiteDatabase.",
                )
        val keyCopy = newKeyBytes.copyOf()
        runCatching {
            sqlCipherDb.changePassword(keyCopy)
        }.onFailure {
            SecretMemory.zeroize(keyCopy)
        }.getOrThrow()
    }
}

sealed interface SqlCipherRekeyResult {
    data class Success(
        val wrappingKeyVersion: Int,
        val wrappingKeyAlias: String,
    ) : SqlCipherRekeyResult

    data class Failed(
        val message: String,
        val stagingPreservedForRecovery: Boolean = false,
        val failureReason: DatabaseKeyFailureReason? = null,
        val cause: Throwable? = null,
    ) : SqlCipherRekeyResult
}

sealed interface StagingRecoveryResult {
    data object NoStagingFound : StagingRecoveryResult

    data object DiscardedStaleStaging : StagingRecoveryResult

    data class PromotedStagedKey(
        val wrappingKeyVersion: Int,
        val wrappingKeyAlias: String,
    ) : StagingRecoveryResult

    data object DiscardedCorruptStaging : StagingRecoveryResult

    data class Unrecoverable(
        val message: String,
    ) : StagingRecoveryResult
}

enum class DatabaseKeyMaintenanceOperation {
    ROTATE_WRAPPING_KEY,
    REKEY_DATABASE,
}

sealed interface DatabaseKeyMaintenanceState {
    data object Idle : DatabaseKeyMaintenanceState

    data class InProgress(
        val operation: DatabaseKeyMaintenanceOperation,
    ) : DatabaseKeyMaintenanceState

    data class WrappingKeyRotated(
        val previousVersion: Int,
        val newVersion: Int,
        val newAlias: String,
        val previousAliasRetired: Boolean,
    ) : DatabaseKeyMaintenanceState

    data class DatabaseRekeyed(
        val wrappingKeyVersion: Int,
        val wrappingKeyAlias: String,
    ) : DatabaseKeyMaintenanceState

    data class Failed(
        val operation: DatabaseKeyMaintenanceOperation,
        val message: String,
        val failureReason: DatabaseKeyFailureReason? = null,
    ) : DatabaseKeyMaintenanceState
}

/**
 * Crash-safe coordinator for on-demand SQLCipher database re-keying and startup orphan-staging
 * recovery.
 *
 * Protocol:
 * 1. Acquire exclusive [rekeyLock].
 * 2. Generate a fresh 256-bit raw key and atomically write + verify a staging envelope
 *    (`sqlcipher_master_key.enc.rekey.staging`) BEFORE re-keying SQLCipher.
 * 3. Re-key the open SQLCipher database via [SqlCipherRekeyExecutor] (`SQLiteDatabase.changePassword`),
 *    which uses the exact same `byte[]` key derivation as `SupportOpenHelperFactory(rawKeyBytes)`.
 *    - On failure, discard the staging envelope and leave the active envelope intact.
 * 4. Atomically promote the verified staging envelope to `sqlcipher_master_key.enc` and
 *    remove the staging file.
 *    - If promotion fails after re-keying succeeded, preserve the staging file so
 *      [recoverOrphanedStagingEnvelopeIfNeeded] can promote it cleanly on next startup.
 */
@Suppress("TooManyFunctions")
class SqlCipherRekeyCoordinator(
    private val keyProvider: DatabaseKeyProvider,
    private val rekeyExecutor: SqlCipherRekeyExecutor,
    private val recoveryController: DatabaseRecoveryController? = null,
    private val logger: AppLogger = PrivacySafeLogger(),
    private val secureRandom: SecureRandom = SecureRandom(),
) {
    private val rekeyLock = ReentrantLock()
    private val mutableMaintenanceState =
        MutableStateFlow<DatabaseKeyMaintenanceState>(DatabaseKeyMaintenanceState.Idle)
    val maintenanceState: StateFlow<DatabaseKeyMaintenanceState> = mutableMaintenanceState.asStateFlow()

    suspend fun inspectKeyHealth(): DatabaseKeyHealth =
        withContext(Dispatchers.IO) {
            rekeyLock.withLock {
                keyProvider.inspectKeyHealth()
            }
        }

    suspend fun rotateWrappingKey(): WrappingKeyRotationResult =
        withContext(Dispatchers.IO) {
            rotateWrappingKeyBlocking()
        }

    fun rotateWrappingKeyBlocking(): WrappingKeyRotationResult =
        rekeyLock.withLock {
            val recoveryRejection = recoveryModeRejectionMessage("rotate wrapping key")
            if (recoveryRejection != null) {
                val failure =
                    WrappingKeyRotationResult.Failed(
                        reason = DatabaseKeyFailureReason.KEYSTORE_ERROR,
                        message = recoveryRejection,
                    )
                mutableMaintenanceState.value =
                    DatabaseKeyMaintenanceState.Failed(
                        operation = DatabaseKeyMaintenanceOperation.ROTATE_WRAPPING_KEY,
                        message = failure.message,
                        failureReason = failure.reason,
                    )
                return@withLock failure
            }
            mutableMaintenanceState.value =
                DatabaseKeyMaintenanceState.InProgress(DatabaseKeyMaintenanceOperation.ROTATE_WRAPPING_KEY)
            val result = keyProvider.rotateWrappingKey()
            mutableMaintenanceState.value =
                when (result) {
                    is WrappingKeyRotationResult.Rotated ->
                        DatabaseKeyMaintenanceState.WrappingKeyRotated(
                            previousVersion = result.previousVersion,
                            newVersion = result.newVersion,
                            newAlias = result.newAlias,
                            previousAliasRetired = result.previousAliasRetired,
                        )
                    is WrappingKeyRotationResult.Failed ->
                        DatabaseKeyMaintenanceState.Failed(
                            operation = DatabaseKeyMaintenanceOperation.ROTATE_WRAPPING_KEY,
                            message = result.message,
                            failureReason = result.reason,
                        )
                }
            result
        }

    suspend fun rekeyDatabase(): SqlCipherRekeyResult =
        withContext(Dispatchers.IO) {
            rekeyDatabaseBlocking()
        }

    fun rekeyDatabaseBlocking(): SqlCipherRekeyResult =
        rekeyLock.withLock {
            val recoveryRejection = recoveryModeRejectionMessage("rekey SQLCipher database")
            if (recoveryRejection != null) {
                val failure = SqlCipherRekeyResult.Failed(message = recoveryRejection)
                mutableMaintenanceState.value =
                    DatabaseKeyMaintenanceState.Failed(
                        operation = DatabaseKeyMaintenanceOperation.REKEY_DATABASE,
                        message = failure.message,
                    )
                return@withLock failure
            }
            mutableMaintenanceState.value =
                DatabaseKeyMaintenanceState.InProgress(DatabaseKeyMaintenanceOperation.REKEY_DATABASE)
            val freshKey = DatabaseMasterKeyPolicy.generateRandomDatabaseKey(secureRandom)
            val result =
                try {
                    executeSerializedRekey(freshKey)
                } finally {
                    SecretMemory.zeroize(freshKey)
                }
            mutableMaintenanceState.value =
                when (result) {
                    is SqlCipherRekeyResult.Success ->
                        DatabaseKeyMaintenanceState.DatabaseRekeyed(
                            wrappingKeyVersion = result.wrappingKeyVersion,
                            wrappingKeyAlias = result.wrappingKeyAlias,
                        )
                    is SqlCipherRekeyResult.Failed ->
                        DatabaseKeyMaintenanceState.Failed(
                            operation = DatabaseKeyMaintenanceOperation.REKEY_DATABASE,
                            message = result.message,
                            failureReason = result.failureReason,
                        )
                }
            result
        }

    private fun recoveryModeRejectionMessage(action: String): String? =
        when (recoveryController?.recoveryState?.value) {
            is DatabaseKeyRecoveryState.KeyUnwrapFailed ->
                "Cannot $action while in key-unwrap recovery mode."
            is DatabaseKeyRecoveryState.ResetCompleted ->
                "Cannot $action after recovery reset until app restart."
            DatabaseKeyRecoveryState.Healthy, null -> null
        }

    /**
     * Detects and resolves an orphaned staging envelope left behind by a mid-rekey crash.
     *
     * @param canOpenDatabaseWithKey returns `true` iff the encrypted database file opens cleanly
     * with the supplied 256-bit raw key.
     */
    fun recoverOrphanedStagingEnvelopeIfNeeded(canOpenDatabaseWithKey: (ByteArray) -> Boolean): StagingRecoveryResult =
        rekeyLock.withLock {
            if (!keyProvider.hasStagedDatabaseKey()) {
                return@withLock StagingRecoveryResult.NoStagingFound
            }
            resolveOrphanedStaging(canOpenDatabaseWithKey)
        }

    private fun executeSerializedRekey(freshKey: ByteArray): SqlCipherRekeyResult {
        val staged = keyProvider.stageDatabaseKeyForRekey(freshKey)
        if (staged is DatabaseKeyResult.Failure) {
            return SqlCipherRekeyResult.Failed(
                message = "Failed to stage new SQLCipher key envelope: ${staged.message}",
                failureReason = staged.reason,
                cause = staged.cause,
            )
        }
        if (staged is DatabaseKeyResult.Success) {
            SecretMemory.zeroize(staged.keyBytes)
        }

        val rekeyFailure =
            runCatching {
                rekeyExecutor.executeRekey(freshKey)
            }.exceptionOrNull()
        if (rekeyFailure != null) {
            keyProvider.discardStagedDatabaseKey()
            logger.warn(TAG, "sqlcipher_rekey_failed_rolled_back")
            val exceptionType = rekeyFailure::class.java.simpleName.ifBlank { "Exception" }
            return SqlCipherRekeyResult.Failed(
                message = "SQLCipher database rekey failed ($exceptionType); active key envelope preserved.",
                stagingPreservedForRecovery = false,
                cause = null,
            )
        }

        return when (val promoted = keyProvider.promoteStagedDatabaseKey(freshKey)) {
            is DatabaseKeyResult.Success -> {
                SecretMemory.zeroize(promoted.keyBytes)
                logger.info(TAG, "sqlcipher_rekey_completed wrapping_key_v=${promoted.wrappingKeyVersion}")
                SqlCipherRekeyResult.Success(
                    wrappingKeyVersion = promoted.wrappingKeyVersion,
                    wrappingKeyAlias = promoted.wrappingKeyAlias,
                )
            }
            is DatabaseKeyResult.Failure -> {
                logger.error(TAG, "sqlcipher_rekey_promote_failed_staging_preserved reason=${promoted.reason.name}")
                SqlCipherRekeyResult.Failed(
                    message = "PRAGMA rekey succeeded but promoting staging envelope failed: ${promoted.message}",
                    stagingPreservedForRecovery = true,
                    failureReason = promoted.reason,
                    cause = promoted.cause,
                )
            }
        }
    }

    private fun resolveOrphanedStaging(canOpenDatabaseWithKey: (ByteArray) -> Boolean): StagingRecoveryResult {
        val activeResult = keyProvider.tryGetOrCreateDatabaseKey()
        val stagedResult = keyProvider.readStagedDatabaseKey()

        if (probeAndZeroize(activeResult, canOpenDatabaseWithKey)) {
            return discardStagingAfterActiveOpen(stagedResult)
        }

        if (stagedResult is DatabaseKeyResult.Success) {
            return recoverFromStagedKey(stagedResult, canOpenDatabaseWithKey)
        }

        return StagingRecoveryResult.Unrecoverable(
            message = "Active key failed to open database and staged envelope is unreadable.",
        )
    }

    private fun probeAndZeroize(
        result: DatabaseKeyResult,
        canOpenDatabaseWithKey: (ByteArray) -> Boolean,
    ): Boolean {
        if (result !is DatabaseKeyResult.Success) return false
        return try {
            canOpenDatabaseWithKey(result.keyBytes)
        } finally {
            SecretMemory.zeroize(result.keyBytes)
        }
    }

    private fun discardStagingAfterActiveOpen(stagedResult: DatabaseKeyResult?): StagingRecoveryResult {
        if (stagedResult is DatabaseKeyResult.Success) {
            SecretMemory.zeroize(stagedResult.keyBytes)
            keyProvider.discardStagedDatabaseKey()
            logger.info(TAG, "sqlcipher_rekey_recovery_discarded_stale_staging")
            return StagingRecoveryResult.DiscardedStaleStaging
        }
        keyProvider.discardStagedDatabaseKey()
        logger.warn(TAG, "sqlcipher_rekey_recovery_discarded_corrupt_staging")
        return StagingRecoveryResult.DiscardedCorruptStaging
    }

    private fun recoverFromStagedKey(
        stagedResult: DatabaseKeyResult.Success,
        canOpenDatabaseWithKey: (ByteArray) -> Boolean,
    ): StagingRecoveryResult =
        try {
            if (!canOpenDatabaseWithKey(stagedResult.keyBytes)) {
                StagingRecoveryResult.Unrecoverable(
                    message = "Neither active nor staged key could open the encrypted database.",
                )
            } else {
                promoteRecoveredStagedKey(stagedResult.keyBytes)
            }
        } finally {
            SecretMemory.zeroize(stagedResult.keyBytes)
        }

    private fun promoteRecoveredStagedKey(stagedKeyBytes: ByteArray): StagingRecoveryResult =
        when (val promoted = keyProvider.promoteStagedDatabaseKey(stagedKeyBytes)) {
            is DatabaseKeyResult.Success -> {
                SecretMemory.zeroize(promoted.keyBytes)
                logger.info(
                    TAG,
                    "sqlcipher_rekey_recovery_promoted_staged wrapping_key_v=${promoted.wrappingKeyVersion}",
                )
                StagingRecoveryResult.PromotedStagedKey(
                    wrappingKeyVersion = promoted.wrappingKeyVersion,
                    wrappingKeyAlias = promoted.wrappingKeyAlias,
                )
            }
            is DatabaseKeyResult.Failure ->
                StagingRecoveryResult.Unrecoverable(
                    message = "Staged key opened database but promotion failed: ${promoted.message}",
                )
        }

    companion object {
        private const val TAG = "SqlCipherRekey"
    }
}
