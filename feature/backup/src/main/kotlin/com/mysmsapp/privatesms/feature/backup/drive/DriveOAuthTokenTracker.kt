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
            isQuotaOrUploadRejectionPayload(httpStatus, lower) -> DriveOAuthErrorType.NONE
            isInsufficientScopePayload(httpStatus, lower) -> DriveOAuthErrorType.INSUFFICIENT_SCOPE
            httpStatus == HTTP_UNAUTHORIZED -> DriveOAuthErrorType.INVALID_GRANT
            httpStatus in HTTP_CLIENT_ERROR_MIN..HTTP_CLIENT_ERROR_MAX &&
                httpStatus != HTTP_REQUEST_TIMEOUT &&
                httpStatus != HTTP_TOO_MANY_REQUESTS -> DriveOAuthErrorType.NONE
            else -> DriveOAuthErrorType.NETWORK_UNAVAILABLE
        }
    }

    fun isQuotaErrorPayload(responseBody: String): Boolean {
        val lower = responseBody.lowercase()
        return QUOTA_REJECTION_MARKERS.any { lower.contains(it) }
    }

    fun formatNonAuthDriveRejectionMessage(diagnosticCode: String?): String {
        val lower = diagnosticCode?.lowercase().orEmpty()
        return when {
            lower.contains("quota") ->
                "Google Drive storage quota is full. Free up space in Google Drive and try again."
            lower.contains("413") || lower.contains("too_large") ->
                "Google Drive rejected the backup because the file exceeded the upload limit."
            else ->
                "Google Drive rejected the backup request. Please try again later."
        }
    }

    private fun isQuotaOrUploadRejectionPayload(
        httpStatus: Int,
        lowerBody: String,
    ): Boolean =
        httpStatus == HTTP_BAD_REQUEST ||
            httpStatus == HTTP_PAYLOAD_TOO_LARGE ||
            QUOTA_REJECTION_MARKERS.any { lowerBody.contains(it) }

    private fun isClientMismatchPayload(
        httpStatus: Int,
        lowerBody: String,
    ): Boolean =
        CLIENT_MISMATCH_MARKERS.any { lowerBody.contains(it) } ||
            (httpStatus == HTTP_FORBIDDEN && lowerBody.contains("android_client"))

    private fun isInsufficientScopePayload(
        httpStatus: Int,
        lowerBody: String,
    ): Boolean =
        INSUFFICIENT_SCOPE_MARKERS.any { lowerBody.contains(it) } ||
            (httpStatus == HTTP_FORBIDDEN && HTTP_403_SCOPE_MARKERS.any { lowerBody.contains(it) })

    private const val HTTP_BAD_REQUEST = 400
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_FORBIDDEN = 403
    private const val HTTP_REQUEST_TIMEOUT = 408
    private const val HTTP_PAYLOAD_TOO_LARGE = 413
    private const val HTTP_TOO_MANY_REQUESTS = 429
    private const val HTTP_CLIENT_ERROR_MIN = 400
    private const val HTTP_CLIENT_ERROR_MAX = 499

    private val QUOTA_REJECTION_MARKERS =
        listOf(
            "storagequotaexceeded",
            "quotaexceeded",
            "userratelimitexceeded",
            "ratelimitexceeded",
            "dailylimitexceeded",
            "upload_too_large",
            "payload too large",
        )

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
