package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * Non-exported startup provider that registers the backup data-erasure hook on process cold start
 * (even before the Backup screen or Hilt backup graph is initialized) and schedules a background
 * cold-start reconciliation pass after `Application.onCreate` finishes.
 */
class BackupDataErasureInitProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val appContext = context?.applicationContext ?: context ?: return false
        // In-memory registration only: zero disk I/O or WorkManager initialization on main thread.
        BackupDataErasureCleanup.registerErasureHookIfNeeded(appContext)
        // Post to the main looper so Application.onCreate() and DI setup complete before background
        // reconciliation touches SharedPreferences or WorkManager.
        Handler(Looper.getMainLooper()).post {
            reconciliationExecutor.execute {
                runCatching {
                    BackupDataErasureCleanup.reconcileColdStartState(appContext)
                }
            }
        }
        return false
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        val reconciliationExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "backup-erasure-reconcile").apply {
                    isDaemon = true
                }
            }
    }
}
