package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseRecoveryController
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyCoordinator
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyResult
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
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
                        statusLabel = "Recovery required: ${describeFailureReason(recoveryState.reason)}",
                        isRecoveryMode = true,
                        operationMessage = recoveryGuidanceFor(recoveryState.reason),
                    )

                is DatabaseKeyRecoveryState.ResetCompleted ->
                    DatabaseEncryptionUiState(
                        statusLabel = "Database reset complete (Key v${recoveryState.newWrappingKeyVersion}) — restart required",
                        wrappingKeyVersion = recoveryState.newWrappingKeyVersion,
                        isResetPendingRestart = true,
                        operationMessage = "Restart the app to initialize the new encrypted database.",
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
                            "AES-256 encryption active (Key v${health.wrappingKeyVersion}, update pending)"
                        } else {
                            "AES-256 encryption active (Key v${health.wrappingKeyVersion})"
                        },
                    wrappingKeyVersion = health.wrappingKeyVersion,
                    wrappingKeyAlias = health.wrappingKeyAlias,
                    hasOrphanedStagingEnvelope = health.hasOrphanedStagingEnvelope,
                )

            DatabaseKeyHealth.Uninitialized ->
                DatabaseEncryptionUiState(
                    statusLabel = "Database encryption key not initialized yet",
                )

            is DatabaseKeyHealth.Corrupted ->
                DatabaseEncryptionUiState(
                    statusLabel = "Encryption key error: ${describeFailureReason(health.reason)}",
                    wrappingKeyVersion = health.wrappingKeyVersion,
                    wrappingKeyAlias = health.wrappingKeyAlias,
                    isRecoveryMode = true,
                    operationMessage = recoveryGuidanceFor(health.reason),
                )
        }

    override suspend fun rotateWrappingKey(): DatabaseEncryptionOperationOutcome =
        withContext(ioDispatcher) {
            when (val result = keyProvider.rotateWrappingKey()) {
                is WrappingKeyRotationResult.Rotated -> {
                    val retiredNote =
                        if (result.previousAliasRetired) {
                            " Previous key retired."
                        } else {
                            ""
                        }
                    DatabaseEncryptionOperationOutcome(
                        success = true,
                        message =
                            "Rotated device protection key from v${result.previousVersion} " +
                                "to v${result.newVersion}.$retiredNote",
                    )
                }

                is WrappingKeyRotationResult.Failed ->
                    DatabaseEncryptionOperationOutcome(
                        success = false,
                        message =
                            "Could not rotate the device protection key: " +
                                "${describeFailureReason(result.reason)}. Try again after restarting the app.",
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
                            "Encrypted database re-keyed with a fresh 256-bit key " +
                                "(Key v${result.wrappingKeyVersion}).",
                    )

                is SqlCipherRekeyResult.Failed -> {
                    val stagingNote =
                        if (result.stagingPreservedForRecovery) {
                            " Your existing data is safe and the pending key update will be recovered automatically on next launch."
                        } else {
                            " Your existing encrypted database was not changed."
                        }
                    DatabaseEncryptionOperationOutcome(
                        success = false,
                        message = "Could not re-key the encrypted database.$stagingNote",
                    )
                }
            }
        }

    private fun describeFailureReason(reason: DatabaseKeyFailureReason): String =
        when (reason) {
            DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING -> "device encryption key is missing"
            DatabaseKeyFailureReason.AEAD_TAG_MISMATCH -> "encryption key verification failed"
            DatabaseKeyFailureReason.ENVELOPE_CORRUPTED -> "saved encryption key data is damaged"
            DatabaseKeyFailureReason.KEYSTORE_ERROR -> "device security storage is unavailable"
            DatabaseKeyFailureReason.IO_ERROR -> "could not read encryption key storage"
        }

    private fun recoveryGuidanceFor(reason: DatabaseKeyFailureReason): String =
        when (reason) {
            DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING ->
                "Your device security key could not be found. Restart the app or reset encrypted local storage from recovery."
            DatabaseKeyFailureReason.AEAD_TAG_MISMATCH ->
                "The saved encryption key could not be verified. Restart the app or restore from an encrypted backup."
            DatabaseKeyFailureReason.ENVELOPE_CORRUPTED ->
                "The saved encryption key file is damaged. Restore from an encrypted backup or reset local storage."
            DatabaseKeyFailureReason.KEYSTORE_ERROR ->
                "Device security storage is temporarily unavailable. Restart your phone and try again."
            DatabaseKeyFailureReason.IO_ERROR ->
                "Could not access local encryption key storage. Free up storage space and try again."
        }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsDatabaseEncryptionModule {
    @Binds
    @Singleton
    abstract fun bindSettingsDatabaseEncryptionGateway(impl: SettingsDatabaseEncryptionController): SettingsDatabaseEncryptionGateway
}
