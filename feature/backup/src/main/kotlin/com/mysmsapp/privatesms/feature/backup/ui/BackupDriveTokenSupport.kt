package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveArchiveListOutcome
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.drive.DriveRemoteArchive
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException

internal const val DRIVE_TOKEN_REFRESH_SKEW_MS: Long = 60_000L

internal sealed interface DriveTokenResolution {
    data class Valid(
        val accessToken: String,
        val updatedStatus: DriveSyncStatus,
    ) : DriveTokenResolution

    data class Failure(
        val errorType: DriveOAuthErrorType,
    ) : DriveTokenResolution
}

internal sealed interface DriveArchivePickerLoadResult {
    data class Loaded(
        val archives: List<DriveRemoteArchive>,
    ) : DriveArchivePickerLoadResult

    data class Failed(
        val errorMessage: String,
    ) : DriveArchivePickerLoadResult
}

internal suspend fun resolveValidDriveAccessToken(
    configRepository: BackupConfigRepository,
    driveOAuthClient: DriveOAuthClient,
    driveStatus: DriveSyncStatus,
    nowEpochMs: Long,
): DriveTokenResolution {
    val grantedScopeMode = driveStatus.grantedScopeMode
    if (grantedScopeMode != null && grantedScopeMode != driveStatus.scopeMode) {
        return DriveTokenResolution.Failure(DriveOAuthErrorType.INSUFFICIENT_SCOPE)
    }

    val tokens = configRepository.getDriveOAuthTokens()
    val currentToken = tokens.accessToken
    val expiresAt = tokens.expiresAtEpochMs
    val isExpired = expiresAt != null && nowEpochMs >= (expiresAt - DRIVE_TOKEN_REFRESH_SKEW_MS)

    if (!currentToken.isNullOrBlank() && !isExpired) {
        return DriveTokenResolution.Valid(currentToken, driveStatus)
    }

    val refreshToken = tokens.refreshToken
    if (!refreshToken.isNullOrBlank() && driveOAuthClient.isSupportedInFlavor) {
        return when (val refreshed = driveOAuthClient.refreshAccessToken(refreshToken, nowEpochMs)) {
            is DriveOAuthResult.Authorized ->
                persistRefreshedDriveOAuthToken(
                    configRepository = configRepository,
                    driveStatus = driveStatus,
                    existingRefreshToken = refreshToken,
                    token = refreshed.token,
                    nowEpochMs = nowEpochMs,
                )
            is DriveOAuthResult.Failed -> DriveTokenResolution.Failure(refreshed.errorType)
            is DriveOAuthResult.Cancelled -> DriveTokenResolution.Failure(DriveOAuthErrorType.INVALID_GRANT)
        }
    }

    val missingTokenError =
        if (driveStatus.lastErrorType == DriveOAuthErrorType.INSUFFICIENT_SCOPE) {
            DriveOAuthErrorType.INSUFFICIENT_SCOPE
        } else {
            DriveOAuthErrorType.INVALID_GRANT
        }
    return DriveTokenResolution.Failure(missingTokenError)
}

private suspend fun persistRefreshedDriveOAuthToken(
    configRepository: BackupConfigRepository,
    driveStatus: DriveSyncStatus,
    existingRefreshToken: String,
    token: com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthToken,
    nowEpochMs: Long,
): DriveTokenResolution.Valid {
    val rotatedRefreshToken = token.refreshToken?.takeIf { it.isNotBlank() }
    val refreshTokenRotated = rotatedRefreshToken != null && rotatedRefreshToken != existingRefreshToken
    configRepository.updateDriveOAuthTokens(
        accessToken = token.accessToken,
        refreshToken = rotatedRefreshToken ?: existingRefreshToken,
        expiresAtEpochMs = token.expiresAtEpochMs,
    )
    val updatedStatus =
        driveStatus.copy(
            grantedScopeMode = driveStatus.grantedScopeMode ?: driveStatus.scopeMode,
            tokenIssuedAtEpochMs =
                if (refreshTokenRotated) {
                    nowEpochMs
                } else {
                    driveStatus.tokenIssuedAtEpochMs ?: nowEpochMs
                },
            lastErrorType = DriveOAuthErrorType.NONE,
        )
    configRepository.updateDriveSyncStatus(updatedStatus)
    return DriveTokenResolution.Valid(token.accessToken, updatedStatus)
}

