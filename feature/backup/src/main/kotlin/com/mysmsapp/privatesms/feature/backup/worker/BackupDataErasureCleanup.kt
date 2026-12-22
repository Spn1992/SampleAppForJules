package com.mysmsapp.privatesms.feature.backup.worker

import android.content.Context
import android.os.UserManager
import androidx.core.content.edit
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import kotlinx.serialization.json.Json

/**
 * Coordinates cleanup of scheduled backup WorkManager jobs, persisted SAF tree URI grants,
 * backup preferences, keystore credentials, and pending Drive OAuth redirects on data erasure
 * and cold-start reconciliation.
 */
object BackupDataErasureCleanup {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private val hookLock = Any()

    @Volatile
    private var registeredListener: (() -> Unit)? = null

    /**
     * Registers a process-wide [DatabaseDataErasureNotifier] listener at cold start so backup
     * WorkManager jobs and SAF URI grants are cleaned up even if the user never opened the
     * Backup screen in the current process.
     */
    fun registerErasureHookIfNeeded(context: Context) {
        val appContext = context.applicationContext ?: context
        synchronized(hookLock) {
            if (registeredListener != null) return
            val listener: () -> Unit = {
                cleanupOnDataErasure(appContext)
            }
            DatabaseDataErasureNotifier.registerListener(listener)
            registeredListener = listener
        }
    }

    internal fun unregisterErasureHookForTests() {
        synchronized(hookLock) {
            registeredListener?.let { DatabaseDataErasureNotifier.unregisterListener(it) }
            registeredListener = null
        }
    }

    fun cancelScheduledBackupWork(context: Context) {
        runCatching {
            WorkManager
                .getInstance(context)
                .cancelUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME)
        }
    }

    /**
     * Releases persisted SAF tree URI permissions, cancels the periodic backup worker, and wipes
     * backup preferences, credentials, and pending OAuth redirects.
     */
    fun cleanupOnDataErasure(
        context: Context,
        configuredTreeUri: String? = null,
        cancelWork: (Context) -> Unit = ::cancelScheduledBackupWork,
    ): Int {
        val resolvedTreeUri = configuredTreeUri ?: readConfiguredSafTreeUri(context)
        val releasedGrants =
            SafBackupFolderManager.releasePersistedTreeUriPermissions(
                contentResolver = context.contentResolver,
                configuredTreeUri = resolvedTreeUri,
            )
        runCatching {
            context
                .getSharedPreferences(SharedPrefsBackupConfigRepository.PREFS_NAME, Context.MODE_PRIVATE)
                .edit(commit = true) {
                    clear()
                }
        }
        runCatching { KeystoreBackupCredentialStore(context).clearAll() }
        runCatching { DriveOAuthRedirectBridge.clearPendingRedirect(context) }
        runCatching { cancelWork(context) }
        return releasedGrants
    }

    /**
     * Returns true when no SAF backup folder is configured and the backup schedule is either
     * absent or [ScheduleFrequency.MANUAL] (e.g. after data erasure or fresh install).
     */
    fun isBackupStateErasedOrManual(context: Context): Boolean {
        if (!isUserUnlocked(context)) return false
        val prefs =
            runCatching {
                context.getSharedPreferences(SharedPrefsBackupConfigRepository.PREFS_NAME, Context.MODE_PRIVATE)
            }.getOrNull() ?: return false

        val safRaw = prefs.getString(SharedPrefsBackupConfigRepository.KEY_SAF_CONFIG, null)
        val hasSafFolder =
            !safRaw.isNullOrBlank() &&
                runCatching { json.decodeFromString<SafFolderConfig>(safRaw) }
                    .getOrNull()
                    ?.treeUri
                    ?.isNotBlank() == true
        if (hasSafFolder) return false

        val scheduleRaw = prefs.getString(SharedPrefsBackupConfigRepository.KEY_SCHEDULE_CONFIG, null)
        val schedule =
            scheduleRaw
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { json.decodeFromString<BackupScheduleConfig>(raw) }.getOrNull() }
                ?: BackupScheduleConfig(frequency = ScheduleFrequency.MANUAL)

        return schedule.frequency == ScheduleFrequency.MANUAL
    }

    /**
     * Cold-start reconciliation: if backup state is erased or manual (no configured SAF folder),
     * ensures no orphaned periodic backup WorkManager job or persisted SAF tree URI grant remains.
     *
     * Returns true if reconciliation ran cleanup, false if an active backup configuration exists
     * or user storage is locked.
     */
    fun reconcileColdStartState(
        context: Context,
        cancelWork: (Context) -> Unit = ::cancelScheduledBackupWork,
    ): Boolean {
        if (!isBackupStateErasedOrManual(context)) return false
        SafBackupFolderManager.releasePersistedTreeUriPermissions(
            contentResolver = context.contentResolver,
            configuredTreeUri = null,
        )
        runCatching { cancelWork(context) }
        return true
    }

    private fun readConfiguredSafTreeUri(context: Context): String? {
        if (!isUserUnlocked(context)) return null
        return runCatching {
            val prefs =
                context.getSharedPreferences(
                    SharedPrefsBackupConfigRepository.PREFS_NAME,
                    Context.MODE_PRIVATE,
                )
            val raw =
                prefs.getString(SharedPrefsBackupConfigRepository.KEY_SAF_CONFIG, null)
                    ?: return@runCatching null
            json.decodeFromString<SafFolderConfig>(raw).treeUri.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun isUserUnlocked(context: Context): Boolean {
        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager ?: return true
        return runCatching { userManager.isUserUnlocked }.getOrDefault(true)
    }
}
