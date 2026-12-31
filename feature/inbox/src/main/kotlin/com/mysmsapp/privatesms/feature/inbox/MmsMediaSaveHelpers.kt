@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.inbox

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.Context
import android.content.OperationApplicationException
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.RemoteException
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.core.content.contentValuesOf
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal sealed interface MmsMediaSaveResult {
    data class Success(
        val displayName: String,
        val destinationLabel: String,
    ) : MmsMediaSaveResult

    data class Error(
        val message: String,
    ) : MmsMediaSaveResult
}

internal data class MmsMediaBatchSaveResult(
    val savedCount: Int,
    val failedCount: Int,
    val errorMessage: String? = null,
    val cancelled: Boolean = false,
)

internal data class MmsMediaStoreDestination(
    val collectionUri: Uri,
    val relativePath: String,
    val destinationLabel: String,
)

internal fun resolveSaveFilename(
    rawFilename: String?,
    normalizedMime: String,
    nowEpochMs: Long = System.currentTimeMillis(),
): String {
    val sanitized =
        rawFilename
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.replace(UNSAFE_FILENAME_REGEX, "_")
            ?.trim(' ', '.', '_')
            .orEmpty()
    val extension = resolveExtensionForMimeType(normalizedMime)
    if (sanitized.isBlank()) {
        val prefix = friendlyMediaTypeLabel(normalizedMime).replace(' ', '_')
        return "mms_${prefix}_$nowEpochMs.$extension"
    }
    return if (sanitized.contains('.') && sanitized.substringAfterLast('.').isNotBlank()) {
        sanitized
    } else {
        "$sanitized.$extension"
    }
}

internal fun resolveExtensionForMimeType(normalizedMime: String): String {
    val fromMap =
        runCatching {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(normalizedMime)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    if (fromMap != null) return fromMap.lowercase(Locale.ROOT)
    return MIME_EXTENSION_FALLBACKS[normalizedMime.lowercase(Locale.ROOT)] ?: "bin"
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun resolveMediaStoreDestination(
    normalizedMime: String,
    context: Context? = null,
): MmsMediaStoreDestination =
    when {
        normalizedMime.startsWith("image/") ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_PICTURES,
                destinationLabel = context?.getString(R.string.inbox_media_save_destination_gallery) ?: "Gallery",
            )
        normalizedMime.startsWith("video/") ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_MOVIES,
                destinationLabel = context?.getString(R.string.inbox_media_save_destination_gallery) ?: "Gallery",
            )
        normalizedMime.startsWith("audio/") ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_MUSIC,
                destinationLabel = context?.getString(R.string.inbox_media_save_destination_music) ?: "Music",
            )
        else ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_DOWNLOADS,
                destinationLabel = context?.getString(R.string.inbox_media_save_destination_downloads) ?: "Downloads",
            )
    }

/**
 * Saves an MMS part on [Dispatchers.IO] into [MediaStore] on API 29+ using `IS_PENDING`,
 * deleting the incomplete row on failure.
 */
internal suspend fun saveMmsMediaToDevice(
    context: Context,
    part: ThreadMmsPart,
): MmsMediaSaveResult {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_use_picker))
    }
    val normalizedMime =
        MmsPduStagingStore.normalizeBaseMimeType(part.contentType).ifBlank { "application/octet-stream" }
    val destination = resolveMediaStoreDestination(normalizedMime, context)
    val displayName = resolveSaveFilename(part.filename, normalizedMime)

    return withContext(Dispatchers.IO) {
        insertAndCopyToMediaStore(
            context = context,
            sourceUri = part.partUri,
            destination = destination,
            displayName = displayName,
            normalizedMime = normalizedMime,
        )
    }
}

/**
 * Exports all selected MMS parts sequentially on [Dispatchers.IO] into [MediaStore] on API 29+,
 * ensuring incomplete rows are cleaned up on per-item failure and reporting saved/failed counts.
 */
