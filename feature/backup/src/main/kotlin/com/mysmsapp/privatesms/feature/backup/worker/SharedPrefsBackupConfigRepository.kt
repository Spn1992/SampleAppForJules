package com.mysmsapp.privatesms.feature.backup.worker

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.BackupPassphraseSession
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthTokenStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class SharedPrefsBackupConfigRepository(
    private val context: Context,
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    private val passphraseSession: BackupPassphraseSession = BackupPassphraseSession(),
    private val driveOAuthTokenStore: DriveOAuthTokenStore = NoOpDriveOAuthTokenStore,
    private val payloadProvider: BackupPayloadProvider = BackupPayloadProvider { now ->
        BackupPayload(createdAtEpochMs = now, messages = emptyList())
    },
) : BackupConfigRepository {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val secretLock = Any()

    init {
        purgeLegacyPlaintextSecrets()
    }

    /**
     * Deletes any legacy plaintext passphrase, recovery key, or OAuth token entries written by
     * older builds so zero secrets remain in SharedPreferences.
     */
    fun purgeLegacyPlaintextSecrets() {
        val hasLegacyKeys = prefs.contains(LEGACY_KEY_DEFAULT_PASSPHRASE) ||
            prefs.contains(LEGACY_KEY_RECOVERY_KEY) ||
            prefs.contains(LEGACY_KEY_OAUTH_ACCESS_TOKEN)
        if (hasLegacyKeys) {
            prefs.edit()
                .remove(LEGACY_KEY_DEFAULT_PASSPHRASE)
                .remove(LEGACY_KEY_RECOVERY_KEY)
                .remove(LEGACY_KEY_OAUTH_ACCESS_TOKEN)
                .apply()
        }
    }

    override fun getSafFolderConfig(): SafFolderConfig? {
        val raw = prefs.getString(KEY_SAF_CONFIG, null) ?: return null
        return runCatching { json.decodeFromString<SafFolderConfig>(raw) }.getOrNull()
    }

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        prefs.edit().apply {
            if (config == null) remove(KEY_SAF_CONFIG)
            else putString(KEY_SAF_CONFIG, json.encodeToString(config))
        }.apply()
    }

    override fun getDriveSyncStatus(): DriveSyncStatus {
        val raw = prefs.getString(KEY_DRIVE_STATUS, null) ?: return DriveSyncStatus()
        return runCatching { json.decodeFromString<DriveSyncStatus>(raw) }.getOrDefault(DriveSyncStatus())
    }

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        prefs.edit().putString(KEY_DRIVE_STATUS, json.encodeToString(status)).apply()
    }

    override fun getScheduleConfig(): BackupScheduleConfig {
        val raw = prefs.getString(KEY_SCHEDULE_CONFIG, null) ?: return BackupScheduleConfig()
        return runCatching { json.decodeFromString<BackupScheduleConfig>(raw) }.getOrDefault(BackupScheduleConfig())
    }

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        prefs.edit().putString(KEY_SCHEDULE_CONFIG, json.encodeToString(config)).apply()
    }

    override fun getPassphraseChars(): CharArray? = passphraseSession.copyPassphraseChars()

    override fun getPrintableRecoveryKey(): String? = passphraseSession.copyRecoveryKeyString()

    override fun getDriveAccessToken(): String? = driveOAuthTokenStore.getAccessToken()

    override fun updateDriveAccessToken(token: String?) {
        driveOAuthTokenStore.saveAccessToken(token)
    }

    override fun isUnmeteredWifiConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    override fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        payloadProvider.collectPayload(nowEpochMs)

    companion object {
        const val PREFS_NAME = "privatesms_backup_prefs"
        private const val KEY_SAF_CONFIG = "saf_folder_config"
        private const val KEY_DRIVE_STATUS = "drive_sync_status"
        private const val KEY_SCHEDULE_CONFIG = "backup_schedule_config"
        internal const val LEGACY_KEY_DEFAULT_PASSPHRASE = "backup_passphrase_slot"
        internal const val LEGACY_KEY_RECOVERY_KEY = "printable_recovery_key"
        internal const val LEGACY_KEY_OAUTH_ACCESS_TOKEN = "drive_oauth_token"
    }
}
