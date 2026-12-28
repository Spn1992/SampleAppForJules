package com.mysmsapp.privatesms.feature.backup.worker

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Telephony
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.BackupCredentialStore
import com.mysmsapp.privatesms.core.security.BackupCredentialsSnapshot
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DriveOAuthTokenSnapshot
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.PendingDriveOAuthRequestSnapshot
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import com.mysmsapp.privatesms.feature.backup.ui.sanitizeBackupErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

fun interface BackupChangeWatermarkProvider {
    suspend fun computeWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String?
}

@Suppress("LongParameterList")
class SharedPrefsBackupConfigRepository(
    private val context: Context,
    prefs: SharedPreferences? = null,
    private val credentialStore: BackupCredentialStore = KeystoreBackupCredentialStore(context),
    private val payloadProvider: BackupPayloadProvider =
        BackupPayloadProvider { now ->
            BackupPayload(createdAtEpochMs = now, messages = emptyList())
        },
    private val streamingSourceProvider: StreamingBackupSourceProvider? = payloadProvider as? StreamingBackupSourceProvider,
    private val directBootTriggerIndexStore: DirectBootTriggerIndexStore? = null,
    registerErasureHook: Boolean = true,
    private val watermarkProvider: BackupChangeWatermarkProvider? = null,
) : BackupConfigRepository {
    private val resolvedPrefs: SharedPreferences by lazy {
        prefs ?: context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private val migrationLock = Any()
    private val legacySecretsMigrated = AtomicBoolean(false)
    private val secretGenerationLock = Any()
    private val historyLock = Any()
    private val erasureListener: () -> Unit = {
        clearAll()
        directBootTriggerIndexStore?.clear()
    }

    init {
        if (registerErasureHook) {
            DatabaseDataErasureNotifier.registerListener(erasureListener)
        }
    }

    fun unregisterErasureHook() {
        DatabaseDataErasureNotifier.unregisterListener(erasureListener)
    }

    override fun clearAll() {
        val configuredTreeUri = getSafFolderConfig()?.treeUri
        synchronized(migrationLock) {
            resolvedPrefs.edit { clear() }
            legacySecretsMigrated.set(false)
        }
        SafBackupFolderManager.releasePersistedTreeUriPermissions(
            contentResolver = context.contentResolver,
            configuredTreeUri = configuredTreeUri,
        )
        credentialStore.clearAll()
        DriveOAuthRedirectBridge.clearPendingRedirect(context)
        BackupDataErasureCleanup.cancelScheduledBackupWork(context)
    }

    override fun getSafFolderConfig(): SafFolderConfig? {
        val raw = resolvedPrefs.getString(KEY_SAF_CONFIG, null) ?: return null
        return runCatching { json.decodeFromString<SafFolderConfig>(raw) }.getOrNull()
    }

    override fun updateSafFolderConfig(config: SafFolderConfig?) {
        resolvedPrefs.edit {
            if (config == null) {
                remove(KEY_SAF_CONFIG)
            } else {
                putString(KEY_SAF_CONFIG, json.encodeToString(config))
            }
        }
    }

    override fun getDriveSyncStatus(): DriveSyncStatus {
        val raw = resolvedPrefs.getString(KEY_DRIVE_STATUS, null) ?: return DriveSyncStatus()
        return runCatching { json.decodeFromString<DriveSyncStatus>(raw) }.getOrDefault(DriveSyncStatus())
    }

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        resolvedPrefs.edit { putString(KEY_DRIVE_STATUS, json.encodeToString(status)) }
    }

    override fun getScheduleConfig(): BackupScheduleConfig {
        val raw = resolvedPrefs.getString(KEY_SCHEDULE_CONFIG, null) ?: return BackupScheduleConfig()
        return runCatching { json.decodeFromString<BackupScheduleConfig>(raw) }.getOrDefault(BackupScheduleConfig())
    }

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        resolvedPrefs.edit { putString(KEY_SCHEDULE_CONFIG, json.encodeToString(config)) }
    }

    override fun getContentSelection(): BackupContentSelection {
        val raw = resolvedPrefs.getString(KEY_CONTENT_SELECTION, null) ?: return BackupContentSelection()
        return runCatching { json.decodeFromString<BackupContentSelection>(raw) }
            .getOrDefault(BackupContentSelection())
    }

    override fun updateContentSelection(selection: BackupContentSelection) {
        resolvedPrefs.edit { putString(KEY_CONTENT_SELECTION, json.encodeToString(selection)) }
    }

    override fun getBackupRunHistory(): List<BackupRunHistoryEntry> =
        synchronized(historyLock) {
            val raw = resolvedPrefs.getString(KEY_BACKUP_RUN_HISTORY, null) ?: return emptyList()
            runCatching { json.decodeFromString<List<BackupRunHistoryEntry>>(raw) }
                .getOrDefault(emptyList())
                .take(MAX_BACKUP_RUN_HISTORY_ENTRIES)
        }

    override fun appendBackupRunHistoryEntry(entry: BackupRunHistoryEntry) {
        synchronized(historyLock) {
            val sanitizedEntry =
                entry.copy(
                    archiveFileName = entry.archiveFileName?.substringAfterLast('/')?.takeIf { it.isNotBlank() },
                    failureCategory =
                        entry.failureCategory?.let { raw ->
                            sanitizeBackupErrorMessage(
                                raw = raw,
                                fallback = BackupOrchestrator.FAILURE_CATEGORY_UNEXPECTED,
                            )
                        },
                )
            val existing = getBackupRunHistory()
            val updated =
                (listOf(sanitizedEntry) + existing)
                    .sortedByDescending { it.timestampEpochMs }
                    .take(MAX_BACKUP_RUN_HISTORY_ENTRIES)
            resolvedPrefs.edit { putString(KEY_BACKUP_RUN_HISTORY, json.encodeToString(updated)) }
        }
    }

    override fun getLastBackupWatermark(): String? = resolvedPrefs.getString(KEY_LAST_BACKUP_WATERMARK, null)?.takeIf { it.isNotBlank() }

    override fun updateLastBackupWatermark(watermark: String?) {
        resolvedPrefs.edit {
            if (watermark.isNullOrBlank()) {
                remove(KEY_LAST_BACKUP_WATERMARK)
            } else {
                putString(KEY_LAST_BACKUP_WATERMARK, watermark)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun computePreExportChangeWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String? {
        if (watermarkProvider != null) {
            return try {
                watermarkProvider.computeWatermark(nowEpochMs, contentSelection)?.takeIf { it.isNotBlank() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }
        return try {
            computeDefaultPreExportWatermark(nowEpochMs, contentSelection)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun computeDefaultPreExportWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("selection:".toByteArray(Charsets.UTF_8))
        digest.update(json.encodeToString(contentSelection).toByteArray(Charsets.UTF_8))

        val useTelephonyCursor = payloadProvider is DeviceBackupPayloadProvider
        if (useTelephonyCursor) {
            val smsSummary =
                queryTelephonyMetadata(Telephony.Sms.CONTENT_URI, Telephony.Sms._ID, Telephony.Sms.DATE)
                    ?: return null
            val mmsSummary =
                queryTelephonyMetadata(Telephony.Mms.CONTENT_URI, Telephony.Mms._ID, Telephony.Mms.DATE)
                    ?: return null
            digest.update("|sms:$smsSummary|mms:$mmsSummary".toByteArray(Charsets.UTF_8))
        }

        openStreamingBackupSource(nowEpochMs).use { dataSource ->
            val allowedSettings = BackupSettingsAllowlist.filterAllowed(dataSource.loadSettings())
            digest.update("|settings:".toByteArray(Charsets.UTF_8))
            for ((key, value) in allowedSettings.toSortedMap()) {
                digest.update("$key=$value;".toByteArray(Charsets.UTF_8))
            }
            if (!useTelephonyCursor) {
                appendStreamingMessageSummary(digest, dataSource)
            }
            appendRoomMetadataSummary(digest, dataSource)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryTelephonyMetadata(
        uri: android.net.Uri,
        idColumn: String,
        dateColumn: String,
    ): String? {
        val hasReadSms =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
                PackageManager.PERMISSION_GRANTED
        if (!hasReadSms) return null
        val cursor = context.contentResolver.query(uri, arrayOf(idColumn, dateColumn), null, null, null) ?: return null
        cursor.use {
            var count = 0
            var maxId = 0L
            var maxDate = 0L
            val idIdx = it.getColumnIndex(idColumn)
            val dateIdx = it.getColumnIndex(dateColumn)
            while (it.moveToNext()) {
                count++
                if (idIdx >= 0) maxId = maxOf(maxId, it.getLong(idIdx))
                if (dateIdx >= 0) maxDate = maxOf(maxDate, it.getLong(dateIdx))
            }
            return "$count:$maxId:$maxDate"
        }
    }

    private suspend fun appendStreamingMessageSummary(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
    ) {
        var smsCount = 0
        var smsMaxId = 0L
        var smsMaxDate = 0L
        dataSource.smsMessages().collect { msg ->
            smsCount++
            smsMaxId = maxOf(smsMaxId, msg.providerMessageId ?: 0L)
            smsMaxDate = maxOf(smsMaxDate, msg.timestampEpochMs)
        }
        var mmsCount = 0
        var mmsMaxId = 0L
        var mmsMaxDate = 0L
        dataSource.mmsMessages().collect { msg ->
            mmsCount++
            mmsMaxId = maxOf(mmsMaxId, msg.providerMessageId ?: 0L)
            mmsMaxDate = maxOf(mmsMaxDate, msg.timestampEpochMs)
        }
        digest.update("|sms:$smsCount:$smsMaxId:$smsMaxDate|mms:$mmsCount:$mmsMaxId:$mmsMaxDate".toByteArray(Charsets.UTF_8))
    }

    private suspend fun appendRoomMetadataSummary(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
    ) {
        var ruleCount = 0
        dataSource.senderRules().collect { ruleCount++ }
        var reminderCount = 0
        var reminderMaxTs = 0L
        dataSource.reminders().collect { r ->
            reminderCount++
            reminderMaxTs = maxOf(reminderMaxTs, r.dueEpochMs)
        }
        var financeCount = 0
        var financeMaxTs = 0L
        dataSource.financeTransactions().collect { tx ->
            financeCount++
            financeMaxTs = maxOf(financeMaxTs, tx.timestampEpochMs)
        }
        var triageCount = 0
        var triageMaxTs = 0L
        dataSource.threadTriageStates().collect { t ->
            triageCount++
            triageMaxTs = maxOf(triageMaxTs, t.updatedAtMillis)
        }
        var customCount = 0
        var customMaxTs = 0L
        dataSource.threadCustomizations().collect { c ->
            customCount++
            customMaxTs = maxOf(customMaxTs, c.updatedAtEpochMillis)
        }
        digest.update(
            "|room:$ruleCount:$reminderCount:$reminderMaxTs:$financeCount:$financeMaxTs:$triageCount:$triageMaxTs:$customCount:$customMaxTs"
                .toByteArray(Charsets.UTF_8),
        )
    }

    override fun getPassphraseChars(): CharArray {
        migrateLegacySecretsIfNeeded()
        credentialStore.getPassphraseChars()?.let { return it }
        return synchronized(secretGenerationLock) {
            credentialStore.getPassphraseChars()?.let { return it }
            val generated = RecoveryKey.generate().printableCode.toCharArray()
            credentialStore.setPassphraseChars(generated)
            generated
        }
    }

    override fun updatePassphraseChars(passphrase: CharArray) {
        migrateLegacySecretsIfNeeded()
        credentialStore.setPassphraseChars(passphrase)
    }

    override fun getPrintableRecoveryKey(): String {
        migrateLegacySecretsIfNeeded()
        credentialStore.getPrintableRecoveryKey()?.let { return it }
        return synchronized(secretGenerationLock) {
            credentialStore.getPrintableRecoveryKey()?.let { return it }
            val generated = RecoveryKey.generate().printableCode
            credentialStore.setPrintableRecoveryKey(generated)
            generated
        }
    }

    override fun getDriveAccessToken(): String? {
        migrateLegacySecretsIfNeeded()
        return credentialStore.getDriveAccessToken()
    }

    override fun updateDriveAccessToken(token: String?) {
        migrateLegacySecretsIfNeeded()
        credentialStore.setDriveAccessToken(token)
    }

    override fun getDriveRefreshToken(): String? {
        migrateLegacySecretsIfNeeded()
        return credentialStore.getDriveOAuthTokens().refreshToken
    }

    override fun getDriveAccessTokenExpiresAtEpochMs(): Long? {
        migrateLegacySecretsIfNeeded()
        return credentialStore.getDriveOAuthTokens().expiresAtEpochMs
    }

    override fun getDriveOAuthTokens(): DriveOAuthTokenSnapshot {
        migrateLegacySecretsIfNeeded()
        return credentialStore.getDriveOAuthTokens()
    }

    override fun updateDriveOAuthTokens(
        accessToken: String?,
        refreshToken: String?,
        expiresAtEpochMs: Long?,
    ) {
        migrateLegacySecretsIfNeeded()
        credentialStore.setDriveOAuthTokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtEpochMs = expiresAtEpochMs,
        )
    }

    override fun getPendingDriveOAuthRequest(): PendingDriveOAuthRequest? {
        migrateLegacySecretsIfNeeded()
        val snapshot = credentialStore.getPendingDriveOAuthRequest() ?: return null
        val scopeMode =
            DriveSyncScopeMode.entries.firstOrNull { it.name == snapshot.scopeModeName }
                ?: return null
        return PendingDriveOAuthRequest(
            state = snapshot.state,
            codeVerifier = snapshot.codeVerifier,
            redirectUri = snapshot.redirectUri,
            scopeMode = scopeMode,
            createdAtEpochMs = snapshot.createdAtEpochMs,
        )
    }

    override fun setPendingDriveOAuthRequest(request: PendingDriveOAuthRequest?) {
        migrateLegacySecretsIfNeeded()
        credentialStore.setPendingDriveOAuthRequest(
            request?.let {
                PendingDriveOAuthRequestSnapshot(
                    state = it.state,
                    codeVerifier = it.codeVerifier,
                    redirectUri = it.redirectUri,
                    scopeModeName = it.scopeMode.name,
                    createdAtEpochMs = it.createdAtEpochMs,
                )
            },
        )
    }

    override fun consumePendingDriveOAuthRedirectUri(): String? = DriveOAuthRedirectBridge.consumePendingRedirect(context)

    override fun consumeCredentialRecoveryNotice(): Boolean = credentialStore.consumeCredentialRecoverySignal()

    private fun migrateLegacySecretsIfNeeded() {
        if (legacySecretsMigrated.get()) {
            return
        }
        synchronized(migrationLock) {
            if (legacySecretsMigrated.get()) {
                return
            }
            val hasLegacyPassphrase = resolvedPrefs.contains(KEY_DEFAULT_PASSPHRASE)
            val hasLegacyRecoveryKey = resolvedPrefs.contains(KEY_RECOVERY_KEY)
            val hasLegacyOAuthToken = resolvedPrefs.contains(KEY_OAUTH_ACCESS_TOKEN)
            if (!hasLegacyPassphrase && !hasLegacyRecoveryKey && !hasLegacyOAuthToken) {
                legacySecretsMigrated.set(true)
                return
            }

            val snapshot =
                BackupCredentialsSnapshot(
                    passphrase = resolvedPrefs.getString(KEY_DEFAULT_PASSPHRASE, null),
                    printableRecoveryKey = resolvedPrefs.getString(KEY_RECOVERY_KEY, null),
                    driveAccessToken = resolvedPrefs.getString(KEY_OAUTH_ACCESS_TOKEN, null),
                )
            credentialStore.migrateIfAbsent(snapshot)
            resolvedPrefs.edit(commit = true) {
                remove(KEY_DEFAULT_PASSPHRASE)
                remove(KEY_RECOVERY_KEY)
                remove(KEY_OAUTH_ACCESS_TOKEN)
            }
            legacySecretsMigrated.set(true)
        }
    }

    override fun isUnmeteredWifiConnected(): Boolean {
        val cm =
            context.getSystemService(ConnectivityManager::class.java)
                ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    override fun isNetworkAvailable(): Boolean {
        val cm =
            context.getSystemService(ConnectivityManager::class.java)
                ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload = payloadProvider.collectPayload(nowEpochMs)

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
        streamingSourceProvider?.openStreamingSource(nowEpochMs)
            ?: StreamingBackupDataSource.fromPayload(collectCurrentPayload(nowEpochMs))

    companion object {
        const val PREFS_NAME = "privatesms_backup_prefs"
        internal const val KEY_SAF_CONFIG = "saf_folder_config"
        private const val KEY_DRIVE_STATUS = "drive_sync_status"
        internal const val KEY_SCHEDULE_CONFIG = "backup_schedule_config"
        private const val KEY_CONTENT_SELECTION = "backup_content_selection"
        internal const val KEY_BACKUP_RUN_HISTORY = "backup_run_history"
        internal const val KEY_LAST_BACKUP_WATERMARK = "last_backup_watermark"
        const val MAX_BACKUP_RUN_HISTORY_ENTRIES = 20
        const val KEY_DEFAULT_PASSPHRASE = "backup_passphrase_slot"
        const val KEY_RECOVERY_KEY = "printable_recovery_key"
        const val KEY_OAUTH_ACCESS_TOKEN = "drive_oauth_token"

        private val schedulePrefsJson =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        internal fun persistRetentionPolicy(
            context: Context,
            mode: BackupRetentionMode,
            value: Int,
        ) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current =
                prefs
                    .getString(KEY_SCHEDULE_CONFIG, null)
                    ?.let { raw -> runCatching { schedulePrefsJson.decodeFromString<BackupScheduleConfig>(raw) }.getOrNull() }
                    ?: BackupScheduleConfig()
            val updated =
                when (mode) {
                    BackupRetentionMode.COUNT ->
                        current.copy(
                            retentionMode = BackupRetentionMode.COUNT,
                            keepLastN = value.coerceAtLeast(BackupRetentionPolicy.MIN_RETAINED_ARCHIVES),
                        )
                    BackupRetentionMode.DAYS ->
                        current.copy(
                            retentionMode = BackupRetentionMode.DAYS,
                            maxAgeDays = value.coerceAtLeast(1),
                        )
                }
            prefs.edit(commit = true) {
                putString(KEY_SCHEDULE_CONFIG, schedulePrefsJson.encodeToString(updated))
            }
        }

        internal fun persistSkipScheduledIfUnchanged(
            context: Context,
            skipUnchanged: Boolean,
        ) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current =
                prefs
                    .getString(KEY_SCHEDULE_CONFIG, null)
                    ?.let { raw -> runCatching { schedulePrefsJson.decodeFromString<BackupScheduleConfig>(raw) }.getOrNull() }
                    ?: BackupScheduleConfig()
            val updated = current.copy(skipScheduledIfUnchanged = skipUnchanged)
            prefs.edit(commit = true) {
                putString(KEY_SCHEDULE_CONFIG, schedulePrefsJson.encodeToString(updated))
            }
        }
    }
}