internal fun formatDriveAuthErrorMessage(
    errorType: DriveOAuthErrorType,
    diagnosticCode: String? = null,
    resources: Resources? = null,
): String =
    when (errorType) {
        DriveOAuthErrorType.INVALID_GRANT ->
            resources?.getString(R.string.backup_drive_auth_error_invalid_grant)
                ?: "Google Drive sign-in expired or was revoked. Reconnect Google Drive to continue."
        DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
            resources?.getString(R.string.backup_drive_auth_error_client_mismatch)
                ?: "Google Drive connection does not match this app. Reconnect Google Drive to continue."
        DriveOAuthErrorType.INSUFFICIENT_SCOPE ->
            resources?.getString(R.string.backup_drive_auth_error_insufficient_scope)
                ?: "Google Drive permissions are missing for the selected folder mode. Reconnect Google Drive to continue."
        DriveOAuthErrorType.NETWORK_UNAVAILABLE ->
            resources?.getString(R.string.backup_drive_auth_error_network)
                ?: "Network unavailable. Connect to the internet and try again."
        DriveOAuthErrorType.NONE ->
            if (!diagnosticCode.isNullOrBlank()) {
                DriveOAuthTokenTracker.formatNonAuthDriveRejectionMessage(diagnosticCode, resources)
            } else {
                resources?.getString(R.string.backup_drive_auth_error_not_connected)
                    ?: "Google Drive is not connected. Enable Google Drive sync to restore cloud backups."
            }
    }

@Suppress("LongParameterList")
internal suspend fun resolveDriveAccessTokenForRestore(
    configRepository: BackupConfigRepository?,
    driveOAuthClient: DriveOAuthClient,
    scopeMode: DriveSyncScopeMode,
    clockEpochMs: () -> Long,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources? = null,
): String {
    val repo =
        configRepository
            ?: throw IOException(
                resources?.getString(R.string.backup_restore_drive_config_unavailable)
                    ?: "Google Drive configuration is unavailable for restore",
            )
    return withContext(ioDispatcher) {
        val currentStatus = repo.getDriveSyncStatus().copy(scopeMode = scopeMode)
        when (
            val tokenResult =
                resolveValidDriveAccessToken(
                    configRepository = repo,
                    driveOAuthClient = driveOAuthClient,
                    driveStatus = currentStatus,
                    nowEpochMs = clockEpochMs(),
                )
        ) {
            is DriveTokenResolution.Valid -> tokenResult.accessToken
            is DriveTokenResolution.Failure -> {
                recordDriveOAuthErrorIfEnabled(repo, tokenResult.errorType)
                throw IOException(formatDriveAuthErrorMessage(tokenResult.errorType, resources = resources))
            }
        }
    }
}

