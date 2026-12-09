package com.mysmsapp.privatesms.feature.backup.drive

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-flavor no-op implementation of [DriveOAuthTokenStore].
 * Zero OAuth token storage or network credentials exist in the offline flavor.
 */
@Singleton
class OfflineDriveOAuthTokenStore @Inject constructor() : DriveOAuthTokenStore {
    override fun getAccessToken(): String? = null
    override fun saveAccessToken(accessToken: String?) = Unit
    override fun clearAccessToken() = Unit
}
