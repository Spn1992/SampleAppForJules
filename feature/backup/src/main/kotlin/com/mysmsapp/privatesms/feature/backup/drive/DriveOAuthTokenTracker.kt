package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.DriveTokenHealthState
import com.mysmsapp.privatesms.core.model.OAuthPublishingMode
import kotlin.math.ceil

data class DriveBannerAlert(
    val healthState: DriveTokenHealthState,
    val message: String,
    val actionLabel: String = "Reconnect",
)

object DriveOAuthTokenTracker {
    const val MILLIS_PER_DAY: Long = 24L * 60L * 60L * 1000L
    const val TESTING_MODE_EXPIRY_DAYS: Int = 7
    const val WARNING_THRESHOLD_DAY: Int = 4 // Warn once >= 4 days old (<= 3 days remaining, i.e., well before day 7)

    /**
     * Evaluates OAuth token age and error codes (`invalid_grant`, `client_user_mismatch`)
     * to surface proactive expiry banners in Backup Settings before day 7 while primary SAF
     * backups continue uninterrupted.
     */
    fun evaluateAlert(
        status: DriveSyncStatus,
        nowEpochMs: Long,
    ): DriveBannerAlert? {
        if (!status.enabled) return null

        when (status.lastErrorType) {
            DriveOAuthErrorType.INVALID_GRANT -> {
                return DriveBannerAlert(
                    healthState = DriveTokenHealthState.AUTH_ERROR,
                    message = "Drive OAuth token expired or revoked (invalid_grant). Primary SAF backups continue.",
                )
            }
            DriveOAuthErrorType.CLIENT_USER_MISMATCH -> {
                return DriveBannerAlert(
                    healthState = DriveTokenHealthState.AUTH_ERROR,
                    message = "Drive OAuth signing-key or client mismatch (client_user_mismatch). Primary SAF backups continue.",
                )
            }
            DriveOAuthErrorType.NETWORK_UNAVAILABLE -> {
                // Transient offline state does not mean OAuth is broken; check token age below.
            }
            DriveOAuthErrorType.NONE -> Unit
        }

        if (status.publishingMode == OAuthPublishingMode.TESTING) {
            val issuedAt =
                status.tokenIssuedAtEpochMs ?: return DriveBannerAlert(
                    healthState = DriveTokenHealthState.AUTH_ERROR,
                    message = "Drive OAuth connection required for mirror uploads",
                )
            val elapsedMs = (nowEpochMs - issuedAt).coerceAtLeast(0L)
            val expiryWindowMs = TESTING_MODE_EXPIRY_DAYS * MILLIS_PER_DAY
            if (elapsedMs >= expiryWindowMs) {
                return DriveBannerAlert(
                    healthState = DriveTokenHealthState.EXPIRED_TESTING_WINDOW,
                    message = "Drive OAuth token expired after 7 days (Testing mode). Primary SAF backups continue.",
                )
            }

            val warningStartMs = WARNING_THRESHOLD_DAY * MILLIS_PER_DAY
            if (elapsedMs >= warningStartMs) {
                val remainingMs = expiryWindowMs - elapsedMs
                val remainingDays =
                    ceil(remainingMs.toDouble() / MILLIS_PER_DAY.toDouble())
                        .toInt()
                        .coerceAtLeast(1)
                val dayWord = if (remainingDays == 1) "day" else "days"
                return DriveBannerAlert(
                    healthState = DriveTokenHealthState.EXPIRING_SOON,
                    message = "Drive OAuth token expires in $remainingDays $dayWord (Testing mode)",
                )
            }
        }

        return null
    }

    fun classifyOAuthErrorPayload(
        httpStatus: Int,
        responseBody: String,
    ): DriveOAuthErrorType {
        val lower = responseBody.lowercase()
        return when {
            lower.contains("invalid_grant") -> DriveOAuthErrorType.INVALID_GRANT
            lower.contains("client_user_mismatch") ||
                lower.contains("package name and certificate fingerprint do not match") ||
                lower.contains("unauthorized_client") -> DriveOAuthErrorType.CLIENT_USER_MISMATCH
            httpStatus == 401 -> DriveOAuthErrorType.INVALID_GRANT
            httpStatus == 403 && lower.contains("android_client") -> DriveOAuthErrorType.CLIENT_USER_MISMATCH
            else -> DriveOAuthErrorType.NETWORK_UNAVAILABLE
        }
    }
}
