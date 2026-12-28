package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.database.CustomFolderDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.DatabaseMigrations
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.SqlCipherLegacyDatabaseOpener
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.core.security.KeystoreDirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyDataErasureCleaner
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class LocalStorageBreakdown(
    val databaseBytes: Long = 0L,
    val vaultAttachmentsBytes: Long = 0L,
    val cacheBytes: Long = 0L,
) {
    val totalBytes: Long
        get() = databaseBytes + vaultAttachmentsBytes + cacheBytes
}

enum class DbMaintenanceStatus {
    IDLE,
    RUNNING,
    PASS,
    WARNING,
    ERROR,
}

data class DbMaintenanceResult(
    val status: DbMaintenanceStatus = DbMaintenanceStatus.IDLE,
    val message: String = "",
)

enum class SelectiveClearTarget(
    val label: String,
) {
    CACHES("Contact & temp attachment caches"),
    SAVED_MOVE_RULES("Saved smart-sorting move rules"),
    CUSTOM_FOLDERS("Custom folders"),
}

interface SettingsDataMaintenanceGateway {
    suspend fun computeStorageBreakdown(): LocalStorageBreakdown

    suspend fun runIntegrityCheck(): DbMaintenanceResult

    suspend fun runVacuum(): DbMaintenanceResult

    suspend fun clearCaches(): String

    suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String

    suspend fun eraseAllAppManagedData(): String
}

internal data class SettingsErasureHooks(
    val eraseTelephonyState: (() -> Unit)? = null,
    val clearDirectBootIndexFallback: (() -> Unit)? = null,
    val notifyAllAppDataErased: (() -> Unit)? = null,
    val clearVaultPhotoThumbnailCache: (() -> Unit)? = null,
    val appLogger: AppLogger? = null,
) {
    fun evictVaultPhotoThumbnails() {
        (clearVaultPhotoThumbnailCache ?: VaultPhotoThumbnailCache::evictAll)()
    }
}

