package com.mysmsapp.privatesms.feature.backup.drive

import android.content.Intent
import android.content.IntentSender
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode

sealed interface DriveOAuthResult {
    data class Authorized(
        val accessToken: String,
    ) : DriveOAuthResult

    data class ResolutionRequired(
        val intentSender: IntentSender,
    ) : DriveOAuthResult

    data class Cancelled(
        val reason: String = "Google Drive sign-in cancelled",
    ) : DriveOAuthResult

    data class Failed(
        val errorType: DriveOAuthErrorType,
        val message: String,
    ) : DriveOAuthResult
}

interface DriveOAuthAuthenticator {
    val isSupportedInFlavor: Boolean

    suspend fun authorize(scopeMode: DriveSyncScopeMode): DriveOAuthResult

    suspend fun handleResolutionResult(
        resultCode: Int,
        data: Intent?,
    ): DriveOAuthResult
}

object NoOpDriveOAuthAuthenticator : DriveOAuthAuthenticator {
    override val isSupportedInFlavor: Boolean = false

    override suspend fun authorize(scopeMode: DriveSyncScopeMode): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive OAuth is not available in this build flavor",
        )

    override suspend fun handleResolutionResult(
        resultCode: Int,
        data: Intent?,
    ): DriveOAuthResult = DriveOAuthResult.Cancelled()
}
