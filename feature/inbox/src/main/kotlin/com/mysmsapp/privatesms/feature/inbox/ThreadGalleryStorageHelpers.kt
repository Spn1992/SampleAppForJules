package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.provider.OpenableColumns
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale

enum class ThreadGallerySortOrder {
    NEWEST_FIRST,
    LARGEST_FIRST,
}

data class ThreadGalleryStorageSummary(
    val totalBytes: Long = 0L,
    val photosBytes: Long = 0L,
    val photosCount: Int = 0,
    val videosBytes: Long = 0L,
    val videosCount: Int = 0,
    val audioBytes: Long = 0L,
    val audioCount: Int = 0,
    val filesBytes: Long = 0L,
    val filesCount: Int = 0,
) {
    val totalAttachmentCount: Int
        get() = photosCount + videosCount + audioCount + filesCount
}

data class GalleryPartDeleteResult(
    val deletedCount: Int = 0,
    val failedCount: Int = 0,
    val reclaimedBytes: Long = 0L,
    val blockedBySmsRole: Boolean = false,
    val deletedPartUris: Set<String> = emptySet(),
    val deletedParentMmsMessageIds: Set<String> = emptySet(),
)

internal object ThreadGalleryStorageHelpers {
    private const val BYTES_PER_KB = 1024.0
    private const val BYTES_PER_MB = BYTES_PER_KB * 1024.0
    private const val BYTES_PER_GB = BYTES_PER_MB * 1024.0
    internal const val DEFAULT_SIZE_LOOKUP_CONCURRENCY = 6
    private val PROTECTED_NON_BINARY_MIME_TYPES = setOf("text/plain", "application/smil")