@Singleton
class SettingsDataMaintenanceController internal constructor(
    private val context: Context,
    private val database: PrivateSmsDatabase,
    private val contactsResolver: ContactsResolver,
    private val scopedMoveRuleDao: ScopedMoveRuleDao,
    private val customFolderDao: CustomFolderDao,
    private val erasureHooks: SettingsErasureHooks = SettingsErasureHooks(),
) : SettingsDataMaintenanceGateway {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        database: PrivateSmsDatabase,
        contactsResolver: ContactsResolver,
        telephonyDataErasureCleaner: TelephonyDataErasureCleaner,
        appLogger: AppLogger,
    ) : this(
        context = context,
        database = database,
        contactsResolver = contactsResolver,
        scopedMoveRuleDao = database.scopedMoveRuleDao(),
        customFolderDao = database.customFolderDao(),
        erasureHooks =
            SettingsErasureHooks(
                eraseTelephonyState = { telephonyDataErasureCleaner.eraseAllTelephonyState() },
                appLogger = appLogger,
            ),
    )

    override suspend fun computeStorageBreakdown(): LocalStorageBreakdown =
        withContext(Dispatchers.IO) {
            val dbDir = context.getDatabasePath(DatabaseMigrations.DATABASE_NAME).parentFile
            val vaultDir = File(context.filesDir, VAULT_ATTACHMENTS_DIR)
            val scheduledMmsAttachmentsDir =
                File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME)
            val draftMmsAttachmentsDir =
                File(context.filesDir, DraftMmsAttachmentStore.DRAFT_MMS_ATTACHMENTS_DIR_NAME)
            val cacheDir = context.cacheDir
            val codeCacheDir = context.codeCacheDir

            LocalStorageBreakdown(
                databaseBytes = computeDirectoryBytes(dbDir),
                vaultAttachmentsBytes =
                    computeDirectoryBytes(vaultDir) +
                        computeDirectoryBytes(scheduledMmsAttachmentsDir) +
                        computeDirectoryBytes(draftMmsAttachmentsDir),
                cacheBytes = computeDirectoryBytes(cacheDir) + computeDirectoryBytes(codeCacheDir),
            )
        }

    override suspend fun runIntegrityCheck(): DbMaintenanceResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val results = mutableListOf<String>()
                database.openHelper.writableDatabase.query("PRAGMA integrity_check").use { cursor ->
                    while (cursor.moveToNext()) {
                        results += cursor.getString(0).orEmpty().trim()
                    }
                }
                when {
                    results.size == 1 && results.first().equals("ok", ignoreCase = true) ->
                        DbMaintenanceResult(
                            status = DbMaintenanceStatus.PASS,
                            message = context.getString(R.string.settings_db_integrity_passed),
                        )

                    results.isEmpty() ->
                        DbMaintenanceResult(
                            status = DbMaintenanceStatus.WARNING,
                            message = context.getString(R.string.settings_db_integrity_unverified),
                        )

                    else -> {
                        DbMaintenanceResult(
                            status = DbMaintenanceStatus.WARNING,
                            message =
                                context.resources.getQuantityString(
                                    R.plurals.settings_db_integrity_issues_reported,
                                    results.size,
                                    results.size,
                                ),
                        )
                    }
                }
            }.getOrElse {
                DbMaintenanceResult(
                    status = DbMaintenanceStatus.ERROR,
                    message = context.getString(R.string.settings_db_integrity_failed),
                )
            }
        }

    override suspend fun runVacuum(): DbMaintenanceResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val beforeBytes = computeStorageBreakdown().databaseBytes
                database.openHelper.writableDatabase.execSQL("VACUUM")
                val afterBytes = computeStorageBreakdown().databaseBytes
                val reclaimed = (beforeBytes - afterBytes).coerceAtLeast(0L)
                DbMaintenanceResult(
                    status = DbMaintenanceStatus.PASS,
                    message =
                        if (reclaimed > 0L) {
                            context.getString(
                                R.string.settings_db_compact_reclaimed_format,
                                formatStorageSize(reclaimed),
                            )
                        } else {
                            context.getString(R.string.settings_db_compact_optimal)
                        },
                )
            }.getOrElse {
                DbMaintenanceResult(
                    status = DbMaintenanceStatus.ERROR,
                    message = context.getString(R.string.settings_db_compact_failed),
                )
            }
        }

    override suspend fun clearCaches(): String =
        withContext(Dispatchers.IO) {
            contactsResolver.clearCache()
            VaultPhotoThumbnailCache.evictAll()
            val deletedCacheBytes = clearDirectoryContents(context.cacheDir)
            val deletedTempAttachments =
                clearDirectoryContents(File(context.filesDir, ATTACHMENT_TEMP_DIR))
            val totalFreed = deletedCacheBytes + deletedTempAttachments
            context.getString(
                R.string.settings_clear_caches_result_format,
                formatStorageSize(totalFreed),
            )
        }

    override suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String =
        withContext(Dispatchers.IO) {
            if (targets.isEmpty()) {
                return@withContext context.getString(R.string.settings_selective_clear_none_selected)
            }
            val clearedLabels = mutableListOf<String>()
            if (SelectiveClearTarget.CACHES in targets) {
                contactsResolver.clearCache()
                VaultPhotoThumbnailCache.evictAll()
                clearDirectoryContents(context.cacheDir)
                clearDirectoryContents(File(context.filesDir, ATTACHMENT_TEMP_DIR))
                clearedLabels += context.getString(R.string.settings_selective_clear_label_caches)
            }
            if (SelectiveClearTarget.SAVED_MOVE_RULES in targets) {
                scopedMoveRuleDao.getAllRules().forEach { rule ->
                    scopedMoveRuleDao.deleteRuleById(rule.ruleId)
                }
                database.keywordSortingRuleDao().clearAll()
                clearedLabels += context.getString(R.string.settings_selective_clear_label_move_rules)
            }
            if (SelectiveClearTarget.CUSTOM_FOLDERS in targets) {
                customFolderDao.getAllFolders().forEach { folder ->
                    customFolderDao.deleteFolderById(folder.folderId)
                }
                clearedLabels += context.getString(R.string.settings_selective_clear_label_custom_folders)
            }
            context.getString(
                R.string.settings_selective_clear_result_format,
                clearedLabels.joinToString(", "),
            )
        }

    override suspend fun eraseAllAppManagedData(): String =
        withContext(Dispatchers.IO) {
            runErasureStep("contacts_cache") { contactsResolver.clearCache() }
            runErasureStep("vault_photo_thumbnail_cache") { erasureHooks.evictVaultPhotoThumbnails() }
            // Run TelephonyDataErasureCleaner BEFORE any fallback DirectBootTriggerIndexStore.clear()
            // so DirectBootScheduleCoordinator reads the live index and cancels every armed alarm
            // and WorkManager fallback job while entries are still present.
            runErasureStep("telephony_state") {
                val customCleaner = erasureHooks.eraseTelephonyState
                if (customCleaner != null) {
                    customCleaner()
                } else {
                    TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)
                }
            }
            runErasureStep("database_tables") { database.clearAllTables() }
            deletePersistedSharedPreferences()
            deleteOfferBookmarkFiles()
            runErasureStep("backup_credentials") { KeystoreBackupCredentialStore(context).clearAll() }
            runErasureStep("vault_attachments") {
                clearDirectoryContents(File(context.filesDir, VAULT_ATTACHMENTS_DIR))
            }
            runErasureStep("scheduled_mms_attachments") {
                clearDirectoryContents(
                    File(context.filesDir, TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME),
                )
            }
            runErasureStep("draft_mms_attachments") {
                clearDirectoryContents(
                    File(context.filesDir, DraftMmsAttachmentStore.DRAFT_MMS_ATTACHMENTS_DIR_NAME),
                )
            }
            runErasureStep("passbook_receipts") {
                clearDirectoryContents(
                    File(context.filesDir, PassbookReceiptVaultCrypto.PASSBOOK_RECEIPTS_DIR_NAME),
                )
            }
            runErasureStep("attachment_temp") {
                clearDirectoryContents(File(context.filesDir, ATTACHMENT_TEMP_DIR))
            }
            runErasureStep("cache_dir") { clearDirectoryContents(context.cacheDir) }
            runErasureStep("code_cache_dir") { clearDirectoryContents(context.codeCacheDir) }
            // Notify in-memory listeners BEFORE the fallback DirectBootTriggerIndexStore.clear()
            // so registered coordinators/stores observe consistent state and cancel any remaining
            // alarms or reset in-memory caches.
            runErasureStep("erasure_notifier") {
                val customNotifier = erasureHooks.notifyAllAppDataErased
                if (customNotifier != null) {
                    customNotifier()
                } else {
                    DatabaseDataErasureNotifier.notifyAllAppDataErased()
                }
            }
            // Fallback clear at the end of the sequence so encrypted Direct Boot index files are
            // still removed even if TelephonyDataErasureCleaner failed.
            runErasureStep("direct_boot_index_fallback") {
                val customFallback = erasureHooks.clearDirectBootIndexFallback
                if (customFallback != null) {
                    customFallback()
                } else {
                    DirectBootTriggerIndexStore(
                        context = context,
                        wrappingKeyProvider = KeystoreDirectBootWrappingKeyProvider(context),
                    ).clear()
                }
            }
            context.getString(R.string.settings_erase_all_result)
        }

    private fun deletePersistedSharedPreferences() {
        for (prefsName in PERSISTED_PREFS_TO_DELETE) {
            runErasureStep("shared_prefs_$prefsName") {
                deleteSharedPreferencesFile(prefsName)
            }
        }
    }

    private fun deleteOfferBookmarkFiles() {
        runErasureStep("offer_bookmarks_file") {
            val bookmarksFile = File(context.filesDir, OFFER_BOOKMARKS_FILE_NAME)
            if (bookmarksFile.exists()) {
                bookmarksFile.delete()
            }
        }
        runErasureStep("offer_bookmarks_temp_file") {
            val bookmarksTempFile = File(context.filesDir, OFFER_BOOKMARKS_TEMP_FILE_NAME)
            if (bookmarksTempFile.exists()) {
                bookmarksTempFile.delete()
            }
        }
    }

    private inline fun runErasureStep(
        stepName: String,
        block: () -> Unit,
    ) {
        runCatching(block).onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
            val errorType = throwable::class.simpleName ?: "Throwable"
            erasureHooks.appLogger?.warn(
                TAG,
                "erase_step_failed step=$stepName error=$errorType",
            )
        }
    }

    private fun deleteSharedPreferencesFile(prefsName: String) {
        runCatching {
            context
                .getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                .edit(commit = true) {
                    clear()
                }
        }
        runCatching {
            context.deleteSharedPreferences(prefsName)
        }
        runCatching {
            val sharedPrefsDirs =
                listOfNotNull(
                    context.applicationInfo
                        ?.dataDir
                        ?.takeIf { it.isNotBlank() }
                        ?.let { File(it, "shared_prefs") },
                    runCatching { File(context.dataDir, "shared_prefs") }.getOrNull(),
                    context.filesDir.parentFile?.let { File(it, "shared_prefs") },
                ).distinctBy { it.absolutePath }
            sharedPrefsDirs.forEach { sharedPrefsDir ->
                val prefsFile = File(sharedPrefsDir, "$prefsName.xml")
                if (prefsFile.exists()) {
                    prefsFile.delete()
                }
                val backupPrefsFile = File(sharedPrefsDir, "$prefsName.xml.bak")
                if (backupPrefsFile.exists()) {
                    backupPrefsFile.delete()
                }
            }
        }
    }

    companion object {
        private const val TAG = "SettingsDataMaintenance"
        const val VAULT_ATTACHMENTS_DIR = "vault_attachments"
        const val ATTACHMENT_TEMP_DIR = "attachment_temp"
        const val LEGACY_PASSBOOK_CATEGORY_OVERRIDES_PREFS = "passbook_category_overrides"

        // Mirrors LEGACY_PREFS_NAME in :feature:finance PassbookLocalMetadataStore so cold-start
        // erasure deletes any unmigrated passbook_local_metadata.xml and .xml.bak files on disk
        // without adding a module dependency or instantiating the legacy store.
        const val PASSBOOK_LOCAL_METADATA_PREFS = "passbook_local_metadata"
        const val BACKUP_CONFIG_PREFS = "privatesms_backup_prefs"
        const val DRIVE_OAUTH_REDIRECT_PREFS = "privatesms_drive_oauth_redirect"

        // Mirrors internal SharedPreferencesReconcilerWatermarkStore.PREFS_NAME in :core:telephony
        // so XML files left behind after clear().commit() are removed cleanly from disk.
        const val TELEPHONY_RECONCILER_WATERMARKS_PREFS = "mysms_reconciler_collection_watermarks"

        // Mirrors internal SharedPreferencesTelephonySyncWatermarkStore.PREFS_NAME in :core:telephony
        // so XML files left behind after clear().commit() are removed cleanly from disk.
        const val TELEPHONY_SYNC_WATERMARKS_PREFS = "mysms_telephony_sync_watermarks"

        // Mirrors FileOfferBookmarkStore.BOOKMARKS_FILE_NAME and its .tmp staging file in :feature:offers
        // so cold-start erasure deletes bookmarks without adding a module dependency.
        const val OFFER_BOOKMARKS_FILE_NAME = "private_sms_offer_bookmarks.txt"
        const val OFFER_BOOKMARKS_TEMP_FILE_NAME = "private_sms_offer_bookmarks.txt.tmp"

        // Mirrors SharedPreferencesAppSecurityPreferencesStore.PREFS_NAME in :app
        // so cold-start erasure deletes app security preferences without adding a module dependency.
        const val APP_SECURITY_PREFS = "privatesms_app_security_prefs"

        // Mirrors SharedPreferencesOtpExpiryPreferencesStore.PREFS_NAME in :app
        // so cold-start erasure deletes OTP expiry preferences without adding a module dependency.
        const val OTP_EXPIRY_PREFS = "privatesms_otp_expiry_prefs"

        private val PERSISTED_PREFS_TO_DELETE =
            listOf(
                LEGACY_PASSBOOK_CATEGORY_OVERRIDES_PREFS,
                PASSBOOK_LOCAL_METADATA_PREFS,
                BACKUP_CONFIG_PREFS,
                DRIVE_OAUTH_REDIRECT_PREFS,
                TELEPHONY_RECONCILER_WATERMARKS_PREFS,
                TELEPHONY_SYNC_WATERMARKS_PREFS,
                SharedPreferencesOutboundSmsTrackerStore.PREFS_NAME,
                SharedPreferencesOutboundSmsTrackerStore.FAILURE_PREFS_NAME,
                SharedPreferencesMmsTransferJournal.PREFS_NAME,
                APP_SECURITY_PREFS,
                OTP_EXPIRY_PREFS,
                SqlCipherLegacyDatabaseOpener.LEGACY_RUPEEVAULT_PREFS,
            )

        internal fun computeDirectoryBytes(dir: File?): Long {
            if (dir == null || !dir.exists()) return 0L
            if (dir.isFile) return dir.length().coerceAtLeast(0L)
            var total = 0L
            val stack = ArrayDeque<File>()
            stack.add(dir)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                val children = current.listFiles() ?: continue
                for (child in children) {
                    if (child.isDirectory) {
                        stack.add(child)
                    } else if (child.isFile) {
                        total += child.length().coerceAtLeast(0L)
                    }
                }
            }
            return total
        }

        internal fun clearDirectoryContents(dir: File?): Long {
            if (dir == null || !dir.exists() || !dir.isDirectory) return 0L
            var freed = 0L
            dir.listFiles()?.forEach { child ->
                freed += computeDirectoryBytes(child)
                child.deleteRecursively()
            }
            return freed
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsDataMaintenanceModule {
    @Binds
    @Singleton
    abstract fun bindSettingsDataMaintenanceGateway(impl: SettingsDataMaintenanceController): SettingsDataMaintenanceGateway
}

fun formatStorageSize(
    bytes: Long,
    locale: Locale = Locale.getDefault(),
): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes < BYTES_PER_KB -> "$safeBytes B"
        safeBytes < BYTES_PER_MB -> String.format(locale, "%.1f KB", safeBytes / BYTES_PER_KB.toDouble())
        safeBytes < BYTES_PER_GB -> String.format(locale, "%.2f MB", safeBytes / BYTES_PER_MB.toDouble())
        else -> String.format(locale, "%.2f GB", safeBytes / BYTES_PER_GB.toDouble())
    }
}

private const val BYTES_PER_KB = 1_024L
private const val BYTES_PER_MB = 1_024L * 1_024L
private const val BYTES_PER_GB = 1_024L * 1_024L * 1_024L
