package com.mysmsapp.privatesms.feature.backup.drive

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationClient
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class PlayServicesDriveOAuthAuthenticator(
    private val authorizationClient: AuthorizationClient,
) : DriveOAuthAuthenticator {
    constructor(context: Context) : this(Identity.getAuthorizationClient(context))

    override val isSupportedInFlavor: Boolean = true

    override suspend fun authorize(scopeMode: DriveSyncScopeMode): DriveOAuthResult {
        val allowedScopes =
            setOf(
                DriveSyncScopeMode.DRIVE_FILE_VISIBLE.oauthScope,
                DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN.oauthScope,
            )
        require(scopeMode.oauthScope in allowedScopes) {
            "Disallowed Google Drive scope requested: ${scopeMode.oauthScope}"
        }

        val request =
            AuthorizationRequest
                .builder()
                .setRequestedScopes(listOf(Scope(scopeMode.oauthScope)))
                .build()

        return suspendCancellableCoroutine { continuation ->
            authorizationClient
                .authorize(request)
                .addOnSuccessListener { result ->
                    if (!continuation.isActive) return@addOnSuccessListener
                    val pendingIntent = result.pendingIntent
                    val accessToken = result.accessToken
                    val outcome =
                        when {
                            result.hasResolution() && pendingIntent != null ->
                                DriveOAuthResult.ResolutionRequired(pendingIntent.intentSender)
                            !accessToken.isNullOrBlank() ->
                                DriveOAuthResult.Authorized(accessToken)
                            else ->
                                DriveOAuthResult.Failed(
                                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                                    message = "Google Drive authorization did not return an access token",
                                )
                        }
                    continuation.resume(outcome)
                }.addOnFailureListener { error ->
                    if (!continuation.isActive) return@addOnFailureListener
                    continuation.resume(mapException(error))
                }
        }
    }

    override suspend fun handleResolutionResult(
        resultCode: Int,
        data: Intent?,
    ): DriveOAuthResult {
        if (resultCode != Activity.RESULT_OK || data == null) {
            return DriveOAuthResult.Cancelled("Google Drive sign-in cancelled")
        }
        return try {
            val result = authorizationClient.getAuthorizationResultFromIntent(data)
            val accessToken = result.accessToken
            if (!accessToken.isNullOrBlank()) {
                DriveOAuthResult.Authorized(accessToken)
            } else {
                DriveOAuthResult.Failed(
                    errorType = DriveOAuthErrorType.INVALID_GRANT,
                    message = "Google Drive authorization did not return an access token",
                )
            }
        } catch (error: Exception) {
            mapException(error)
        }
    }

    private fun mapException(error: Exception): DriveOAuthResult {
        if (error is ApiException) {
            return when (error.statusCode) {
                CommonStatusCodes.CANCELED -> DriveOAuthResult.Cancelled("Google Drive sign-in cancelled")
                CommonStatusCodes.NETWORK_ERROR ->
                    DriveOAuthResult.Failed(
                        errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                        message = "Network unavailable during Google Drive sign-in",
                    )
                CommonStatusCodes.DEVELOPER_ERROR ->
                    DriveOAuthResult.Failed(
                        errorType = DriveOAuthErrorType.CLIENT_USER_MISMATCH,
                        message = "Google Drive OAuth client configuration mismatch",
                    )
                else ->
                    DriveOAuthResult.Failed(
                        errorType = DriveOAuthErrorType.INVALID_GRANT,
                        message = "Google Drive sign-in failed (status ${error.statusCode})",
                    )
            }
        }
        return DriveOAuthResult.Failed(
            errorType = DriveOAuthErrorType.INVALID_GRANT,
            message = error.message ?: "Google Drive sign-in failed",
        )
    }
}

object DriveOAuthAuthenticatorFactory {
    fun create(context: Context): DriveOAuthAuthenticator = PlayServicesDriveOAuthAuthenticator(context)
}
