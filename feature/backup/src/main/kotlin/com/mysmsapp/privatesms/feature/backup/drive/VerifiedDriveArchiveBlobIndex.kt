package com.mysmsapp.privatesms.feature.backup.drive

import android.content.SharedPreferences
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class VerifiedDriveArchiveBlobEntry(
    val scopeMode: DriveSyncScopeMode,
    val fileId: String,
    val md5Checksum: String,
    val sizeBytes: Long,
    val referencedBlobStorageIds: Set<String>,
) {
    fun matches(archive: DriveRemoteArchive): Boolean {
        val remoteMd5 = archive.md5Checksum?.trim()
        val remoteSize = archive.sizeBytes
        if (remoteMd5.isNullOrBlank() || remoteSize == null || remoteSize < 0L) return false
        if (md5Checksum.isBlank() || sizeBytes < 0L) return false
        return scopeMode == archive.scopeMode &&
            fileId == archive.fileId &&
            sizeBytes == remoteSize &&
            md5Checksum.equals(remoteMd5, ignoreCase = true)
    }
}

interface VerifiedDriveArchiveBlobIndex {
    fun getEntries(scopeMode: DriveSyncScopeMode): Map<String, VerifiedDriveArchiveBlobEntry>

    fun put(entry: VerifiedDriveArchiveBlobEntry)

    fun retainOnly(
        scopeMode: DriveSyncScopeMode,
        retainedFileIds: Set<String>,
    )

    fun remove(
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    )

    fun clear()

    companion object {
        const val MAX_CACHED_ARCHIVE_ENTRIES = 64
        const val MAX_BLOB_IDS_PER_ARCHIVE_ENTRY = 20_000
    }
}

private data class VerifiedArchiveCacheKey(
    val scopeMode: DriveSyncScopeMode,
    val fileId: String,
)

internal fun sanitizeVerifiedArchiveEntry(entry: VerifiedDriveArchiveBlobEntry): VerifiedDriveArchiveBlobEntry? {
    val trimmedFileId = entry.fileId.trim()
    val normalizedMd5 = entry.md5Checksum.trim().lowercase()
    if (trimmedFileId.isEmpty() || normalizedMd5.isEmpty() || entry.sizeBytes < 0L) {
        return null
    }
    if (entry.referencedBlobStorageIds.size > VerifiedDriveArchiveBlobIndex.MAX_BLOB_IDS_PER_ARCHIVE_ENTRY) {
        return null
    }
    val normalizedBlobIds =
        entry.referencedBlobStorageIds
            .asSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toCollection(LinkedHashSet())
    return VerifiedDriveArchiveBlobEntry(
        scopeMode = entry.scopeMode,
        fileId = trimmedFileId,
        md5Checksum = normalizedMd5,
        sizeBytes = entry.sizeBytes,
        referencedBlobStorageIds = normalizedBlobIds,
    )
}

internal fun buildPreResolvedShasFromCache(
    index: VerifiedDriveArchiveBlobIndex?,
    scopeMode: DriveSyncScopeMode,
    retainedArchives: List<DriveRemoteArchive>,
): Map<String, Set<String>> {
    if (index == null || retainedArchives.isEmpty()) return emptyMap()
    val cachedByFileId = index.getEntries(scopeMode)
    if (cachedByFileId.isEmpty()) return emptyMap()
    val resolved = HashMap<String, Set<String>>(retainedArchives.size)
    for (archive in retainedArchives) {
        val cached = cachedByFileId[archive.fileId] ?: continue
        if (cached.matches(archive)) {
            resolved[archive.fileId] = cached.referencedBlobStorageIds
        }
    }
    return resolved
}

internal fun persistVerifiedArchiveToIndex(
    index: VerifiedDriveArchiveBlobIndex?,
    scopeMode: DriveSyncScopeMode,
    archive: DriveRemoteArchive,
    referencedBlobStorageIds: Set<String>,
) {
    if (index == null) return
    val md5 = archive.md5Checksum?.trim()
    val sizeBytes = archive.sizeBytes
    if (md5.isNullOrBlank() || sizeBytes == null || sizeBytes < 0L) return
    index.put(
        VerifiedDriveArchiveBlobEntry(
            scopeMode = scopeMode,
            fileId = archive.fileId,
            md5Checksum = md5,
            sizeBytes = sizeBytes,
            referencedBlobStorageIds = referencedBlobStorageIds,
        ),
    )
}