    suspend fun resolveMmsPartSizeBytes(
        context: Context,
        part: ThreadMmsPart,
    ): Long? =
        withContext(Dispatchers.IO) {
            if (!isTelephonyMmsContentUri(part)) return@withContext null
            val resolver = context.contentResolver
            val descriptorSize =
                runCatching {
                    resolver.openAssetFileDescriptor(part.partUri, "r")?.use { afd ->
                        afd.length.takeIf { it >= 0L }
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (descriptorSize != null) return@withContext descriptorSize

            runCatching {
                resolver
                    .query(part.partUri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (cursor.moveToFirst() && idx >= 0 && !cursor.isNull(idx)) {
                            cursor.getLong(idx).takeIf { it >= 0L }
                        } else {
                            null
                        }
                    }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        }

    suspend fun enrichGalleryContentWithStorageSizes(
        content: ThreadGalleryContent,
        concurrencyLimit: Int = DEFAULT_SIZE_LOOKUP_CONCURRENCY,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        sizeResolver: suspend (ThreadMmsPart) -> Long?,
    ): ThreadGalleryContent {
        val semaphore = Semaphore(concurrencyLimit.coerceAtLeast(1))
        val (enrichedMedia, enrichedFiles) =
            coroutineScope {
                val mediaJobs =
                    content.media.map { item ->
                        async(ioDispatcher) {
                            val resolvedSize =
                                item.sizeBytes ?: semaphore.withPermit { sizeResolver(item.part) }
                            item.copy(sizeBytes = resolvedSize)
                        }
                    }
                val fileJobs =
                    content.files.map { item ->
                        async(ioDispatcher) {
                            val resolvedSize =
                                item.sizeBytes ?: semaphore.withPermit { sizeResolver(item.part) }
                            item.copy(sizeBytes = resolvedSize)
                        }
                    }
                mediaJobs.awaitAll() to fileJobs.awaitAll()
            }
        val summary = computeStorageSummary(media = enrichedMedia, files = enrichedFiles)
        return content.copy(
            media = enrichedMedia,
            files = enrichedFiles,
            storageSummary = summary,
        )
    }

    fun computeStorageSummary(
        media: List<ThreadGalleryMediaItem>,
        files: List<ThreadGalleryFileItem>,
    ): ThreadGalleryStorageSummary {
        var photosBytes = 0L
        var photosCount = 0
        var videosBytes = 0L
        var videosCount = 0
        var audioBytes = 0L
        var audioCount = 0
        var filesBytes = 0L
        var filesCount = 0

        for (item in media) {
            val bytes = (item.sizeBytes ?: 0L).coerceAtLeast(0L)
            if (item.isVideo) {
                videosCount++
                videosBytes += bytes
            } else {
                photosCount++
                photosBytes += bytes
            }
        }

        for (item in files) {
            val bytes = (item.sizeBytes ?: 0L).coerceAtLeast(0L)
            val normalizedMime = MmsPduStagingStore.normalizeBaseMimeType(item.part.contentType)
            if (normalizedMime.startsWith("audio/")) {
                audioCount++
                audioBytes += bytes
            } else {
                filesCount++
                filesBytes += bytes
            }
        }

        return ThreadGalleryStorageSummary(
            totalBytes = photosBytes + videosBytes + audioBytes + filesBytes,
            photosBytes = photosBytes,
            photosCount = photosCount,
            videosBytes = videosBytes,
            videosCount = videosCount,
            audioBytes = audioBytes,
            audioCount = audioCount,
            filesBytes = filesBytes,
            filesCount = filesCount,
        )
    }

    fun formatByteSize(
        bytes: Long,
        locale: Locale = Locale.getDefault(),
    ): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        return when {
            safeBytes < 1024L -> "$safeBytes B"
            safeBytes < 1024L * 1024L -> String.format(locale, "%.1f KB", safeBytes / BYTES_PER_KB)
            safeBytes < 1024L * 1024L * 1024L -> String.format(locale, "%.1f MB", safeBytes / BYTES_PER_MB)
            else -> String.format(locale, "%.2f GB", safeBytes / BYTES_PER_GB)
        }
    }

    fun sortMediaItems(
        items: List<ThreadGalleryMediaItem>,
        sortOrder: ThreadGallerySortOrder,
    ): List<ThreadGalleryMediaItem> =
        when (sortOrder) {
            ThreadGallerySortOrder.NEWEST_FIRST ->
                if (isSortedDescendingByTimestamp(items) { it.timestampEpochMs }) {
                    items
                } else {
                    items.sortedByDescending { it.timestampEpochMs }
                }
            ThreadGallerySortOrder.LARGEST_FIRST ->
                items.sortedWith(
                    compareByDescending<ThreadGalleryMediaItem> { it.sizeBytes ?: -1L }
                        .thenByDescending { it.timestampEpochMs },
                )
        }

    fun sortFileItems(
        items: List<ThreadGalleryFileItem>,
        sortOrder: ThreadGallerySortOrder,
    ): List<ThreadGalleryFileItem> =
        when (sortOrder) {
            ThreadGallerySortOrder.NEWEST_FIRST ->
                if (isSortedDescendingByTimestamp(items) { it.timestampEpochMs }) {
                    items
                } else {
                    items.sortedByDescending { it.timestampEpochMs }
                }
            ThreadGallerySortOrder.LARGEST_FIRST ->
                items.sortedWith(
                    compareByDescending<ThreadGalleryFileItem> { it.sizeBytes ?: -1L }
                        .thenByDescending { it.timestampEpochMs },
                )
        }

    /**
     * Guards part-level deletion so only `content://mms/...` binary parts are ever eligible.
     * SMS rows, `text/plain` captions, SMIL layouts, and Private Vault files are strictly excluded.
     */
    fun isSafeDeletableTelephonyMmsPart(part: ThreadMmsPart): Boolean {
        if (!isTelephonyMmsContentUri(part)) return false
        val normalizedMime = MmsPduStagingStore.normalizeBaseMimeType(part.contentType)
        if (normalizedMime.isBlank() || normalizedMime in PROTECTED_NON_BINARY_MIME_TYPES) return false
        return true
    }

    fun isTelephonyMmsContentUri(part: ThreadMmsPart): Boolean {
        val uri = part.partUri
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        if (!uri.authority.equals("mms", ignoreCase = true)) return false
        val path = uri.path.orEmpty()
        return path.contains("/part/") && !path.contains("vault", ignoreCase = true)
    }

    /**
     * Counts how many attachment-only MMS messages (no non-blank text caption) would lose all
     * remaining binary attachments if [selectedPartUris] are deleted.
     */
    fun countAffectedAttachmentOnlyMms(
        content: ThreadGalleryContent,
        selectedPartUris: Set<String>,
        hasTextCaptionByMessageId: Map<String, Boolean>,
    ): Int {
        if (selectedPartUris.isEmpty()) return 0
        val partsByMessageId = LinkedHashMap<String, MutableList<String>>()
        for (item in content.media) {
            partsByMessageId.getOrPut(item.messageId) { ArrayList() }.add(item.part.partUri.toString())
        }
        for (item in content.files) {
            partsByMessageId.getOrPut(item.messageId) { ArrayList() }.add(item.part.partUri.toString())
        }
        var affectedCount = 0
        for ((messageId, partUris) in partsByMessageId) {
            if (partUris.none { it in selectedPartUris }) continue
            val hasCaption = hasTextCaptionByMessageId[messageId] == true
            if (!hasCaption && partUris.all { it in selectedPartUris }) {
                affectedCount++
            }
        }
        return affectedCount
    }

    fun pruneDeletedPartsFromRecords(
        records: List<ThreadSmsRecord>,
        deletedPartUris: Set<String>,
        deletedParentMmsMessageIds: Set<String> = emptySet(),
    ): List<ThreadSmsRecord> {
        if (deletedPartUris.isEmpty() && deletedParentMmsMessageIds.isEmpty()) return records
        return records.mapNotNull { record ->
            if (record.stableMessageId in deletedParentMmsMessageIds) {
                null
            } else if (!record.isMms || record.mmsParts.isEmpty()) {
                record
            } else {
                val remainingParts = record.mmsParts.filterNot { it.partUri.toString() in deletedPartUris }
                if (remainingParts.size == record.mmsParts.size) {
                    record
                } else {
                    record.copy(mmsParts = remainingParts)
                }
            }
        }
    }
}

private inline fun <T> isSortedDescendingByTimestamp(
    items: List<T>,
    timestampSelector: (T) -> Long,
): Boolean {
    for (index in 1 until items.size) {
        if (timestampSelector(items[index - 1]) < timestampSelector(items[index])) {
            return false
        }
    }
    return true
}
