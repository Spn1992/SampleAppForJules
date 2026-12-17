package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseRecoveryController
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyCoordinator
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyResult
import com.mysmsapp.privatesms.core.security.DatabaseKeyHealth
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.WrappingKeyRotationResult
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

enum class DatabaseKeyOperationStatus {
    IDLE,
    ROTATING_WRAPPING_KEY,
    REKEYING_DATABASE,
    SUCCESS,
    ERROR,
}

data class DatabaseEncryptionUiState(
    val statusLabel: String = "Checking encryption status…",
    val wrappingKeyVersion: Int? = null,
    val wrappingKeyAlias: String? = null,
    val hasOrphanedStagingEnvelope: Boolean = false,
    val isRecoveryMode: Boolean = false,
    val isResetPendingRestart: Boolean = false,
    val operationStatus: DatabaseKeyOperationStatus = DatabaseKeyOperationStatus.IDLE,
    val operationMessage: String = "",
) {
    val isBusy: Boolean
        get() =
            operationStatus == DatabaseKeyOperationStatus.ROTATING_WRAPPING_KEY ||
                operationStatus == DatabaseKeyOperationStatus.REKEYING_DATABASE

    val canRotateOrRekey: Boolean
        get() = !isBusy && !isRecoveryMode && !isResetPendingRestart
}

data class DatabaseEncryptionOperationOutcome(
    val success: Boolean,
    val message: String,
)

interface SettingsDatabaseEncryptionGateway {
    suspend fun inspectStatus(): DatabaseEncryptionUiState

    suspend fun rotateWrappingKey(): DatabaseEncryptionOperationOutcome

    suspend fun rekeyDatabase(): DatabaseEncryptionOperationOutcome
}

@Singleton
class SettingsDatabaseEncryptionController(
    private val keyProvider: DatabaseKeyProvider,
    private val rekeyCoordinator: SqlCipherRekeyCoordinator,
    private val recoveryController: DatabaseRecoveryController,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SettingsDatabaseEncryptionGateway {
    @Inject
    constructor(
        keyProvider: DatabaseKeyProvider,
        rekeyCoordinator: SqlCipherRekeyCoordinator,
        recoveryController: DatabaseRecoveryController,
    ) : this(
        keyProvider = keyProvider,
        rekeyCoordinator = rekeyCoordinator,
        recoveryController = recoveryController,
        ioDispatcher = Dispatchers.IO,
    )

    override suspend fun inspectStatus(): DatabaseEncryptionUiState =
        withContext(ioDispatcher) {
            when (val recoveryState = recoveryController.recoveryState.value) {
                is DatabaseKeyRecoveryState.KeyUnwrapFailed ->
                    DatabaseEncryptionUiState(
                        statusLabel = "Recovery required (${recoveryState.reason.name})",
                        isRecoveryMode = true,
                        operationMessage = recoveryState.message,
                    )

                is DatabaseKeyRecoveryState.ResetCompleted ->
                    DatabaseEncryptionUiState(
                        statusLabel = "Database reset complete (Keystore v${recoveryState.newWrappingKeyVersion}) — restart required",
                        wrappingKeyVersion = recoveryState.newWrappingKeyVersion,
                        isResetPendingRestart = true,
                        operationMessage = "Restart the app to initialize the new SQLCipher database.",
                    )

                DatabaseKeyRecoveryState.Healthy -> inspectHealthyKeyStatus()
            }
        }

    private fun inspectHealthyKeyStatus(): DatabaseEncryptionUiState =
        when (val health = keyProvider.inspectKeyHealth()) {
            is DatabaseKeyHealth.Healthy ->
                DatabaseEncryptionUiState(
                    statusLabel =
                        if (health.hasOrphanedStagingEnvelope) {
                            "SQLCipher AES-256 active (Keystore v${health.wrappingKeyVersion}, staging pending)"
                        } else {
                            "SQLCipher AES-256 active (Keystore v${health.wrappingKeyVersion})"
                        },
                    wrappingKeyVersion = health.wrappingKeyVersion,
                    wrappingKeyAlias = health.wrappingKeyAlias,
                    hasOrphanedStagingEnvelope = health.hasOrphanedStagingEnvelope,
                )

            DatabaseKeyHealth.Uninitialized ->
                DatabaseEncryptionUiState(
                    statusLabel = "SQLCipher key envelope not initialized yet",
                )

            is DatabaseKeyHealth.Corrupted ->
                DatabaseEncryptionUiState(
                    statusLabel = "Keystore envelope error (${health.reason.name})",
                    wrappingKeyVersion = health.wrappingKeyVersion,
                    wrappingKeyAlias = health.wrappingKeyAlias,
                    isRecoveryMode = true,
                    operationMessage = health.message,
                )
        }

    override suspend fun rotateWrappingKey(): DatabaseEncryptionOperationOutcome =
        withContext(ioDispatcher) {
            when (val result = keyProvider.rotateWrappingKey()) {
                is WrappingKeyRotationResult.Rotated -> {
                    val retiredNote =
                        if (result.previousAliasRetired) {
                            " Previous alias retired."
                        } else {
                            ""
                        }
                    DatabaseEncryptionOperationOutcome(
                        success = true,
                        message =
                            "Rotated Android Keystore wrapping key from v${result.previousVersion} " +
                                "to v${result.newVersion} (${result.newAlias}).$retiredNote",
                    )
                }

                is WrappingKeyRotationResult.Failed ->
                    DatabaseEncryptionOperationOutcome(
                        success = false,
                        message = "Wrapping key rotation failed (${result.reason.name}): ${result.message}",
                    )
            }
        }

    override suspend fun rekeyDatabase(): DatabaseEncryptionOperationOutcome =
        withContext(ioDispatcher) {
            when (val result = rekeyCoordinator.rekeyDatabase()) {
                is SqlCipherRekeyResult.Success ->
                    DatabaseEncryptionOperationOutcome(
                        success = true,
                        message =
                            "SQLCipher database re-keyed with a fresh 256-bit key " +
                                "(Keystore v${result.wrappingKeyVersion}).",
                    )

                is SqlCipherRekeyResult.Failed -> {
                    val stagingNote =
                        if (result.stagingPreservedForRecovery) {
                            " Staged key preserved for automatic next-launch recovery."
                        } else {
                            ""
                        }
                    DatabaseEncryptionOperationOutcome(
                        success = false,
                        message = "${result.message}$stagingNote",
                    )
                }
            }
        }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsDatabaseEncryptionModule {
    @Binds
    @Singleton
    abstract fun bindSettingsDatabaseEncryptionGateway(impl: SettingsDatabaseEncryptionController): SettingsDatabaseEncryptionGateway
}
