package com.mysmsapp.privatesms.feature.backup.drive

/**
 * Storage contract for optional Google Drive OAuth access tokens.
 *
 * - `standard` flavor: backed by an Android Keystore AES-256-GCM key (`setUserAuthenticationRequired(false)`)
 *   wrapping a Tink `Aead` keyset in `noBackupFilesDir` so unattended `WorkManager` mirroring succeeds
 *   without ever persisting plaintext OAuth tokens.
 * - `offline` flavor: strictly no-op, returning `null`.
 */
interface DriveOAuthTokenStore {
    fun getAccessToken(): String?
    fun saveAccessToken(accessToken: String?)
    fun clearAccessToken()
}
