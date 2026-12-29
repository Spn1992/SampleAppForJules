package com.mysmsapp.privatesms.feature.backup.ui

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

@Suppress("TooGenericExceptionCaught")
internal suspend fun exchangeDriveAuthCodeSafely(
    driveOAuthClient: DriveOAuthClient,
    code: String,
    pending: PendingDriveOAuthRequest,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources? = null,
): DriveOAuthResult =
    try {
        withContext(ioDispatcher) {
            driveOAuthClient.exchangeAuthorizationCode(
                code = code,
                codeVerifier = pending.codeVerifier,
                redirectUri = pending.redirectUri,
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.INVALID_GRANT,
            message =
                sanitizeBackupErrorMessage(
                    e.message,
                    resources?.getString(R.string.backup_drive_signin_failed)
                        ?: "Google Drive sign-in could not be completed. Please try again.",
                ),
        )
    }

internal sealed interface DriveOAuthFlowOutcome {
    val message: String

    data class Connected(
        override val message: String = "Google Drive connected",
    ) : DriveOAuthFlowOutcome

    data class Cancelled(
        override val message: String,
    ) : DriveOAuthFlowOutcome

    data class Failed(
        override val message: String,
    ) : DriveOAuthFlowOutcome
}

@Suppress("LongParameterList")
internal suspend fun persistDriveOAuthOutcome(
    result: DriveOAuthResult,
    grantedScopeMode: DriveSyncScopeMode,
    configRepository: BackupConfigRepository,
    clockEpochMs: () -> Long,
    ioDispatcher: CoroutineDispatcher,
    resources: Resources? = null,
): DriveOAuthFlowOutcome =
    when (result) {
        is DriveOAuthResult.Authorized -> {
            val now = clockEpochMs()
            withContext(ioDispatcher) {
                val existingRefreshToken = configRepository.getDriveRefreshToken()
                configRepository.updateDriveOAuthTokens(
                    accessToken = result.token.accessToken,
                    refreshToken = result.token.refreshToken ?: existingRefreshToken,
                    expiresAtEpochMs = result.token.expiresAtEpochMs,
                )
                val current = configRepository.getDriveSyncStatus()
                configRepository.updateDriveSyncStatus(
                    current.copy(
                        enabled = true,
                        scopeMode = grantedScopeMode,
                        grantedScopeMode = grantedScopeMode,
                        remoteFolderId = null,
                        lastSyncedEpochMs = null,
                        tokenIssuedAtEpochMs = now,
                        lastErrorType = DriveOAuthErrorType.NONE,
                    ),
                )
                configRepository.updateLastDriveBackupWatermark(null)
            }
            DriveOAuthFlowOutcome.Connected(
                message = resources?.getString(R.string.backup_drive_connected) ?: "Google Drive connected",
            )
        }
        is DriveOAuthResult.Cancelled -> DriveOAuthFlowOutcome.Cancelled(result.reason)
        is DriveOAuthResult.Failed -> {
            withContext(ioDispatcher) {
                recordDriveOAuthErrorIfEnabled(configRepository, result.errorType)
            }
            DriveOAuthFlowOutcome.Failed(result.message)
        }
    }

internal data class DriveOAuthRedirectContext(
    val configRepository: BackupConfigRepository,
    val driveOAuthClient: DriveOAuthClient,
    val clockEpochMs: () -> Long,
    val ioDispatcher: CoroutineDispatcher,
    val onExchangingChanged: (Boolean) -> Unit,
    val resources: Resources? = null,
)

internal suspend fun processPendingDriveOAuthRedirect(
    context: DriveOAuthRedirectContext,
    redirectUriString: String,
    preloadedPending: PendingDriveOAuthRequest? = null,
): DriveOAuthFlowOutcome? {
    val pending =
        withContext(context.ioDispatcher) {
            context.configRepository.consumePendingDriveOAuthRedirectUri()
            preloadedPending ?: context.configRepository.getPendingDriveOAuthRequest()
        } ?: return null

    if (pending.isExpired(context.clockEpochMs())) {
        withContext(context.ioDispatcher) {
            context.configRepository.setPendingDriveOAuthRequest(null)
        }
        return DriveOAuthFlowOutcome.Failed(
            context.resources?.getString(R.string.backup_drive_signin_expired)
                ?: "Google Drive sign-in expired. Please try connecting again.",
        )
    }

    val parsed =
        context.driveOAuthClient.parseRedirectUri(
            redirectUriString = redirectUriString,
            expectedState = pending.state,
            resources = context.resources,
        )
    if (parsed is DriveOAuthRedirectResult.Failed && parsed.isInvalidState) {
        return null
    }

    withContext(context.ioDispatcher) {
        context.configRepository.setPendingDriveOAuthRequest(null)
    }

    return when (parsed) {
        is DriveOAuthRedirectResult.AuthorizationCode -> {
            context.onExchangingChanged(true)
            try {
                val result =
                    exchangeDriveAuthCodeSafely(
                        driveOAuthClient = context.driveOAuthClient,
                        code = parsed.code,
                        pending = pending,
                        ioDispatcher = context.ioDispatcher,
                        resources = context.resources,
                    )
                persistDriveOAuthOutcome(
                    result = result,
                    grantedScopeMode = pending.scopeMode,
                    configRepository = context.configRepository,
                    clockEpochMs = context.clockEpochMs,
                    ioDispatcher = context.ioDispatcher,
                    resources = context.resources,
                )
            } finally {
                context.onExchangingChanged(false)
            }
        }
        is DriveOAuthRedirectResult.Cancelled -> DriveOAuthFlowOutcome.Cancelled(parsed.reason)
        is DriveOAuthRedirectResult.Failed -> {
            withContext(context.ioDispatcher) { recordDriveOAuthErrorIfEnabled(context.configRepository, parsed.errorType) }
            DriveOAuthFlowOutcome.Failed(parsed.message)
        }
    }
}

internal suspend fun clearPendingDriveOAuthState(
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
) {
    withContext(ioDispatcher) {
        configRepository.setPendingDriveOAuthRequest(null)
        configRepository.consumePendingDriveOAuthRedirectUri()
    }
}

internal suspend fun resetDriveTokensForScopeChange(
    configRepository: BackupConfigRepository,
    ioDispatcher: CoroutineDispatcher,
) {
    withContext(ioDispatcher) {
        configRepository.updateDriveOAuthTokens(
            accessToken = null,
            refreshToken = null,
            expiresAtEpochMs = null,
        )
        configRepository.setPendingDriveOAuthRequest(null)
        configRepository.consumePendingDriveOAuthRedirectUri()
    }
}

internal data class RestoredPendingDriveOAuth(
    val pendingRequest: PendingDriveOAuthRequest,
    val pendingRedirectUri: String?,
)

internal suspend fun loadRestoredPendingDriveOAuth(
    configRepository: BackupConfigRepository,
    nowEpochMs: Long,
    ioDispatcher: CoroutineDispatcher,
): RestoredPendingDriveOAuth? {
    val pending = withContext(ioDispatcher) { configRepository.getPendingDriveOAuthRequest() } ?: return null
    if (pending.isExpired(nowEpochMs)) {
        clearPendingDriveOAuthState(configRepository, ioDispatcher)
        return null
    }
    val pendingRedirect = withContext(ioDispatcher) { configRepository.consumePendingDriveOAuthRedirectUri() }
    return RestoredPendingDriveOAuth(pendingRequest = pending, pendingRedirectUri = pendingRedirect)
}

internal fun applyDriveScopeModeConfig(
    configRepository: BackupConfigRepository,
    mode: DriveSyncScopeMode,
): Boolean {
    val current = configRepository.getDriveSyncStatus()
    if (current.scopeMode == mode) return false
    val needsReconsent = current.enabled
    configRepository.updateDriveSyncStatus(
        current.copy(
            scopeMode = mode,
            grantedScopeMode = if (needsReconsent) null else current.grantedScopeMode,
            tokenIssuedAtEpochMs = if (needsReconsent) null else current.tokenIssuedAtEpochMs,
            remoteFolderId = null,
            lastSyncedEpochMs = null,
            lastErrorType = if (needsReconsent) DriveOAuthErrorType.INSUFFICIENT_SCOPE else current.lastErrorType,
        ),
    )
    configRepository.updateLastDriveBackupWatermark(null)
    return needsReconsent
}

internal fun hasBlockingDriveAuthError(errorType: DriveOAuthErrorType): Boolean =
    errorType == DriveOAuthErrorType.INVALID_GRANT ||
        errorType == DriveOAuthErrorType.CLIENT_USER_MISMATCH ||
        errorType == DriveOAuthErrorType.INSUFFICIENT_SCOPE

internal fun recordDriveOAuthErrorIfEnabled(
    configRepository: BackupConfigRepository,
    errorType: DriveOAuthErrorType,
) {
    val current = configRepository.getDriveSyncStatus()
    if (current.enabled) {
        configRepository.updateDriveSyncStatus(current.copy(lastErrorType = errorType))
    }
}

internal fun hasUsableDriveToken(
    configRepository: BackupConfigRepository,
    nowEpochMs: Long,
    expirySkewMs: Long,
): Boolean {
    val tokens = configRepository.getDriveOAuthTokens()
    val expiresAt = tokens.expiresAtEpochMs
    val accessValid =
        !tokens.accessToken.isNullOrBlank() &&
            (expiresAt == null || expiresAt > nowEpochMs + expirySkewMs)
    return accessValid || !tokens.refreshToken.isNullOrBlank()
}
