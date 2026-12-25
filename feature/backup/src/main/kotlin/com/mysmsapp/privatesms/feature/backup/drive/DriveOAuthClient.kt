package com.mysmsapp.privatesms.feature.backup.drive

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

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
    fun toPending(createdAtEpochMs: Long): PendingDriveOAuthRequest =
        PendingDriveOAuthRequest(
            state = state,
            codeVerifier = codeVerifier,
            redirectUri = redirectUri,
            scopeMode = scopeMode,
            createdAtEpochMs = createdAtEpochMs,
        )

    override fun toString(): String = "DriveOAuthRequest(scopeMode=$scopeMode, REDACTED)"
}

data class PendingDriveOAuthRequest(
    val state: String,
    val codeVerifier: String,
    val redirectUri: String,
    val scopeMode: DriveSyncScopeMode,
    val createdAtEpochMs: Long,
) {
    fun isExpired(
        nowEpochMs: Long,
        ttlMs: Long = DEFAULT_TTL_MS,
    ): Boolean =
        nowEpochMs - createdAtEpochMs >= ttlMs ||
            nowEpochMs < createdAtEpochMs - CLOCK_SKEW_TOLERANCE_MS

    override fun toString(): String = "PendingDriveOAuthRequest(scopeMode=$scopeMode, createdAtEpochMs=$createdAtEpochMs, REDACTED)"

    companion object {
        const val DEFAULT_TTL_MS: Long = 10L * 60L * 1000L
        private const val CLOCK_SKEW_TOLERANCE_MS: Long = 60_000L
    }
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
        val isInvalidState: Boolean = false,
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
    ): DriveOAuthRedirectResult = parseRedirectUri(redirectUriString, expectedState, null)

    fun parseRedirectUri(
        redirectUriString: String,
        expectedState: String,
        resources: Resources?,
    ): DriveOAuthRedirectResult {
        val parsedUri =
            runCatching { URI(redirectUriString) }.getOrNull()
                ?: return DriveOAuthRedirectResult.Failed(
                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                    message =
                        resources?.getString(R.string.backup_drive_signin_invalid_link)
                            ?: "Google Drive sign-in link was invalid. Please try connecting again.",
                    isInvalidState = true,
                )
        val params = parseQueryParams(parsedUri.rawQuery)
        val state = params["state"]
        if (state.isNullOrBlank() || !constantTimeEquals(state, expectedState)) {
            return DriveOAuthRedirectResult.Failed(
                errorType = DriveOAuthErrorType.INVALID_GRANT,
                message =
                    resources?.getString(R.string.backup_drive_signin_unverified)
                        ?: "Google Drive sign-in could not be verified. Please try connecting again.",
                isInvalidState = true,
            )
        }
        val cancelledMessage =
            resources?.getString(R.string.backup_drive_signin_cancelled)
                ?: "Google Drive sign-in cancelled"
        val error = params["error"]
        if (!error.isNullOrBlank()) {
            if (error.equals("access_denied", ignoreCase = true)) {
                return DriveOAuthRedirectResult.Cancelled(cancelledMessage)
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
                        ?: resources?.getString(R.string.backup_drive_signin_failed)
                        ?: "Google Drive sign-in could not be completed. Please try again.",
            )
        }
        val code = params["code"]
        if (code.isNullOrBlank()) {
            return DriveOAuthRedirectResult.Cancelled(cancelledMessage)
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
        internal fun constantTimeEquals(
            actual: String,
            expected: String,
        ): Boolean =
            MessageDigest.isEqual(
                actual.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8),
            )

        internal fun parseQueryParams(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrBlank()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (pair in rawQuery.split('&')) {
                if (pair.isEmpty()) continue
                val eqIndex = pair.indexOf('=')
                val rawKey = if (eqIndex >= 0) pair.substring(0, eqIndex) else pair
                val rawValue = if (eqIndex >= 0) pair.substring(eqIndex + 1) else ""
                val key = URLDecoder.decode(rawKey, Charsets.UTF_8.name())
                val value = URLDecoder.decode(rawValue, Charsets.UTF_8.name())
                result[key] = value
            }
            return result
        }
    }
}

object NoOpDriveOAuthClient : DriveOAuthClient {
    override val isSupportedInFlavor: Boolean = false

    override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest =
        throw UnsupportedOperationException("Google Drive backup is not available in this offline version of the app.")

