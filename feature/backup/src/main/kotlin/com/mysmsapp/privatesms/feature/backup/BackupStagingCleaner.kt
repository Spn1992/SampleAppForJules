package com.mysmsapp.privatesms.feature.backup

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files

/**
 * Best-effort zero-wipe and deletion utility for temporary backup/restore staging files,
 * including asynchronous startup cleanup of orphaned `verified-restore-*` and `*.part-*`
 * artifacts left behind by process death (`SIGKILL`).
 */
object BackupStagingCleaner {

    private const val ZERO_WIPE_CHUNK_BYTES = 65_536
    const val VERIFIED_RESTORE_PREFIX = "verified-restore-"
    const val CIPHERTEXT_CACHE_PREFIX = "ciphertext-cache-"
    const val PART_INFIX = ".part-"
    const val PART_SUFFIX = ".part"

    fun isOrphanedStagingFileName(fileName: String): Boolean =
        fileName.startsWith(VERIFIED_RESTORE_PREFIX) ||
            fileName.startsWith(CIPHERTEXT_CACHE_PREFIX) ||
            fileName.contains(PART_INFIX) ||
            fileName.endsWith(PART_SUFFIX)

    fun sweepDirectories(directories: Iterable<File>): Int {
        var deletedCount = 0
        for (root in directories) {
            deletedCount += sweepDirectory(root)
        }
        return deletedCount
    }

    fun sweepDirectory(root: File): Int {
        if (!root.exists() || !root.isDirectory) return 0
        var deletedCount = 0
        val candidates = root.walkTopDown()
            .onEnter { dir ->
                runCatching { !Files.isSymbolicLink(dir.toPath()) }.getOrDefault(false)
            }
            .filter { file ->
                file.isFile &&
                    runCatching { !Files.isSymbolicLink(file.toPath()) }.getOrDefault(false) &&
                    isOrphanedStagingFileName(file.name)
            }
            .toList()

        for (candidate in candidates) {
            if (secureZeroWipeAndDelete(candidate)) {
                deletedCount++
            }
        }
        return deletedCount
    }

    fun secureZeroWipeAndDelete(file: File): Boolean {
        if (!file.exists()) return false
        try {
            val length = file.length()
            if (length > 0L) {
                val zeros = ByteArray(minOf(length, ZERO_WIPE_CHUNK_BYTES.toLong()).toInt())
                RandomAccessFile(file, "rws").use { raf ->
                    var remaining = length
                    while (remaining > 0L) {
                        val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, toWrite)
                        remaining -= toWrite
                    }
                    runCatching { raf.fd.sync() }
                }
            }
        } catch (_: IOException) {
            // Best-effort overwrite before unlink on flash filesystems (documented in SECURITY.md).
        } finally {
            file.delete()
        }
        return !file.exists()
    }
}
