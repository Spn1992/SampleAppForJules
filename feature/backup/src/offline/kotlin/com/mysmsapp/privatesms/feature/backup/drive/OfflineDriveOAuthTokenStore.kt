package com.mysmsapp.privatesms.feature.backup.drive

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-flavor OAuth token store: strictly no-op, never persists or returns OAuth tokens.
 */
@Singleton
class OfflineDriveOAuthTokenStore @Inject constructor() : DriveOAuthTokenStore {
    override fun getAccessToken(): String? = null
    override fun saveAccessToken(token: String?) = Unit
    override fun clear() = Unit
}
