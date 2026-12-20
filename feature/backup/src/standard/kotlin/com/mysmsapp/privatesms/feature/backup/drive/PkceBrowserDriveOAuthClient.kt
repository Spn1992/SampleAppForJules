package com.mysmsapp.privatesms.feature.backup.drive

import android.content.res.Resources
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.BuildConfig
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.StandardBackupTransportModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

@Serializable
private data class GoogleTokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresInSeconds: Long? = null,
    @SerialName("error") val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)

data class DriveOAuthEndpoints(
    val authorizationEndpoint: String = PkceBrowserDriveOAuthClient.DEFAULT_AUTHORIZATION_ENDPOINT,
    val tokenEndpoint: String = PkceBrowserDriveOAuthClient.DEFAULT_TOKEN_ENDPOINT,
)

/**
 * RFC 7636 PKCE browser OAuth 2.0 client for Google Drive in the `standard` flavor.
 *
 * Uses zero proprietary Google Play Services SDKs so F-Droid and de-Googled builds remain clean.
 * Strictly allows only minimal Drive scopes (`drive.file` or `drive.appdata`).
 */
@Suppress("LongParameterList")
class PkceBrowserDriveOAuthClient(
    private val logger: PrivacySafeLogger,
    private val clientId: String = BuildConfig.DRIVE_OAUTH_CLIENT_ID,
    private val redirectUri: String = DEFAULT_REDIRECT_URI,
    private val endpoints: DriveOAuthEndpoints = DriveOAuthEndpoints(),
    private val httpClient: OkHttpClient = StandardBackupTransportModule.provideDriveBackupHttpClient(),
    private val secureRandom: SecureRandom = SecureRandom(),
    private val resources: Resources? = null,
) : DriveOAuthClient {
    private val json = Json { ignoreUnknownKeys = true }

    override val isSupportedInFlavor: Boolean = true

    override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest {
        require(clientId.isNotBlank()) {
            resources?.getString(R.string.backup_drive_client_id_missing)
                ?: "Google Drive OAuth client ID is not configured for this build (set DRIVE_OAUTH_CLIENT_ID)."
        }
        require(redirectUri.isNotBlank()) {
            resources?.getString(R.string.backup_drive_signin_unavailable_build)
                ?: "Google Drive sign-in is not available in this build."
        }
        validateAllowedScope(scopeMode)
        val codeVerifier = generateUrlSafeRandom(CODE_VERIFIER_BYTE_LENGTH)
        val codeChallenge = computeS256CodeChallenge(codeVerifier)
        val state = generateUrlSafeRandom(STATE_BYTE_LENGTH)

        val authUrl =
            endpoints.authorizationEndpoint
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("response_type", "code")
                .addQueryParameter("client_id", clientId)
                .addQueryParameter("redirect_uri", redirectUri)
                .addQueryParameter("scope", scopeMode.oauthScope)
                .addQueryParameter("code_challenge", codeChallenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("state", state)
                .addQueryParameter("access_type", "offline")
                .addQueryParameter("prompt", "consent")
                .build()
                .toString()

        return DriveOAuthRequest(
            authorizationUrl = authUrl,
            state = state,
            codeVerifier = codeVerifier,
            redirectUri = redirectUri,
            scopeMode = scopeMode,
        )
    }

    private fun validateAllowedScope(scopeMode: DriveSyncScopeMode) {
        require(scopeMode.oauthScope in ALLOWED_SCOPES) {
            resources?.getString(R.string.backup_drive_unsupported_folder_option)
                ?: "Unsupported Google Drive folder option selected."
        }
    }

    override suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        withContext(Dispatchers.IO) {
            if (clientId.isBlank()) {
                return@withContext DriveOAuthResult.Failed(
                    errorType = DriveOAuthErrorType.CLIENT_USER_MISMATCH,
                    message =
                        resources?.getString(R.string.backup_drive_client_id_missing)
                            ?: "Google Drive OAuth client ID is not configured for this build (set DRIVE_OAUTH_CLIENT_ID).",
                )
            }
            val formBody =
                FormBody
                    .Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("client_id", clientId)
                    .add("redirect_uri", redirectUri)
                    .add("code_verifier", codeVerifier)
                    .build()

            executeTokenRequest(
                formBody = formBody,
                existingRefreshToken = null,
                nowEpochMs = nowEpochMs,
                eventPrefix = "drive_oauth_exchange",
            )
        }

    override suspend fun refreshAccessToken(
        refreshToken: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        withContext(Dispatchers.IO) {
            if (clientId.isBlank()) {
                return@withContext DriveOAuthResult.Failed(
                    errorType = DriveOAuthErrorType.CLIENT_USER_MISMATCH,
                    message =
                        resources?.getString(R.string.backup_drive_client_id_missing)
                            ?: "Google Drive OAuth client ID is not configured for this build (set DRIVE_OAUTH_CLIENT_ID).",
                )
            }
            if (refreshToken.isBlank()) {
                return@withContext DriveOAuthResult.Failed(
                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                    message =
                        resources?.getString(R.string.backup_drive_signin_expired_reconnect)
                            ?: "Google Drive sign-in expired. Please reconnect Google Drive.",
                )
            }
            val formBody =
                FormBody
                    .Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", refreshToken)
                    .add("client_id", clientId)
                    .build()

            executeTokenRequest(
                formBody = formBody,
                existingRefreshToken = refreshToken,
                nowEpochMs = nowEpochMs,
                eventPrefix = "drive_oauth_refresh",
            )
        }

    private fun executeTokenRequest(
        formBody: FormBody,
        existingRefreshToken: String?,
        nowEpochMs: Long,
        eventPrefix: String,
    ): DriveOAuthResult {
        val request =
            Request
                .Builder()
                .url(endpoints.tokenEndpoint)
                .header("Accept", "application/json")
                .post(formBody)
                .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    parseTokenFailure(response.code, rawBody, eventPrefix)
                } else {
                    parseTokenSuccess(rawBody, existingRefreshToken, nowEpochMs, eventPrefix)
                }
            }
        } catch (_: IOException) {
            logger.warn(event = "${eventPrefix}_network_unavailable")
            DriveOAuthResult.Failed(
                errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                message =
                    resources?.getString(R.string.backup_drive_signin_network_unavailable)
                        ?: "Network unavailable during Google Drive sign-in",
            )
        }
    }

    private fun parseTokenFailure(
        statusCode: Int,
        rawBody: String,
        eventPrefix: String,
    ): DriveOAuthResult.Failed {
        val errorType =
            DriveOAuthTokenTracker.classifyOAuthErrorPayload(
                httpStatus = statusCode,
                responseBody = rawBody,
            )
        logger.warn(
            event = "${eventPrefix}_failed",
            attributes = mapOf("statusCode" to statusCode.toString()),
        )
        val message =
            when (errorType) {
                DriveOAuthErrorType.INVALID_GRANT ->
                    resources?.getString(R.string.backup_drive_signin_revoked_reconnect)
                        ?: "Google Drive sign-in expired or was revoked. Tap Reconnect to sign in again."
                DriveOAuthErrorType.CLIENT_USER_MISMATCH ->
                    resources?.getString(R.string.backup_drive_signin_mismatch_reconnect)
                        ?: "Google Drive connection does not match this app. Tap Reconnect to sign in again."
                DriveOAuthErrorType.INSUFFICIENT_SCOPE ->
                    resources?.getString(R.string.backup_drive_signin_scope_reconnect)
                        ?: "Google Drive is missing folder permissions. Tap Reconnect to sign in again."
                DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                DriveOAuthErrorType.NONE,
                ->
                    resources?.getString(R.string.backup_drive_signin_failed)
                        ?: "Google Drive sign-in could not be completed. Please try again."
            }
        return DriveOAuthResult.Failed(errorType = errorType, message = message)
    }

    private fun parseTokenSuccess(
        rawBody: String,
        existingRefreshToken: String?,
        nowEpochMs: Long,
        eventPrefix: String,
    ): DriveOAuthResult {
        val parsed =
            runCatching {
                json.decodeFromString<GoogleTokenResponse>(rawBody)
            }.getOrNull()

        val accessToken = parsed?.accessToken
        if (accessToken.isNullOrBlank()) {
            logger.warn(event = "${eventPrefix}_missing_token")
            return DriveOAuthResult.Failed(
                errorType = DriveOAuthErrorType.INVALID_GRANT,
                message =
                    resources?.getString(R.string.backup_drive_signin_incomplete)
                        ?: "Google Drive sign-in did not finish. Please try connecting again.",
            )
        }

        val expiresAt =
            parsed.expiresInSeconds
                ?.takeIf { it > 0L }
                ?.let { nowEpochMs + it * 1000L }

        logger.info(event = "${eventPrefix}_succeeded")
        return DriveOAuthResult.Authorized(
            token =
                DriveOAuthToken(
                    accessToken = accessToken,
                    refreshToken = parsed.refreshToken?.takeIf { it.isNotBlank() } ?: existingRefreshToken,
                    expiresAtEpochMs = expiresAt,
                ),
        )
    }

    private fun generateUrlSafeRandom(byteLength: Int): String {
        val bytes = ByteArray(byteLength)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        const val DEFAULT_AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val DEFAULT_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val DEFAULT_REDIRECT_URI = "com.mysmsapp.privatesms:/oauth2redirect"
        private const val CODE_VERIFIER_BYTE_LENGTH = 32
        private const val STATE_BYTE_LENGTH = 16
        private val ALLOWED_SCOPES =
            setOf(
                DriveSyncScopeMode.DRIVE_FILE_VISIBLE.oauthScope,
                DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN.oauthScope,
            )

        fun computeS256CodeChallenge(codeVerifier: String): String {
            val digest =
                MessageDigest
                    .getInstance("SHA-256")
                    .digest(codeVerifier.toByteArray(StandardCharsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }
    }
}

object DriveOAuthClientFactory {
    fun create(
        logger: PrivacySafeLogger,
        redirectUri: String = PkceBrowserDriveOAuthClient.DEFAULT_REDIRECT_URI,
        resources: Resources? = null,
    ): DriveOAuthClient =
        PkceBrowserDriveOAuthClient(
            logger = logger,
            redirectUri = redirectUri,
            httpClient = StandardBackupTransportModule.provideDriveBackupHttpClient(),
            resources = resources,
        )
}
