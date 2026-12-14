package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class DriveOAuthToken(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAtEpochMs: Long? = null,
) {
    override fun toString(): String = "DriveOAuthToken(REDACTED)"
}

data class DriveOAuthRequest(
    val authorizationUrl: String,
    val state: String,
    val codeVerifier: String,
    val redirectUri: String,
    val scopeMode: DriveSyncScopeMode,
) {
    override fun toString(): String = "DriveOAuthRequest(scopeMode=$scopeMode, REDACTED)"
}

sealed interface DriveOAuthRedirectResult {
    data class AuthorizationCode(
        val code: String,
    ) : DriveOAuthRedirectResult

    data class Cancelled(
        val reason: String = "Google Drive sign-in cancelled",
    ) : DriveOAuthRedirectResult

    data class Failed(
        val errorType: DriveOAuthErrorType,
        val message: String,
    ) : DriveOAuthRedirectResult
}

sealed interface DriveOAuthResult {
    data class Authorized(
        val token: DriveOAuthToken,
    ) : DriveOAuthResult

    data class Cancelled(
        val reason: String = "Google Drive sign-in cancelled",
    ) : DriveOAuthResult

    data class Failed(
        val errorType: DriveOAuthErrorType,
        val message: String,
    ) : DriveOAuthResult
}

interface DriveOAuthClient {
    val isSupportedInFlavor: Boolean

    fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest

    fun parseRedirectUri(
        redirectUriString: String,
        expectedState: String,
    ): DriveOAuthRedirectResult {
        val parsedUri =
            runCatching { URI(redirectUriString) }.getOrNull()
                ?: return DriveOAuthRedirectResult.Failed(
                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                    message = "Invalid OAuth redirect URI",
                )
        val params = parseQueryParams(parsedUri.rawQuery)
        val error = params["error"]
        if (!error.isNullOrBlank()) {
            if (error.equals("access_denied", ignoreCase = true)) {
                return DriveOAuthRedirectResult.Cancelled("Google Drive sign-in cancelled")
            }
            val description = params["error_description"]
            val errorType =
                DriveOAuthTokenTracker.classifyOAuthErrorPayload(
                    httpStatus = 400,
                    responseBody = "$error ${description.orEmpty()}",
                )
            return DriveOAuthRedirectResult.Failed(
                errorType = errorType,
                message =
                    description?.takeIf { it.isNotBlank() }
                        ?: "Google Drive sign-in failed ($error)",
            )
        }
        val state = params["state"]
        if (state.isNullOrBlank() || state != expectedState) {
            return DriveOAuthRedirectResult.Failed(
                errorType = DriveOAuthErrorType.INVALID_GRANT,
                message = "OAuth state mismatch. Please try connecting again.",
            )
        }
        val code = params["code"]
        if (code.isNullOrBlank()) {
            return DriveOAuthRedirectResult.Cancelled("Google Drive sign-in cancelled")
        }
        return DriveOAuthRedirectResult.AuthorizationCode(code)
    }

    suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): DriveOAuthResult

    suspend fun refreshAccessToken(
        refreshToken: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): DriveOAuthResult

    companion object {
        internal fun parseQueryParams(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eqIndex = pair.indexOf('=')
                val rawKey = if (eqIndex >= 0) pair.substring(0, eqIndex) else pair
                val rawValue = if (eqIndex >= 0) pair.substring(eqIndex + 1) else ""
                val key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8.name())
                val value = URLDecoder.decode(rawValue, StandardCharsets.UTF_8.name())
                result[key] = value
            }
            return result
        }
    }
}

object NoOpDriveOAuthClient : DriveOAuthClient {
    override val isSupportedInFlavor: Boolean = false

    override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest =
        throw UnsupportedOperationException("Google Drive OAuth is not available in this build flavor")

    override suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive OAuth is not available in this build flavor",
        )

    override suspend fun refreshAccessToken(
        refreshToken: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive OAuth is not available in this build flavor",
        )
}

object DriveOAuthRedirectBridge {
    private val _redirectUris = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val redirectUris: SharedFlow<String> = _redirectUris.asSharedFlow()

    fun deliverRedirect(uriString: String) {
        if (uriString.isNotBlank()) {
            _redirectUris.tryEmit(uriString)
        }
    }
}
