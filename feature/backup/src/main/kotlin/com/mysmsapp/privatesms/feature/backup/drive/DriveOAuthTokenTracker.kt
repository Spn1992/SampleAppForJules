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

        evaluateErrorAlert(status.lastErrorType)?.let { return it }

        if (status.publishingMode == OAuthPublishingMode.TESTING) {
            val issuedAt =
                status.tokenIssuedAtEpochMs ?: return DriveBannerAlert(
                    healthState = DriveTokenHealthState.AUTH_ERROR,
                    message = "Sign in to Google Drive to mirror backups to the cloud.",
                )
            val elapsedMs = (nowEpochMs - issuedAt).coerceAtLeast(0L)
            val expiryWindowMs = TESTING_MODE_EXPIRY_DAYS * MILLIS_PER_DAY
            if (elapsedMs >= expiryWindowMs) {
                return DriveBannerAlert(
                    healthState = DriveTokenHealthState.EXPIRED_TESTING_WINDOW,
                    message =
                        "Google Drive sign-in expired after 7 days. " +
                            "Reconnect to resume cloud sync. Local folder backups continue normally.",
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
                    message =
                        "Google Drive sign-in expires in $remainingDays $dayWord. " +
                            "Reconnect soon to keep cloud sync active.",
                )
            }
        }

        return null
    }

    private fun evaluateErrorAlert(errorType: DriveOAuthErrorType): DriveBannerAlert? =
        when (errorType) {
            DriveOAuthErrorType.INVALID_GRANT ->
                DriveBannerAlert(
                    healthState = DriveTokenHealthState.AUTH_ERROR,
                    message =
                        "Google Drive sign-in expired or was revoked. " +
                            "Your local folder backups continue normally.",
                )
            DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
                DriveBannerAlert(
                    healthState = DriveTokenHealthState.AUTH_ERROR,
                    message =
                        "Google Drive connection does not match this app installation. " +
                            "Reconnect to resume cloud sync. Local folder backups continue normally.",
                )
            DriveOAuthErrorType.INSUFFICIENT_SCOPE ->
                DriveBannerAlert(
                    healthState = DriveTokenHealthState.AUTH_ERROR,
                    message =
                        "Google Drive permissions do not match the selected cloud folder mode. " +
                            "Local folder backups continue normally.",
                )
            DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            DriveOAuthErrorType.NONE,
            -> null
        }

    fun classifyOAuthErrorPayload(
        httpStatus: Int,
        responseBody: String,
    ): DriveOAuthErrorType {
        val lower = responseBody.lowercase()
        return when {
            lower.contains("invalid_grant") -> DriveOAuthErrorType.INVALID_GRANT
            isClientMismatchPayload(httpStatus, lower) -> DriveOAuthErrorType.CLIENT_USER_MISMATCH
            isInsufficientScopePayload(httpStatus, lower) -> DriveOAuthErrorType.INSUFFICIENT_SCOPE
            httpStatus == 401 -> DriveOAuthErrorType.INVALID_GRANT
            else -> DriveOAuthErrorType.NETWORK_UNAVAILABLE
        }
    }

    private fun isClientMismatchPayload(
        httpStatus: Int,
        lowerBody: String,
    ): Boolean =
        CLIENT_MISMATCH_MARKERS.any { lowerBody.contains(it) } ||
            (httpStatus == 403 && lowerBody.contains("android_client"))

    private fun isInsufficientScopePayload(
        httpStatus: Int,
        lowerBody: String,
    ): Boolean =
        INSUFFICIENT_SCOPE_MARKERS.any { lowerBody.contains(it) } ||
            (httpStatus == 403 && HTTP_403_SCOPE_MARKERS.any { lowerBody.contains(it) })

    private val CLIENT_MISMATCH_MARKERS =
        listOf(
            "client_user_mismatch",
            "package name and certificate fingerprint do not match",
            "unauthorized_client",
        )

    private val INSUFFICIENT_SCOPE_MARKERS =
        listOf(
            "insufficientpermissions",
            "access_token_scope_insufficient",
            "insufficient_scope",
            "insufficient authentication scopes",
        )

    private val HTTP_403_SCOPE_MARKERS =
        listOf(
            "permission_denied",
            "insufficient",
            "forbidden",
            "scope",
        )
}