internal suspend fun saveMmsMediaBatchToDevice(
    context: Context,
    parts: List<ThreadMmsPart>,
    saveSingle: suspend (Context, ThreadMmsPart) -> MmsMediaSaveResult = ::saveMmsMediaToDevice,
): MmsMediaBatchSaveResult {
    if (parts.isEmpty()) {
        return MmsMediaBatchSaveResult(savedCount = 0, failedCount = 0)
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return MmsMediaBatchSaveResult(
            savedCount = 0,
            failedCount = parts.size,
            errorMessage = context.getString(R.string.inbox_media_save_error_use_picker),
        )
    }
    return withContext(Dispatchers.IO) {
        var savedCount = 0
        var failedCount = 0
        var firstError: String? = null
        for (part in parts) {
            val result =
                try {
                    saveSingle(context, part)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: IOException) {
                    MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_file_unavailable))
                } catch (_: SecurityException) {
                    MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_access_denied))
                } catch (_: IllegalArgumentException) {
                    MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_generic))
                }
            when (result) {
                is MmsMediaSaveResult.Success -> savedCount++
                is MmsMediaSaveResult.Error -> {
                    failedCount++
                    if (firstError == null) firstError = result.message
                }
            }
        }
        MmsMediaBatchSaveResult(
            savedCount = savedCount,
            failedCount = failedCount,
            errorMessage = firstError,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun insertAndCopyToMediaStore(
    context: Context,
    sourceUri: Uri,
    destination: MmsMediaStoreDestination,
    displayName: String,
    normalizedMime: String,
): MmsMediaSaveResult {
    val resolver = context.contentResolver
    val values =
        contentValuesOf(
            MediaStore.MediaColumns.DISPLAY_NAME to displayName,
            MediaStore.MediaColumns.MIME_TYPE to normalizedMime,
            MediaStore.MediaColumns.RELATIVE_PATH to destination.relativePath,
            MediaStore.MediaColumns.IS_PENDING to 1,
        )
    var insertedUri: Uri? = null
    return try {
        insertedUri =
            resolver.insert(destination.collectionUri, values)
                ?: return MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_unavailable_now))
        copyStreamsOrThrow(resolver, sourceUri, insertedUri)
        val finalizeValues = contentValuesOf(MediaStore.MediaColumns.IS_PENDING to 0)
        resolver.update(insertedUri, finalizeValues, null, null)
        MmsMediaSaveResult.Success(displayName = displayName, destinationLabel = destination.destinationLabel)
    } catch (_: IOException) {
        deletePendingRow(resolver, insertedUri)
        MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_file_unavailable))
    } catch (_: SecurityException) {
        deletePendingRow(resolver, insertedUri)
        MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_access_denied))
    } catch (_: IllegalArgumentException) {
        deletePendingRow(resolver, insertedUri)
        MmsMediaSaveResult.Error(context.getString(R.string.inbox_media_save_error_generic))
    }
}

private fun copyStreamsOrThrow(
    resolver: ContentResolver,
    sourceUri: Uri,
    destinationUri: Uri,
) {
    val input =
        resolver.openInputStream(sourceUri)
            ?: throw IOException("Unable to read source attachment stream")
    input.use { source ->
        val output =
            resolver.openOutputStream(destinationUri)
                ?: throw IOException("Unable to open destination MediaStore stream")
        output.use { sink ->
            source.copyTo(sink)
            sink.flush()
        }
    }
}

private fun deletePendingRow(
    resolver: ContentResolver,
    uri: Uri?,
) {
    if (uri != null) {
        runCatching { resolver.delete(uri, null, null) }
    }
}

internal const val DEFAULT_MMS_DELETE_BATCH_CHUNK_SIZE = 50
internal const val TELEPHONY_MMS_AUTHORITY = "mms"

internal fun applyMmsDeleteBatch(
    contentResolver: ContentResolver,
    uris: List<Uri>,
): IntArray {
    if (uris.isEmpty()) return IntArray(0)
    val operations =
        ArrayList<ContentProviderOperation>(uris.size).apply {
            for (uri in uris) {
                add(ContentProviderOperation.newDelete(uri).build())
            }
        }
    val results = contentResolver.applyBatch(TELEPHONY_MMS_AUTHORITY, operations)
    return IntArray(uris.size) { index -> results.getOrNull(index)?.count ?: 0 }
}

