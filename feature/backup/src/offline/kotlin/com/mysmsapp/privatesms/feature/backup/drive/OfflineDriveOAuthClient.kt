package com.mysmsapp.privatesms.feature.backup.drive

import android.content.res.Resources
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.R

class OfflineDriveOAuthClient(
    private val resources: Resources? = null,
) : DriveOAuthClient {
    override val isSupportedInFlavor: Boolean = false

    private fun disabledMessage(): String =
        resources?.getString(R.string.backup_drive_offline_oauth_disabled)
            ?: "Google Drive backup is not available in this version of the app."

    override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest =
        throw UnsupportedOperationException(disabledMessage())

    override suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = disabledMessage(),
        )

    override suspend fun refreshAccessToken(
        refreshToken: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = disabledMessage(),
        )
}

object DriveOAuthClientFactory {
    fun create(
        @Suppress("UNUSED_PARAMETER") logger: PrivacySafeLogger,
        @Suppress("UNUSED_PARAMETER") redirectUri: String = "",
        resources: Resources? = null,
    ): DriveOAuthClient = OfflineDriveOAuthClient(resources = resources)
}
