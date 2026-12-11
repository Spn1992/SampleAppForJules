package com.mysmsapp.privatesms.feature.backup.drive

import android.content.Context
import android.content.Intent
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode

class OfflineDriveOAuthAuthenticator : DriveOAuthAuthenticator {
    override val isSupportedInFlavor: Boolean = false

    override suspend fun authorize(scopeMode: DriveSyncScopeMode): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive OAuth is disabled in the offline flavor",
        )

    override suspend fun handleResolutionResult(
        resultCode: Int,
        data: Intent?,
    ): DriveOAuthResult = DriveOAuthResult.Cancelled("Google Drive OAuth is disabled in the offline flavor")
}

object DriveOAuthAuthenticatorFactory {
    fun create(
        @Suppress("UNUSED_PARAMETER") context: Context,
    ): DriveOAuthAuthenticator = OfflineDriveOAuthAuthenticator()
}