internal suspend fun deleteMmsUrisInBatches(
    uris: List<Uri>,
    batchChunkSize: Int = DEFAULT_MMS_DELETE_BATCH_CHUNK_SIZE,
    deleteBatchByUris: (suspend (List<Uri>) -> IntArray)? = null,
    deleteSingleByUri: suspend (Uri) -> Int,
): IntArray {
    if (uris.isEmpty()) return IntArray(0)
    val effectiveChunkSize = batchChunkSize.coerceAtLeast(1)
    val results = IntArray(uris.size)
    var offset = 0
    while (offset < uris.size) {
        val end = minOf(offset + effectiveChunkSize, uris.size)
        val chunk = uris.subList(offset, end)
        val chunkCounts =
            deleteMmsUriChunkWithFallback(
                chunk = chunk,
                deleteBatchByUris = deleteBatchByUris,
                deleteSingleByUri = deleteSingleByUri,
            )
        chunkCounts.copyInto(results, destinationOffset = offset)
        offset = end
    }
    return results
}

private suspend fun deleteMmsUriChunkWithFallback(
    chunk: List<Uri>,
    deleteBatchByUris: (suspend (List<Uri>) -> IntArray)?,
    deleteSingleByUri: suspend (Uri) -> Int,
): IntArray {
    if (deleteBatchByUris != null) {
        val batchCounts =
            try {
                val counts = deleteBatchByUris(chunk)
                if (counts.size == chunk.size) counts else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: OperationApplicationException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            } catch (_: RemoteException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        if (batchCounts != null) return batchCounts
    }
    return IntArray(chunk.size) { index ->
        runCatching { deleteSingleByUri(chunk[index]) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(0)
    }
}

@Suppress("LongParameterList")
internal suspend fun deleteSafeGalleryPartsOnIo(
    parts: List<ThreadMmsPart>,
    sizeByUri: Map<String, Long>,
    ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    batchChunkSize: Int = DEFAULT_MMS_DELETE_BATCH_CHUNK_SIZE,
    deletePartsBatchByUris: (suspend (List<Uri>) -> IntArray)? = null,
    deletePartByUri: suspend (Uri) -> Int,
): Triple<Set<String>, Int, Long> =
    withContext(ioDispatcher) {
        val deleted = LinkedHashSet<String>()
        var failed = 0
        var reclaimed = 0L
        val safeParts = ArrayList<ThreadMmsPart>(parts.size)
        for (part in parts) {
            if (!ThreadGalleryStorageHelpers.isSafeDeletableTelephonyMmsPart(part)) {
                failed++
            } else {
                safeParts.add(part)
            }
        }
        if (safeParts.isNotEmpty()) {
            val deletedCounts =
                deleteMmsUrisInBatches(
                    uris = safeParts.map { it.partUri },
                    batchChunkSize = batchChunkSize,
                    deleteBatchByUris = deletePartsBatchByUris,
                    deleteSingleByUri = deletePartByUri,
                )
            for (index in safeParts.indices) {
                if (deletedCounts[index] > 0) {
                    val key = safeParts[index].partUri.toString()
                    deleted += key
                    reclaimed += sizeByUri[key] ?: 0L
                } else {
                    failed++
                }
            }
        }
        Triple(deleted, failed, reclaimed)
    }

/**
 * Copies an MMS part stream to a user-chosen document [destinationUri] on [Dispatchers.IO]
 * (used on API 26–28 via `ActivityResultContracts.CreateDocument`).
 */
internal suspend fun copyMmsPartToUri(
    context: Context,
    sourceUri: Uri,
    destinationUri: Uri,
): String? =
    withContext(Dispatchers.IO) {
        try {
            copyStreamsOrThrow(context.contentResolver, sourceUri, destinationUri)
            null
        } catch (_: IOException) {
            context.getString(R.string.inbox_media_save_error_file_unavailable)
        } catch (_: SecurityException) {
            context.getString(R.string.inbox_media_save_error_access_denied)
        } catch (_: IllegalArgumentException) {
            context.getString(R.string.inbox_media_save_error_generic)
        }
    }

/**
 * Exports a single MMS part to a SAF [destinationUri] (API 26–28) and reports a [MmsMediaBatchSaveResult].
 */
internal suspend fun exportSingleMmsPartToUri(
    context: Context,
    part: ThreadMmsPart,
    destinationUri: Uri,
): MmsMediaBatchSaveResult {
    val error = copyMmsPartToUri(context, part.partUri, destinationUri)
    return if (error == null) {
        MmsMediaBatchSaveResult(savedCount = 1, failedCount = 0)
    } else {
        MmsMediaBatchSaveResult(savedCount = 0, failedCount = 1, errorMessage = error)
    }
}

/**
 * Streams multiple MMS parts into a single ZIP archive at [destinationUri] on [Dispatchers.IO]
 * using an 8 KB buffer and deduplicated entry filenames (used on API 26–28 via `CreateDocument`).
 */
internal suspend fun exportMmsPartsToZipUri(
    context: Context,
    parts: List<ThreadMmsPart>,
    destinationUri: Uri,
): MmsMediaBatchSaveResult {
    if (parts.isEmpty()) {
        return MmsMediaBatchSaveResult(savedCount = 0, failedCount = 0)
    }
    return withContext(Dispatchers.IO) {
        ZipExportHelper.writePartsToZip(context, parts, destinationUri)
    }
}

private object ZipExportHelper {
    fun writePartsToZip(
        context: Context,
        parts: List<ThreadMmsPart>,
        destinationUri: Uri,
    ): MmsMediaBatchSaveResult {
        val rawOutput =
            context.contentResolver.openOutputStream(destinationUri)
                ?: return MmsMediaBatchSaveResult(
                    savedCount = 0,
                    failedCount = parts.size,
                    errorMessage = context.getString(R.string.inbox_media_save_error_unavailable_now),
                )
        val session = ZipWriteSession(context = context, expectedCount = parts.size)
        return try {
            ZipOutputStream(BufferedOutputStream(rawOutput)).use { zipOut ->
                session.writeAll(parts, zipOut)
                zipOut.flush()
            }
            session.toResult()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            session.toFailureResult(parts.size, context.getString(R.string.inbox_media_save_error_file_unavailable))
        } catch (_: SecurityException) {
            session.toFailureResult(parts.size, context.getString(R.string.inbox_media_save_error_access_denied))
        } catch (_: IllegalArgumentException) {
            session.toFailureResult(parts.size, context.getString(R.string.inbox_media_save_error_generic))
        }
    }

    private class ZipWriteSession(
        private val context: Context,
        expectedCount: Int,
    ) {
        private val usedNames = HashSet<String>(expectedCount)
        private val buffer = ByteArray(ZIP_STREAM_BUFFER_BYTES)
        private var savedCount = 0
        private var failedCount = 0
        private var firstError: String? = null

        fun writeAll(
            parts: List<ThreadMmsPart>,
            zipOut: ZipOutputStream,
        ) {
            for ((index, part) in parts.withIndex()) {
                val error = writeSinglePart(part, index, zipOut)
                if (error == null) {
                    savedCount++
                } else {
                    failedCount++
                    if (firstError == null) firstError = error
                }
            }
        }

        fun toResult(): MmsMediaBatchSaveResult =
            MmsMediaBatchSaveResult(savedCount = savedCount, failedCount = failedCount, errorMessage = firstError)

        fun toFailureResult(
            totalParts: Int,
            fallbackError: String,
        ): MmsMediaBatchSaveResult =
            MmsMediaBatchSaveResult(
                savedCount = savedCount,
                failedCount = (totalParts - savedCount).coerceAtLeast(1),
                errorMessage = firstError ?: fallbackError,
            )

        private fun writeSinglePart(
            part: ThreadMmsPart,
            index: Int,
            zipOut: ZipOutputStream,
        ): String? {
            val normalizedMime =
                MmsPduStagingStore.normalizeBaseMimeType(part.contentType).ifBlank { "application/octet-stream" }
            val baseFilename = resolveSaveFilename(part.filename, normalizedMime, nowEpochMs = index.toLong() + 1L)
            val entryName = deduplicateZipEntryName(baseFilename)
            return try {
                streamPartIntoEntry(part.partUri, entryName, zipOut)
                null
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IOException) {
                context.getString(R.string.inbox_media_save_error_file_unavailable)
            } catch (_: SecurityException) {
                context.getString(R.string.inbox_media_save_error_access_denied)
            } catch (_: IllegalArgumentException) {
                context.getString(R.string.inbox_media_save_error_generic)
            }
        }

        private fun streamPartIntoEntry(
            partUri: Uri,
            entryName: String,
            zipOut: ZipOutputStream,
        ) {
            val input =
                context.contentResolver.openInputStream(partUri)
                    ?: throw IOException("Unable to open MMS part stream")
            input.use { source ->
                zipOut.putNextEntry(ZipEntry(entryName))
                copyStream(source, zipOut)
                zipOut.closeEntry()
            }
        }

        private fun copyStream(
            source: java.io.InputStream,
            zipOut: ZipOutputStream,
        ) {
            var bytesRead = source.read(buffer)
            while (bytesRead >= 0) {
                if (bytesRead > 0) zipOut.write(buffer, 0, bytesRead)
                bytesRead = source.read(buffer)
            }
        }

        private fun deduplicateZipEntryName(candidate: String): String {
            if (usedNames.add(candidate.lowercase(Locale.ROOT))) return candidate
            val dotIndex = candidate.lastIndexOf('.')
            val stem = if (dotIndex > 0) candidate.substring(0, dotIndex) else candidate
            val ext = if (dotIndex > 0) candidate.substring(dotIndex) else ""
            var suffix = 2
            while (true) {
                val next = "$stem ($suffix)$ext"
                if (usedNames.add(next.lowercase(Locale.ROOT))) return next
                suffix++
            }
        }
    }
}

private const val ZIP_STREAM_BUFFER_BYTES = 8 * 1024

private val UNSAFE_FILENAME_REGEX = Regex("[^A-Za-z0-9._-]+")
private val MIME_EXTENSION_FALLBACKS =
    mapOf(
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/gif" to "gif",
        "video/mp4" to "mp4",
        "video/3gpp" to "3gp",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "audio/ogg" to "ogg",
        "audio/amr" to "amr",
        "text/x-vcard" to "vcf",
        "text/vcard" to "vcf",
        "application/pdf" to "pdf",
    )

internal inline fun launchLegacySingleMmsSave(
    part: ThreadMmsPart,
    setPendingPart: (ThreadMmsPart?) -> Unit,
    launchDocumentPicker: (String) -> Unit,
    pickerUnavailableMessage: String,
    onLaunchFailed: (String) -> Unit,
): ActivityLaunchResult {
    setPendingPart(part)
    val normalizedMime = MmsPduStagingStore.normalizeBaseMimeType(part.contentType)
    val result =
        SafeActivityLauncher.launchActivityResult {
            launchDocumentPicker(resolveSaveFilename(part.filename, normalizedMime))
        }
    if (!result.isSuccess) {
        setPendingPart(null)
        onLaunchFailed(pickerUnavailableMessage)
    }
    return result
}

@Suppress("LongParameterList")
internal suspend fun launchLegacyBatchMmsExport(
    parts: List<ThreadMmsPart>,
    getPendingDeferred: () -> CompletableDeferred<Uri?>?,
    setPendingDeferred: (CompletableDeferred<Uri?>?) -> Unit,
    launchSinglePicker: (String) -> Unit,
    launchZipPicker: (String) -> Unit,
    pickerUnavailableMessage: String,
    exportSingle: suspend (ThreadMmsPart, Uri) -> MmsMediaBatchSaveResult,
    exportZip: suspend (List<ThreadMmsPart>, Uri) -> MmsMediaBatchSaveResult,
    nowEpochMs: Long = System.currentTimeMillis(),
): MmsMediaBatchSaveResult {
    val deferred = CompletableDeferred<Uri?>()
    getPendingDeferred()?.cancel()
    setPendingDeferred(deferred)
    val launchResult =
        if (parts.size == 1) {
            val singlePart = parts.first()
            val normalizedMime =
                MmsPduStagingStore.normalizeBaseMimeType(singlePart.contentType).ifBlank { "application/octet-stream" }
            val suggestedFilename = resolveSaveFilename(singlePart.filename, normalizedMime, nowEpochMs = nowEpochMs)
            SafeActivityLauncher.launchActivityResult {
                launchSinglePicker(suggestedFilename)
            }
        } else {
            SafeActivityLauncher.launchActivityResult {
                launchZipPicker("attachments_$nowEpochMs.zip")
            }
        }
    if (!launchResult.isSuccess) {
        if (getPendingDeferred() === deferred) {
            setPendingDeferred(null)
        }
        deferred.complete(null)
        return MmsMediaBatchSaveResult(
            savedCount = 0,
            failedCount = parts.size,
            errorMessage = pickerUnavailableMessage,
            cancelled = false,
        )
    }
    val destinationUri = deferred.await()
    if (destinationUri == null) {
        return MmsMediaBatchSaveResult(savedCount = 0, failedCount = 0, cancelled = true)
    }
    return if (parts.size == 1) {
        exportSingle(parts.first(), destinationUri)
    } else {
        exportZip(parts, destinationUri)
    }
}
