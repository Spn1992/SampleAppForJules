package com.mysmsapp.privatesms.feature.backup.viewer

import java.io.File
import java.util.UUID

/**
 * Manages the app-private cache directory and immediate file deletion for ephemeral encrypted
 * SQLCipher backup archive viewer databases (`db`, `-wal`, `-shm`, `-journal`).
 */
object BackupArchiveViewerCacheCleaner {
    const val ARCHIVE_VIEWER_CACHE_DIR: String = "archive_viewer"
    const val ARCHIVE_VIEWER_DB_PREFIX: String = "backup-viewer-"
    private const val DB_SUFFIX: String = ".db"

    fun viewerCacheDirectory(cacheRoot: File): File = File(cacheRoot, ARCHIVE_VIEWER_CACHE_DIR).apply { mkdirs() }

    fun newEphemeralDatabaseFile(cacheRoot: File): File {
        val dir = viewerCacheDirectory(cacheRoot)
        return File(dir, "$ARCHIVE_VIEWER_DB_PREFIX${UUID.randomUUID()}$DB_SUFFIX")
    }

    /**
     * Immediately deletes the ephemeral SQLCipher database file and its SQLite sidecar files
     * (`-wal`, `-shm`, `-journal`).
     */
    fun deleteDatabaseFiles(dbFile: File): Int {
        val candidates =
            listOf(
                dbFile,
                File("${dbFile.path}-wal"),
                File("${dbFile.path}-shm"),
                File("${dbFile.path}-journal"),
            )
        var deleted = 0
        for (file in candidates) {
            if (file.exists() && file.delete()) {
                deleted++
            }
        }
        val parent = dbFile.parentFile
        if (parent != null && parent.name == ARCHIVE_VIEWER_CACHE_DIR && parent.listFiles().isNullOrEmpty()) {
            parent.delete()
        }
        return deleted
    }

    /**
     * Sweeps all stale archive viewer database files under [cacheRoot] (e.g., after an unexpected
     * process crash or forced stop).
     */
    fun sweepStaleViewerCaches(cacheRoot: File): Int {
        if (!cacheRoot.exists() || !cacheRoot.isDirectory) return 0
        var deletedCount = 0
        val viewerDir = File(cacheRoot, ARCHIVE_VIEWER_CACHE_DIR)
        if (viewerDir.exists() && viewerDir.isDirectory) {
            viewerDir
                .walkBottomUp()
                .forEach { entry ->
                    if (entry.delete() && entry != viewerDir) {
                        deletedCount++
                    }
                }
        }
        cacheRoot
            .walkTopDown()
            .filter { it.isFile && it.name.startsWith(ARCHIVE_VIEWER_DB_PREFIX) }
            .forEach { file ->
                if (file.delete()) {
                    deletedCount++
                }
            }
        return deletedCount
    }
}
