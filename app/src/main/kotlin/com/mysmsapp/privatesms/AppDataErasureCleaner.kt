package com.mysmsapp.privatesms

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.KeystoreFinancePinStore
import com.mysmsapp.privatesms.core.security.KeystoreLauncherAliasPreferencesStore
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import java.io.File

/**
 * Cold-start-safe app-managed data erasure cleanup registered by [PrivateSmsApplication].
 *
 * Ensures that full data erasure always:
 * 1. Resets in-memory Vault and Finance PIN auth sessions and deletes all encrypted PIN state
 *    and keyset files in `noBackupFilesDir` (`vault_pin_state.enc`, `vault_pin_keyset.enc`,
 *    `finance_pin_state.enc`, `finance_pin_keyset.enc`, `launcher_alias_state.enc`,
 *    `launcher_alias_keyset.enc`), even if neither screen was ever opened.
 * 2. Releases all persisted Storage Access Framework (SAF) URI permissions granted to the app.
 * 3. Cancels scheduled/periodic backup jobs via [WorkManager] on cold start without relying on
 *    a lazily registered backup repository listener.
 */
internal object AppDataErasureCleaner {
    val NO_BACKUP_PIN_FILE_NAMES: List<String> =
        listOf(
            KeystoreVaultPinStore.ENCRYPTED_STATE_FILE_NAME,
            KeystoreVaultPinStore.WRAPPED_KEYSET_FILE_NAME,
            KeystoreFinancePinStore.ENCRYPTED_STATE_FILE_NAME,
            KeystoreFinancePinStore.WRAPPED_KEYSET_FILE_NAME,
            KeystoreLauncherAliasPreferencesStore.ENCRYPTED_STATE_FILE_NAME,
            KeystoreLauncherAliasPreferencesStore.WRAPPED_KEYSET_FILE_NAME,
        )

    fun eraseAppManagedSecurityAndBackupState(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        cancelScheduledBackupWork: (Context) -> Unit = ::cancelScheduledBackupWorkViaWorkManager,
    ) {
        if (vaultAuthSessionManager != null) {
            runCatching { vaultAuthSessionManager.clearForErasure() }
        }
        if (financeAuthSessionManager != null) {
            runCatching { financeAuthSessionManager.clearForErasure() }
        }
        runCatching {
            eraseNoBackupPinFiles(context.noBackupFilesDir)
        }
        runCatching {
            releaseAllPersistedSafUriPermissions(context.contentResolver)
        }
        runCatching {
            cancelScheduledBackupWork(context)
        }
    }

    internal fun eraseNoBackupPinFiles(noBackupDir: File?): Int {
        if (noBackupDir == null || !noBackupDir.exists()) return 0
        var deletedCount = 0
        for (fileName in NO_BACKUP_PIN_FILE_NAMES) {
            val file = File(noBackupDir, fileName)
            if (file.exists() && file.delete()) {
                deletedCount++
            }
        }
        return deletedCount
    }

    internal fun releaseAllPersistedSafUriPermissions(contentResolver: ContentResolver): Int {
        val permissions = runCatching { contentResolver.persistedUriPermissions }.getOrDefault(emptyList())
        var releasedCount = 0
        for (permission in permissions) {
            var flags = 0
            if (permission.isReadPermission) {
                flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            if (permission.isWritePermission) {
                flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            }
            if (flags != 0) {
                val released =
                    runCatching {
                        contentResolver.releasePersistableUriPermission(permission.uri, flags)
                    }.isSuccess
                if (released) {
                    releasedCount++
                }
            }
        }
        return releasedCount
    }

    internal fun cancelScheduledBackupWorkViaWorkManager(context: Context) {
        WorkManager
            .getInstance(context)
            .cancelUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME)
    }
}