class InMemoryVerifiedDriveArchiveBlobIndex(
    private val maxEntries: Int = VerifiedDriveArchiveBlobIndex.MAX_CACHED_ARCHIVE_ENTRIES,
) : VerifiedDriveArchiveBlobIndex {
    init {
        require(maxEntries >= 1) { "maxEntries must be >= 1" }
    }

    private val lock = Any()
    private val entries = LinkedHashMap<VerifiedArchiveCacheKey, VerifiedDriveArchiveBlobEntry>()

    override fun getEntries(scopeMode: DriveSyncScopeMode): Map<String, VerifiedDriveArchiveBlobEntry> =
        synchronized(lock) {
            entries.values
                .filter { it.scopeMode == scopeMode }
                .associateBy { it.fileId }
        }

    override fun put(entry: VerifiedDriveArchiveBlobEntry) {
        val sanitized = sanitizeVerifiedArchiveEntry(entry) ?: return
        synchronized(lock) {
            val key = VerifiedArchiveCacheKey(sanitized.scopeMode, sanitized.fileId)
            entries.remove(key)
            entries[key] = sanitized
            while (entries.size > maxEntries) {
                val oldestKey =
                    entries.entries
                        .iterator()
                        .next()
                        .key
                entries.remove(oldestKey)
            }
        }
    }

    override fun retainOnly(
        scopeMode: DriveSyncScopeMode,
        retainedFileIds: Set<String>,
    ) {
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val current = iterator.next()
                if (current.key.scopeMode == scopeMode && current.key.fileId !in retainedFileIds) {
                    iterator.remove()
                }
            }
        }
    }

    override fun remove(
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ) {
        synchronized(lock) {
            entries.remove(VerifiedArchiveCacheKey(scopeMode, fileId))
        }
    }

    override fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }
}

internal class SharedPrefsVerifiedDriveArchiveBlobIndex(
    private val prefsProvider: () -> SharedPreferences,
    private val prefsKey: String,
    private val json: Json,
    private val maxEntries: Int = VerifiedDriveArchiveBlobIndex.MAX_CACHED_ARCHIVE_ENTRIES,
) : VerifiedDriveArchiveBlobIndex {
    init {
        require(maxEntries >= 1) { "maxEntries must be >= 1" }
    }

    private val lock = Any()

    override fun getEntries(scopeMode: DriveSyncScopeMode): Map<String, VerifiedDriveArchiveBlobEntry> =
        synchronized(lock) {
            loadEntriesLocked()
                .values
                .filter { it.scopeMode == scopeMode }
                .associateBy { it.fileId }
        }

    override fun put(entry: VerifiedDriveArchiveBlobEntry) {
        val sanitized = sanitizeVerifiedArchiveEntry(entry) ?: return
        synchronized(lock) {
            val current = loadEntriesLocked()
            val key = VerifiedArchiveCacheKey(sanitized.scopeMode, sanitized.fileId)
            current.remove(key)
            current[key] = sanitized
            while (current.size > maxEntries) {
                val oldestKey =
                    current.entries
                        .iterator()
                        .next()
                        .key
                current.remove(oldestKey)
            }
            saveEntriesLocked(current)
        }
    }

    override fun retainOnly(
        scopeMode: DriveSyncScopeMode,
        retainedFileIds: Set<String>,
    ) {
        synchronized(lock) {
            val current = loadEntriesLocked()
            var removedAny = false
            val iterator = current.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.scopeMode == scopeMode && entry.key.fileId !in retainedFileIds) {
                    iterator.remove()
                    removedAny = true
                }
            }
            if (removedAny) {
                saveEntriesLocked(current)
            }
        }
    }

    override fun remove(
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ) {
        synchronized(lock) {
            val current = loadEntriesLocked()
            if (current.remove(VerifiedArchiveCacheKey(scopeMode, fileId)) != null) {
                saveEntriesLocked(current)
            }
        }
    }

    override fun clear() {
        synchronized(lock) {
            prefsProvider().edit { remove(prefsKey) }
        }
    }

    private fun loadEntriesLocked(): LinkedHashMap<VerifiedArchiveCacheKey, VerifiedDriveArchiveBlobEntry> {
        val raw = prefsProvider().getString(prefsKey, null) ?: return LinkedHashMap()
        val decoded =
            runCatching { json.decodeFromString<List<VerifiedDriveArchiveBlobEntry>>(raw) }
                .getOrDefault(emptyList())
        val map = LinkedHashMap<VerifiedArchiveCacheKey, VerifiedDriveArchiveBlobEntry>(decoded.size)
        for (entry in decoded) {
            val sanitized = sanitizeVerifiedArchiveEntry(entry) ?: continue
            map[VerifiedArchiveCacheKey(sanitized.scopeMode, sanitized.fileId)] = sanitized
        }
        return map
    }

    private fun saveEntriesLocked(entries: LinkedHashMap<VerifiedArchiveCacheKey, VerifiedDriveArchiveBlobEntry>) {
        val list = entries.values.toList()
        prefsProvider().edit {
            if (list.isEmpty()) {
                remove(prefsKey)
            } else {
                putString(prefsKey, json.encodeToString(list))
            }
        }
    }
}