    override suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive backup is not available in this offline version of the app.",
        )

    override suspend fun refreshAccessToken(
        refreshToken: String,
        nowEpochMs: Long,
    ): DriveOAuthResult =
        DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            message = "Google Drive backup is not available in this offline version of the app.",
        )
}

object DriveOAuthRedirectBridge {
    private const val PREFS_NAME = "privatesms_drive_oauth_redirect"
    private const val KEY_PENDING_REDIRECT_URI = "pending_redirect_uri"
    private const val KEY_PENDING_REDIRECT_AT_MS = "pending_redirect_at_ms"

    private val lock = Any()
    private val _redirectUris = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val redirectUris: SharedFlow<String> = _redirectUris.asSharedFlow()

    @Volatile
    private var inMemoryPendingRedirectUri: String? = null

    @Volatile
    private var redirectGeneration: Long = 0L

    @Volatile
    private var pendingPersistenceJob: Job? = null

    @Volatile
    internal var persistenceDispatcher: CoroutineDispatcher = Dispatchers.IO

    private val persistenceScope = CoroutineScope(SupervisorJob())

    fun deliverRedirect(
        uriString: String,
        context: Context? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
        ioDispatcher: CoroutineDispatcher = persistenceDispatcher,
    ) {
        if (uriString.isBlank()) return
        val appContext = context?.applicationContext
        val generation =
            synchronized(lock) {
                pendingPersistenceJob?.cancel()
                pendingPersistenceJob = null
                inMemoryPendingRedirectUri = uriString
                ++redirectGeneration
            }
        _redirectUris.tryEmit(uriString)
        if (appContext != null) {
            val job =
                persistenceScope.launch(ioDispatcher) {
                    persistRedirectIfCurrent(
                        appContext = appContext,
                        uriString = uriString,
                        nowEpochMs = nowEpochMs,
                        generation = generation,
                    )
                }
            synchronized(lock) {
                if (redirectGeneration == generation) {
                    pendingPersistenceJob = job
                } else {
                    job.cancel()
                }
            }
        }
    }

    fun hasPendingRedirect(context: Context? = null): Boolean {
        if (!inMemoryPendingRedirectUri.isNullOrBlank()) return true
        val prefs = resolvePrefs(context)
        return synchronized(lock) {
            if (!inMemoryPendingRedirectUri.isNullOrBlank()) return true
            val persisted = prefs?.getString(KEY_PENDING_REDIRECT_URI, null)
            !persisted.isNullOrBlank()
        }
    }

    fun consumePendingRedirect(context: Context? = null): String? {
        val prefs = resolvePrefs(context)
        return synchronized(lock) {
            ++redirectGeneration
            pendingPersistenceJob?.cancel()
            pendingPersistenceJob = null
            val uri =
                inMemoryPendingRedirectUri
                    ?: prefs?.getString(KEY_PENDING_REDIRECT_URI, null)
            inMemoryPendingRedirectUri = null
            if (prefs != null &&
                (prefs.contains(KEY_PENDING_REDIRECT_URI) || prefs.contains(KEY_PENDING_REDIRECT_AT_MS))
            ) {
                prefs.edit {
                    remove(KEY_PENDING_REDIRECT_URI)
                    remove(KEY_PENDING_REDIRECT_AT_MS)
                }
            }
            uri?.takeIf { it.isNotBlank() }
        }
    }

    fun clearPendingRedirect(context: Context? = null) {
        consumePendingRedirect(context)
    }

    private fun persistRedirectIfCurrent(
        appContext: Context,
        uriString: String,
        nowEpochMs: Long,
        generation: Long,
    ) {
        if (redirectGeneration != generation) return
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(lock) {
            if (redirectGeneration != generation) return
            prefs.edit {
                putString(KEY_PENDING_REDIRECT_URI, uriString)
                putLong(KEY_PENDING_REDIRECT_AT_MS, nowEpochMs)
            }
        }
    }

    private fun resolvePrefs(context: Context?): SharedPreferences? =
        context
            ?.applicationContext
            ?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    internal fun clearInMemoryForTest(awaitPendingPersistence: Boolean = true) {
        if (awaitPendingPersistence) {
            val job = synchronized(lock) { pendingPersistenceJob }
            if (job != null) {
                runBlocking { job.join() }
            }
        }
        synchronized(lock) {
            inMemoryPendingRedirectUri = null
        }
    }
}