@Suppress("LongParameterList")
internal suspend fun loadRemoteDriveArchivesForPicker(
    configRepository: BackupConfigRepository,
    driveOAuthClient: DriveOAuthClient,
    driveSyncClient: DriveSyncClient,
    nowEpochMs: Long,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources? = null,
): DriveArchivePickerLoadResult =
    withContext(ioDispatcher) {
        val currentStatus = configRepository.getDriveSyncStatus()
        val tokenResult =
            resolveValidDriveAccessToken(
                configRepository = configRepository,
                driveOAuthClient = driveOAuthClient,
                driveStatus = currentStatus,
                nowEpochMs = nowEpochMs,
            )
        val accessToken =
            when (tokenResult) {
                is DriveTokenResolution.Valid -> tokenResult.accessToken
                is DriveTokenResolution.Failure -> {
                    recordDriveOAuthErrorIfEnabled(configRepository, tokenResult.errorType)
                    return@withContext DriveArchivePickerLoadResult.Failed(
                        formatDriveAuthErrorMessage(tokenResult.errorType, resources = resources),
                    )
                }
            }
        when (
            val listOutcome =
                driveSyncClient.listRemoteArchives(
                    accessToken = accessToken,
                    scopeMode = currentStatus.scopeMode,
                )
        ) {
            is DriveArchiveListOutcome.Success -> DriveArchivePickerLoadResult.Loaded(listOutcome.archives)
            is DriveArchiveListOutcome.Failure -> {
                recordDriveOAuthErrorIfEnabled(configRepository, listOutcome.errorType)
                DriveArchivePickerLoadResult.Failed(
                    formatDriveAuthErrorMessage(listOutcome.errorType, listOutcome.diagnosticCode, resources = resources),
                )
            }
        }
    }

internal fun BackupSettingsUiState.applyDrivePickerLoadResult(result: DriveArchivePickerLoadResult): BackupSettingsUiState =
    when (result) {
        is DriveArchivePickerLoadResult.Loaded ->
            copy(isLoadingDriveArchives = false, driveRemoteArchives = result.archives, driveArchivePickerError = null)
        is DriveArchivePickerLoadResult.Failed ->
            copy(isLoadingDriveArchives = false, driveRemoteArchives = emptyList(), driveArchivePickerError = result.errorMessage)
    }

internal suspend fun loadInitialCredentialRecoveryNotice(
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
): Boolean =
    withContext(ioDispatcher) {
        configRepository.getPrintableRecoveryKey()
        configRepository.consumeCredentialRecoveryNotice()
    }

internal suspend fun persistPendingDriveOAuthRequest(
    configRepository: BackupConfigRepository,
    pendingRequest: com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest,
    ioDispatcher: CoroutineDispatcher,
) {
    withContext(ioDispatcher) {
        configRepository.consumePendingDriveOAuthRedirectUri()
        configRepository.setPendingDriveOAuthRequest(pendingRequest)
    }
}

internal suspend fun canReuseExistingDriveAuthorization(
    configRepository: BackupConfigRepository,
    currentStatus: DriveSyncStatus,
    nowEpochMs: Long,
    expirySkewMs: Long,
    ioDispatcher: CoroutineDispatcher,
): Boolean {
    val hasUsableToken = withContext(ioDispatcher) { hasUsableDriveToken(configRepository, nowEpochMs, expirySkewMs) }
    val hasScopeMismatch = currentStatus.grantedScopeMode != null && currentStatus.grantedScopeMode != currentStatus.scopeMode
    return hasUsableToken && !hasBlockingDriveAuthError(currentStatus.lastErrorType) && !hasScopeMismatch
}

@Suppress("TooGenericExceptionCaught")
internal suspend fun runBackupNowAndFormatOutcome(
    orchestrator: com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator,
    nowEpochMs: Long,
    resources: Resources? = null,
): BackupExecutionOutcomeStatus =
    try {
        formatBackupExecutionOutcome(orchestrator.runBackupNow(nowEpochMs), resources)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: SecurityException) {
        BackupExecutionOutcomeStatus(
            message =
                sanitizeBackupErrorMessage(
                    e.message,
                    resources?.getString(R.string.backup_sms_permission_required)
                        ?: "SMS permission is required to back up messages",
                ),
            statusKind = BackupStatusKind.ERROR,
            failedOperation = BackupRetryOperation.LocalBackup,
        )
    } catch (e: Exception) {
        BackupExecutionOutcomeStatus(
            message =
                sanitizeBackupErrorMessage(
                    e.message,
                    resources?.getString(R.string.backup_local_backup_failed)
                        ?: "Local folder backup could not be completed. Please try again.",
                ),
            statusKind = BackupStatusKind.ERROR,
            failedOperation = BackupRetryOperation.LocalBackup,
        )
    }
