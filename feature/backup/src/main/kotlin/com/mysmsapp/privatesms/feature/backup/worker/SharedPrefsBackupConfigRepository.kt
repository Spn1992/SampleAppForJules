package com.mysmsapp.privatesms.feature.backup.worker

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.BackupPayload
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
import com.mysmsapp.privatesms.feature.backup.MmsMessageBackupSource
import com.mysmsapp.privatesms.feature.backup.PassbookRefundLinkBackupDataSource
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsBackupSource
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.PendingDriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.SharedPrefsVerifiedDriveArchiveBlobIndex
import com.mysmsapp.privatesms.feature.backup.drive.VerifiedDriveArchiveBlobIndex
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import com.mysmsapp.privatesms.feature.backup.ui.sanitizeBackupErrorMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.InputStream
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
    private val verifiedArchiveBlobIndex: VerifiedDriveArchiveBlobIndex =
        SharedPrefsVerifiedDriveArchiveBlobIndex(
            prefsProvider = { resolvedPrefs },
            prefsKey = KEY_VERIFIED_DRIVE_ARCHIVE_BLOB_INDEX,
            json = json,
        )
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
        verifiedArchiveBlobIndex.clear()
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
        val previousTreeUri = getSafFolderConfig()?.treeUri
        val treeUriChangedOrRemoved =
            config == null || (previousTreeUri != null && previousTreeUri != config.treeUri)
        resolvedPrefs.edit {
            if (config == null) {
                remove(KEY_SAF_CONFIG)
            } else {
                putString(KEY_SAF_CONFIG, json.encodeToString(config))
            }
            if (treeUriChangedOrRemoved) {
                remove(KEY_LAST_BACKUP_WATERMARK)
            }
        }
    }

    override fun getDriveSyncStatus(): DriveSyncStatus {
        val raw = resolvedPrefs.getString(KEY_DRIVE_STATUS, null) ?: return DriveSyncStatus()
        return runCatching { json.decodeFromString<DriveSyncStatus>(raw) }.getOrDefault(DriveSyncStatus())
    }

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        val previousStatus =
            resolvedPrefs.getString(KEY_DRIVE_STATUS, null)?.let { raw ->
                runCatching { json.decodeFromString<DriveSyncStatus>(raw) }.getOrNull()
            }
        val scopeModeChanged = previousStatus != null && previousStatus.scopeMode != status.scopeMode
        resolvedPrefs.edit {
            putString(KEY_DRIVE_STATUS, json.encodeToString(status))
            if (scopeModeChanged) {
                remove(KEY_LAST_DRIVE_BACKUP_WATERMARK)
            }
        }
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

    override fun getLastSafBackupWatermark(): String? = getLastBackupWatermark()

    override fun updateLastSafBackupWatermark(watermark: String?) {
        updateLastBackupWatermark(watermark)
    }

    override fun getLastDriveBackupWatermark(): String? =
        resolvedPrefs.getString(KEY_LAST_DRIVE_BACKUP_WATERMARK, null)?.takeIf { it.isNotBlank() }

    override fun updateLastDriveBackupWatermark(watermark: String?) {
        resolvedPrefs.edit {
            if (watermark.isNullOrBlank()) {
                remove(KEY_LAST_DRIVE_BACKUP_WATERMARK)
            } else {
                putString(KEY_LAST_DRIVE_BACKUP_WATERMARK, watermark)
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
            openStreamingBackupSource(nowEpochMs).use { dataSource ->
                computeDefaultPreExportWatermark(dataSource, nowEpochMs, contentSelection)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun computeChangeWatermark(
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
        dataSource: StreamingBackupDataSource,
    ): String? {
        if (watermarkProvider != null) {
            return computePreExportChangeWatermark(nowEpochMs, contentSelection)
        }
        return try {
            computeDefaultPreExportWatermark(dataSource, nowEpochMs, contentSelection)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun computeDefaultPreExportWatermark(
        dataSource: StreamingBackupDataSource,
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String? {
        if (dataSource is StreamingDeviceBackupDataSource) {
            return dataSource.computeLightweightChangeWatermark(contentSelection)
        }
        return dataSource.computeLightweightChangeWatermark(contentSelection)
            ?: StreamingBackupWatermarkHasher.compute(
                dataSource = dataSource,
                json = json,
                nowEpochMs = nowEpochMs,
                contentSelection = contentSelection,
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

    override fun getVerifiedDriveArchiveBlobIndex(): VerifiedDriveArchiveBlobIndex = verifiedArchiveBlobIndex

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
        internal const val KEY_LAST_DRIVE_BACKUP_WATERMARK = "last_drive_backup_watermark"
        internal const val KEY_VERIFIED_DRIVE_ARCHIVE_BLOB_INDEX = "verified_drive_archive_blob_index"
        const val MAX_BACKUP_RUN_HISTORY_ENTRIES = 20
        const val KEY_DEFAULT_PASSPHRASE = "backup_passphrase_slot"
        const val KEY_RECOVERY_KEY = "printable_recovery_key"
        const val KEY_OAUTH_ACCESS_TOKEN = "drive_oauth_token"
    }
}

internal data class PassbookReceiptAttachmentWatermarkMetadata(
    val attachmentId: String,
    val transactionId: String,
    val displayName: String,
    val mimeType: String,
    val plaintextByteSize: Long,
    val sha256Hex: String,
    val imageWidth: Int?,
    val imageHeight: Int?,
    val pageCount: Int?,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
)

internal interface PassbookReceiptMetadataWatermarkSource {
    fun passbookReceiptAttachmentMetadata(): Flow<PassbookReceiptAttachmentWatermarkMetadata>
}

internal object StreamingBackupWatermarkHasher {
    private const val STREAM_BUFFER_BYTES = 8 * 1024

    suspend fun compute(
        dataSource: StreamingBackupDataSource,
        json: Json,
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val streamBuffer = ByteArray(STREAM_BUFFER_BYTES)
        val scopeFilter = contentSelection.resolveScopeFilter(nowEpochMs)
        digest.updateField("watermark-v2")
        digest.updateField("selection")
        digest.updateField(json.encodeToString(contentSelection))
        hashHeaderDatasets(digest, dataSource, json, contentSelection)
        hashMessages(digest, dataSource, json, scopeFilter, contentSelection.includeMmsAttachments, streamBuffer)
        hashRoomDatasets(
            digest = digest,
            dataSource = dataSource,
            json = json,
            nowEpochMs = nowEpochMs,
            contentSelection = contentSelection,
            openBinaryAttachments = true,
            includeThreadAddressLookup = true,
            streamBuffer = streamBuffer,
        )
        return digest.digest().toHexString()
    }

    @Suppress("LongParameterList")
    suspend fun hashRoomDatasets(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        nowEpochMs: Long,
        contentSelection: BackupContentSelection,
        openBinaryAttachments: Boolean = false,
        includeThreadAddressLookup: Boolean = false,
        streamBuffer: ByteArray = ByteArray(if (openBinaryAttachments) STREAM_BUFFER_BYTES else 0),
    ) {
        val scopeFilter = contentSelection.resolveScopeFilter(nowEpochMs)
        if (contentSelection.includeRules) {
            hashRulesAndOrganization(digest, dataSource, json)
        }
        hashConversationMetadata(
            digest = digest,
            dataSource = dataSource,
            json = json,
            includeMmsAttachments = contentSelection.includeMmsAttachments,
            streamBuffer = streamBuffer,
            openBinaryAttachments = openBinaryAttachments,
            includeThreadAddressLookup = includeThreadAddressLookup,
        )
        if (contentSelection.includeReminders) {
            hashReminders(digest, dataSource, json)
        }
        if (contentSelection.includeFinance) {
            PassbookBackupWatermarkHasher.hashPassbookDatasets(
                digest = digest,
                dataSource = dataSource,
                json = json,
                openBinaryAttachments = openBinaryAttachments,
            )
        }
        VaultBackupWatermarkHasher.hashVaultAndTrash(
            digest = digest,
            dataSource = dataSource,
            json = json,
            scopeFilter = scopeFilter,
            includeMmsAttachments = contentSelection.includeMmsAttachments,
            streamBuffer = streamBuffer,
            openBinaryAttachments = openBinaryAttachments,
        )
    }

    private suspend fun hashHeaderDatasets(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        contentSelection: BackupContentSelection,
    ) {
        digest.updateField("settings")
        if (contentSelection.includeSettings || contentSelection.includeFinance) {
            val filteredSettings =
                BackupSettingsAllowlist
                    .filterAllowed(dataSource.loadSettings())
                    .filterKeys { key ->
                        if (key in BackupSettingsAllowlist.PASSBOOK_METADATA_KEYS) {
                            contentSelection.includeFinance
                        } else {
                            contentSelection.includeSettings
                        }
                    }
            for ((key, value) in filteredSettings.toSortedMap()) {
                digest.updateField(key)
                digest.updateField(value)
            }
        }
        digest.updateField("simSubscriptions")
        for (subscription in dataSource.loadSimSubscriptions()) {
            digest.updateField(json.encodeToString(subscription))
        }
    }

    @Suppress("LongParameterList")
    private suspend fun hashMessages(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        scopeFilter: BackupScopeFilter,
        includeMmsAttachments: Boolean,
        streamBuffer: ByteArray,
    ) {
        digest.updateField("sms")
        dataSource.smsMessages().collect { sms ->
            currentCoroutineContext().ensureActive()
            val providerId = sms.providerMessageId
            val threadId = providerId?.let { dataSource.smsThreadId(it) }
            if (!scopeFilter.matchesMessage(sms.timestampEpochMs, threadId)) return@collect
            digest.updateField(json.encodeToString(sms))
            digest.updateField(threadId?.toString().orEmpty())
            digest.updateField(providerId?.let { dataSource.smsCustomFolderName(it) }.orEmpty())
        }
        digest.updateField("mms")
        dataSource.mmsMessages().collect { mms ->
            currentCoroutineContext().ensureActive()
            if (!scopeFilter.matchesMessage(mms.timestampEpochMs, mms.threadId)) return@collect
            hashMmsMessage(digest, json, mms, includeMmsAttachments, streamBuffer)
        }
    }

    private fun hashMmsMessage(
        digest: MessageDigest,
        json: Json,
        mms: MmsMessageBackupSource,
        includeMmsAttachments: Boolean,
        streamBuffer: ByteArray,
    ) {
        digest.updateField(mms.timestampEpochMs.toString())
        digest.updateField(mms.messageBox.toString())
        digest.updateField(mms.messageId.orEmpty())
        digest.updateField(mms.subject.orEmpty())
        digest.updateField(json.encodeToString(mms.addresses))
        digest.updateField(mms.simSlot.toString())
        digest.updateField(mms.isStarred.toString())
        digest.updateField(mms.category)
        digest.updateField(json.encodeToString(mms.labels))
        digest.updateField(mms.providerMessageId?.toString().orEmpty())
        digest.updateField(mms.threadId?.toString().orEmpty())
        digest.updateField("parts")
        for (part in mms.parts) {
            val streamOpener = part.openBinaryStream
            if (streamOpener != null && !includeMmsAttachments) continue
            digest.updateField(part.seq.toString())
            digest.updateField(part.contentType)
            digest.updateField(part.fileName)
            digest.updateField(part.inlineText.orEmpty())
            if (streamOpener != null) {
                streamOpener().use { input -> digest.updateStream(input, streamBuffer) }
            }
        }
    }

    private suspend fun hashRulesAndOrganization(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
    ) {
        digest.updateField("scopedSenderRules")
        var emittedScoped = false
        dataSource.scopedSenderRules().collect { rule ->
            currentCoroutineContext().ensureActive()
            emittedScoped = true
            digest.updateField(json.encodeToString(rule))
        }
        digest.updateField("senderRules")
        if (!emittedScoped) {
            dataSource.senderRules().collect { rule ->
                currentCoroutineContext().ensureActive()
                digest.updateField(json.encodeToString(rule))
            }
        }
        digest.hashSerializedFlow("blockRules", dataSource.blockRules(), json)
        digest.hashSerializedFlow("keywordSortingRules", dataSource.keywordSortingRules(), json)
        digest.hashSerializedFlow("customFolders", dataSource.customFolders(), json)
        digest.hashSerializedFlow("trustedSenders", dataSource.trustedSenders(), json)
        digest.hashSerializedFlow("trai1909Reports", dataSource.trai1909Reports(), json)
    }

    @Suppress("LongParameterList")
    private suspend fun hashConversationMetadata(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        includeMmsAttachments: Boolean,
        streamBuffer: ByteArray,
        openBinaryAttachments: Boolean,
        includeThreadAddressLookup: Boolean,
    ) {
        digest.hashSerializedFlow("starredMessages", dataSource.starredMessages(), json)
        digest.updateField("pinnedMessages")
        dataSource.pinnedMessages().collect { pinned ->
            currentCoroutineContext().ensureActive()
            digest.updateField(json.encodeToString(pinned))
            if (includeThreadAddressLookup) {
                digest.updateField(dataSource.resolveThreadNormalizedAddressKey(pinned.threadId).orEmpty())
            }
        }
        digest.hashSerializedFlow("singleMessageOverrides", dataSource.singleMessageOverrides(), json)
        digest.hashSerializedFlow("threadTriageStates", dataSource.threadTriageStates(), json)
        digest.hashSerializedFlow(
            "conversationNotificationPreferences",
            dataSource.conversationNotificationPreferences(),
            json,
        )
        digest.hashSerializedFlow("threadCustomizations", dataSource.threadCustomizations(), json)
        digest.hashSerializedFlow("threadAutoDeleteTimers", dataSource.threadAutoDeleteTimers(), json)
        hashPendingScheduledSms(
            digest = digest,
            dataSource = dataSource,
            json = json,
            includeMmsAttachments = includeMmsAttachments,
            streamBuffer = streamBuffer,
            openBinaryAttachments = openBinaryAttachments,
        )
        digest.hashSerializedFlow("savedOfferBookmarks", dataSource.savedOfferBookmarks(), json)
    }

    @Suppress("LongParameterList")
    private suspend fun hashPendingScheduledSms(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        includeMmsAttachments: Boolean,
        streamBuffer: ByteArray,
        openBinaryAttachments: Boolean,
    ) {
        digest.updateField("pendingScheduledSms")
        val attachmentOpener = dataSource as? ScheduledMmsAttachmentStreamProvider
        dataSource.pendingScheduledSms().collect { record ->
            currentCoroutineContext().ensureActive()
            digest.updateField(json.encodeToString(record))
            if (openBinaryAttachments && includeMmsAttachments && attachmentOpener != null) {
                for (att in record.attachments) {
                    if (att.blobSha256.isNullOrBlank()) {
                        attachmentOpener
                            .openScheduledMmsAttachmentStream(record.scheduleUuid, att.sortOrder)
                            ?.invoke()
                            ?.use { input -> digest.updateStream(input, streamBuffer) }
                    }
                }
            }
        }
    }

    private suspend fun hashReminders(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
    ) {
        digest.updateField("reminders")
        dataSource.reminders().collect { reminder ->
            currentCoroutineContext().ensureActive()
            digest.updateField(json.encodeToString(reminder))
            digest.updateField(dataSource.reminderSourceMessageId(reminder.id)?.toString().orEmpty())
            val lifecycle = dataSource.reminderLifecycleMetadata(reminder.id)
            digest.updateField(lifecycle?.userModifiedAtEpochMillis?.toString().orEmpty())
            digest.updateField(lifecycle?.createdAtEpochMillis?.toString().orEmpty())
            digest.updateField(lifecycle?.updatedAtEpochMillis?.toString().orEmpty())
        }
    }
}

internal object PassbookBackupWatermarkHasher {
    suspend fun hashPassbookDatasets(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        openBinaryAttachments: Boolean = true,
    ) {
        hashCorePassbookTables(digest, dataSource, json)
        hashExtendedPassbookTables(digest, dataSource, json, openBinaryAttachments)
    }

    private suspend fun hashCorePassbookTables(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
    ) {
        digest.hashSerializedFlow("financeTransactions", dataSource.financeTransactions(), json)
        digest.hashSerializedFlow("passbookTransactionOverrides", dataSource.passbookTransactionOverrides(), json)
        digest.hashSerializedFlow("passbookCategoryOverrides", dataSource.passbookCategoryOverrides(), json)
        digest.hashSerializedFlow("passbookMonthlyBudgets", dataSource.passbookMonthlyBudgets(), json)
        digest.hashSerializedFlow("passbookManualCashExpenses", dataSource.passbookManualCashExpenses(), json)
        digest.hashSerializedFlow("passbookTransactionAnnotations", dataSource.passbookTransactionAnnotations(), json)
        digest.hashSerializedFlow("passbookHiddenAccounts", dataSource.passbookHiddenAccounts(), json)
        digest.hashSerializedFlow("passbookAccountNicknames", dataSource.passbookAccountNicknames(), json)
        if (dataSource is PassbookRefundLinkBackupDataSource) {
            digest.hashSerializedFlow("passbookRefundLinks", dataSource.passbookRefundLinks(), json)
        }
        digest.hashSerializedFlow("passbookMergedDuplicateLinks", dataSource.passbookMergedDuplicateLinks(), json)
        digest.hashSerializedFlow("passbookDismissedDuplicatePairs", dataSource.passbookDismissedDuplicatePairs(), json)
        digest.hashSerializedFlow("passbookRecurringCommitments", dataSource.passbookRecurringCommitments(), json)
    }

    private suspend fun hashExtendedPassbookTables(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        openBinaryAttachments: Boolean,
    ) {
        digest.hashSerializedFlow(
            "passbookManualRecurringTemplates",
            dataSource.passbookManualRecurringTemplates(),
            json,
        )
        digest.hashSerializedFlow(
            "passbookManualRecurringOccurrences",
            dataSource.passbookManualRecurringOccurrences(),
            json,
        )
        digest.hashSerializedFlow("passbookSavingsGoals", dataSource.passbookSavingsGoals(), json)
        digest.hashSerializedFlow(
            "passbookSavingsGoalContributions",
            dataSource.passbookSavingsGoalContributions(),
            json,
        )
        digest.hashSerializedFlow("passbookIouEntries", dataSource.passbookIouEntries(), json)
        digest.hashSerializedFlow("passbookIouSettlementLinks", dataSource.passbookIouSettlementLinks(), json)
        digest.hashSerializedFlow("passbookManualAccounts", dataSource.passbookManualAccounts(), json)
        digest.hashSerializedFlow("passbookNetWorthSnapshots", dataSource.passbookNetWorthSnapshots(), json)
        digest.hashSerializedFlow("passbookCsvImportBatches", dataSource.passbookCsvImportBatches(), json)
        digest.hashSerializedFlow("passbookCsvImportedTransactions", dataSource.passbookCsvImportedTransactions(), json)
        if (!openBinaryAttachments && dataSource is PassbookReceiptMetadataWatermarkSource) {
            hashReceiptAttachmentMetadata(digest, dataSource)
        } else {
            digest.hashSerializedFlow("passbookReceiptAttachments", dataSource.passbookReceiptAttachments(), json)
        }
        digest.hashSerializedFlow("customSmsParserRules", dataSource.customSmsParserRules(), json)
        digest.hashSerializedFlow("passbookSmartReminders", dataSource.passbookSmartReminders(), json)
    }

    private suspend fun hashReceiptAttachmentMetadata(
        digest: MessageDigest,
        dataSource: PassbookReceiptMetadataWatermarkSource,
    ) {
        digest.updateField("passbookReceiptAttachmentsMetadata")
        dataSource.passbookReceiptAttachmentMetadata().collect { meta ->
            currentCoroutineContext().ensureActive()
            digest.updateField(meta.attachmentId)
            digest.updateField(meta.transactionId)
            digest.updateField(meta.displayName)
            digest.updateField(meta.mimeType)
            digest.updateField(meta.plaintextByteSize.toString())
            digest.updateField(meta.sha256Hex)
            digest.updateField(meta.imageWidth?.toString().orEmpty())
            digest.updateField(meta.imageHeight?.toString().orEmpty())
            digest.updateField(meta.pageCount?.toString().orEmpty())
            digest.updateField(meta.createdAtEpochMillis.toString())
            digest.updateField(meta.updatedAtEpochMillis.toString())
        }
    }
}

internal object VaultBackupWatermarkHasher {
    @Suppress("LongParameterList")
    suspend fun hashVaultAndTrash(
        digest: MessageDigest,
        dataSource: StreamingBackupDataSource,
        json: Json,
        scopeFilter: BackupScopeFilter,
        includeMmsAttachments: Boolean,
        streamBuffer: ByteArray,
        openBinaryAttachments: Boolean = true,
    ) {
        digest.updateField("vaultTrashSms")
        dataSource.vaultTrashSmsMessages().collect { vaultSms ->
            currentCoroutineContext().ensureActive()
            val effectiveThreadId = vaultSms.originalThreadId.takeIf { it > 0L } ?: vaultSms.threadId
            if (!scopeFilter.matchesMessage(vaultSms.timestampMillis, effectiveThreadId)) return@collect
            digest.updateField(json.encodeToString(vaultSms))
        }
        digest.updateField("vaultTrashMms")
        dataSource.vaultTrashMmsMessages().collect { vaultMms ->
            currentCoroutineContext().ensureActive()
            val effectiveThreadId = vaultMms.pdu.originalThreadId.takeIf { it > 0L } ?: vaultMms.threadId
            if (!scopeFilter.matchesMessage(vaultMms.timestampMillis, effectiveThreadId)) return@collect
            hashVaultTrashMms(digest, json, vaultMms, includeMmsAttachments, streamBuffer, openBinaryAttachments)
        }
        digest.hashSerializedFlow("vaultedThreads", dataSource.vaultedThreads(), json)
        digest.hashSerializedFlow("suppressionTombstones", dataSource.suppressionTombstones(), json)
    }

    @Suppress("LongParameterList")
    private fun hashVaultTrashMms(
        digest: MessageDigest,
        json: Json,
        vaultMms: VaultTrashMmsBackupSource,
        includeMmsAttachments: Boolean,
        streamBuffer: ByteArray,
        openBinaryAttachments: Boolean,
    ) {
        digest.updateField(vaultMms.originalMessageMetaId.toString())
        digest.updateField(vaultMms.threadId.toString())
        digest.updateField(vaultMms.address)
        digest.updateField(vaultMms.storageState)
        digest.updateField(vaultMms.originBeforeTrash.orEmpty())
        digest.updateField(vaultMms.timestampMillis.toString())
        digest.updateField(vaultMms.isRead.toString())
        digest.updateField(vaultMms.displayTitle)
        digest.updateField(vaultMms.previewSummary)
        digest.updateField(vaultMms.attachmentCount.toString())
        digest.updateField(vaultMms.mmsPhotoCount.toString())
        digest.updateField(vaultMms.trashedAtMillis?.toString().orEmpty())
        digest.updateField(vaultMms.purgeEligibleAtMillis?.toString().orEmpty())
        digest.updateField(vaultMms.createdAtMillis.toString())
        digest.updateField(vaultMms.updatedAtMillis.toString())
        digest.updateField(vaultMms.subscriptionId?.toString().orEmpty())
        digest.updateField(vaultMms.simSlot?.toString().orEmpty())
        digest.updateField(json.encodeToString(vaultMms.pdu))
        digest.updateField(json.encodeToString(vaultMms.addresses))
        digest.updateField("vaultParts")
        for (part in vaultMms.parts) {
            digest.updateField(part.seqOrder.toString())
            digest.updateField(part.seq.toString())
            digest.updateField(part.contentType)
            digest.updateField(part.name.orEmpty())
            digest.updateField(part.charset?.toString().orEmpty())
            digest.updateField(part.contentDisposition.orEmpty())
            digest.updateField(part.fileName.orEmpty())
            digest.updateField(part.contentId.orEmpty())
            digest.updateField(part.contentLocation.orEmpty())
            digest.updateField(part.contentTransferEncoding.orEmpty())
            digest.updateField(part.textContent.orEmpty())
            digest.updateField(part.originalPartId?.toString().orEmpty())
            digest.updateField(part.expectedPlaintextSha256.orEmpty())
            digest.updateField(part.expectedPlaintextByteSize?.toString().orEmpty())
            digest.updateField(part.associatedData.orEmpty())
            val streamOpener = part.openBinaryStream
            val allowBinaryHash = openBinaryAttachments && includeMmsAttachments
            val needsStreamHash = part.expectedPlaintextSha256.isNullOrBlank() && streamOpener != null
            if (allowBinaryHash && needsStreamHash) {
                streamOpener().use { input -> digest.updateStream(input, streamBuffer) }
            }
        }
    }
}

private suspend inline fun <reified T> MessageDigest.hashSerializedFlow(
    sectionTag: String,
    flow: Flow<T>,
    json: Json,
) {
    updateField(sectionTag)
    flow.collect { record ->
        currentCoroutineContext().ensureActive()
        updateField(json.encodeToString(record))
    }
}

private fun MessageDigest.updateField(value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    update("${bytes.size}:".toByteArray(Charsets.UTF_8))
    update(bytes)
}

private fun MessageDigest.updateStream(
    input: InputStream,
    buffer: ByteArray,
) {
    updateField("stream")
    while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        update(buffer, 0, read)
    }
    updateField("streamEnd")
}
