package com.mysmsapp.privatesms.feature.settings

import android.content.Context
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
import dagger.hilt.android.qualifiers.ApplicationContext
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
    val statusLabel: String = "",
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
    private val context: Context,
    private val keyProvider: DatabaseKeyProvider,
    private val rekeyCoordinator: SqlCipherRekeyCoordinator,
    private val recoveryController: DatabaseRecoveryController,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SettingsDatabaseEncryptionGateway {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        keyProvider: DatabaseKeyProvider,
        rekeyCoordinator: SqlCipherRekeyCoordinator,
        recoveryController: DatabaseRecoveryController,
    ) : this(
        context = context,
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
                        statusLabel =
                            context.getString(
                                R.string.settings_db_encryption_recovery_required_format,
                                describeFailureReason(recoveryState.reason),
                            ),
                        isRecoveryMode = true,
                        operationMessage = recoveryGuidanceFor(recoveryState.reason),
                    )

                is DatabaseKeyRecoveryState.ResetCompleted ->
                    DatabaseEncryptionUiState(
                        statusLabel =
                            context.getString(
                                R.string.settings_db_encryption_reset_complete_format,
                                recoveryState.newWrappingKeyVersion,
                            ),
                        wrappingKeyVersion = recoveryState.newWrappingKeyVersion,
                        isResetPendingRestart = true,
                        operationMessage = context.getString(R.string.settings_db_encryption_restart_to_initialize),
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
                            context.getString(
                                R.string.settings_db_encryption_active_update_pending_format,
                                health.wrappingKeyVersion,
                            )
                        } else {
                            context.getString(
                                R.string.settings_db_encryption_active_format,
                                health.wrappingKeyVersion,
                            )
                        },
                    wrappingKeyVersion = health.wrappingKeyVersion,
                    wrappingKeyAlias = health.wrappingKeyAlias,
                    hasOrphanedStagingEnvelope = health.hasOrphanedStagingEnvelope,
                )

            DatabaseKeyHealth.Uninitialized ->
                DatabaseEncryptionUiState(
                    statusLabel = context.getString(R.string.settings_db_encryption_not_initialized),
                )

            is DatabaseKeyHealth.Corrupted ->
                DatabaseEncryptionUiState(
                    statusLabel =
                        context.getString(
                            R.string.settings_db_encryption_key_error_format,
                            describeFailureReason(health.reason),
                        ),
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
                    val messageRes =
                        if (result.previousAliasRetired) {
                            R.string.settings_db_encryption_rotated_retired_format
                        } else {
                            R.string.settings_db_encryption_rotated_format
                        }
                    DatabaseEncryptionOperationOutcome(
                        success = true,
                        message = context.getString(messageRes, result.previousVersion, result.newVersion),
                    )
                }

                is WrappingKeyRotationResult.Failed ->
                    DatabaseEncryptionOperationOutcome(
                        success = false,
                        message =
                            context.getString(
                                R.string.settings_db_encryption_rotate_failed_format,
                                describeFailureReason(result.reason),
                            ),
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
                            context.getString(
                                R.string.settings_db_encryption_rekeyed_format,
                                result.wrappingKeyVersion,
                            ),
                    )

                is SqlCipherRekeyResult.Failed -> {
                    val messageRes =
                        if (result.stagingPreservedForRecovery) {
                            R.string.settings_db_encryption_rekey_failed_recovery
                        } else {
                            R.string.settings_db_encryption_rekey_failed_unchanged
                        }
                    DatabaseEncryptionOperationOutcome(
                        success = false,
                        message = context.getString(messageRes),
                    )
                }
            }
        }

    private fun describeFailureReason(reason: DatabaseKeyFailureReason): String =
        when (reason) {
            DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING ->
                context.getString(R.string.settings_db_encryption_reason_key_missing)
            DatabaseKeyFailureReason.AEAD_TAG_MISMATCH ->
                context.getString(R.string.settings_db_encryption_reason_verification_failed)
            DatabaseKeyFailureReason.ENVELOPE_CORRUPTED ->
                context.getString(R.string.settings_db_encryption_reason_data_damaged)
            DatabaseKeyFailureReason.KEYSTORE_ERROR ->
                context.getString(R.string.settings_db_encryption_reason_storage_unavailable)
            DatabaseKeyFailureReason.IO_ERROR ->
                context.getString(R.string.settings_db_encryption_reason_io_error)
        }

    private fun recoveryGuidanceFor(reason: DatabaseKeyFailureReason): String =
        when (reason) {
            DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING ->
                context.getString(R.string.settings_db_encryption_guidance_key_missing)
            DatabaseKeyFailureReason.AEAD_TAG_MISMATCH ->
                context.getString(R.string.settings_db_encryption_guidance_verification_failed)
            DatabaseKeyFailureReason.ENVELOPE_CORRUPTED ->
                context.getString(R.string.settings_db_encryption_guidance_data_damaged)
            DatabaseKeyFailureReason.KEYSTORE_ERROR ->
                context.getString(R.string.settings_db_encryption_guidance_storage_unavailable)
            DatabaseKeyFailureReason.IO_ERROR ->
                context.getString(R.string.settings_db_encryption_guidance_io_error)
        }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsDatabaseEncryptionModule {
    @Binds
    @Singleton
    abstract fun bindSettingsDatabaseEncryptionGateway(impl: SettingsDatabaseEncryptionController): SettingsDatabaseEncryptionGateway
}
