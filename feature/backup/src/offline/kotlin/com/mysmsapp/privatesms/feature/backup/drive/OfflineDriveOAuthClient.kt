package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode

class OfflineDriveOAuthClient : DriveOAuthClient {
    override val isSupportedInFlavor: Boolean = false

    override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest =
        throw UnsupportedOperationException("Google Drive OAuth is disabled in the offline flavor")

    override suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive OAuth is disabled in the offline flavor",
        )

    override suspend fun refreshAccessToken(
        refreshToken: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive OAuth is disabled in the offline flavor",
        )
}

object DriveOAuthClientFactory {
    fun create(
        @Suppress("UNUSED_PARAMETER") logger: PrivacySafeLogger,
        @Suppress("UNUSED_PARAMETER") redirectUri: String = "",
    ): DriveOAuthClient = OfflineDriveOAuthClient()
}
