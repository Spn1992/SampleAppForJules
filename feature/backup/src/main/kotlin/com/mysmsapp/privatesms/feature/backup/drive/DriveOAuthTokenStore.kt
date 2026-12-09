package com.mysmsapp.privatesms.feature.backup.drive

/**
 * Flavor-isolated storage for optional Google Drive OAuth access tokens.
 * - `standard` flavor: Keystore-backed Tink AEAD encrypted store (never plaintext SharedPreferences).
 * - `offline` flavor: No-op store that never stores or returns OAuth tokens.
 */
interface DriveOAuthTokenStore {
    fun getAccessToken(): String?
    fun saveAccessToken(token: String?)
    fun clear()
}

object NoOpDriveOAuthTokenStore : DriveOAuthTokenStore {
    override fun getAccessToken(): String? = null
    override fun saveAccessToken(token: String?) = Unit
    override fun clear() = Unit
}
