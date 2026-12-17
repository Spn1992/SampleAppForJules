package com.mysmsapp.privatesms.feature.inbox

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

internal sealed interface MmsMediaSaveResult {
    data class Success(
        val displayName: String,
        val destinationLabel: String,
    ) : MmsMediaSaveResult

    data class Error(
        val message: String,
    ) : MmsMediaSaveResult
}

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
internal fun resolveMediaStoreDestination(normalizedMime: String): MmsMediaStoreDestination =
    when {
        normalizedMime.startsWith("image/") ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_PICTURES,
                destinationLabel = "Gallery",
            )
        normalizedMime.startsWith("video/") ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_MOVIES,
                destinationLabel = "Gallery",
            )
        normalizedMime.startsWith("audio/") ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_MUSIC,
                destinationLabel = "Music",
            )
        else ->
            MmsMediaStoreDestination(
                collectionUri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relativePath = Environment.DIRECTORY_DOWNLOADS,
                destinationLabel = "Downloads",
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
        return MmsMediaSaveResult.Error("Use the file picker to choose where to save this attachment.")
    }
    val normalizedMime =
        MmsPduStagingStore.normalizeBaseMimeType(part.contentType).ifBlank { "application/octet-stream" }
    val destination = resolveMediaStoreDestination(normalizedMime)
    val displayName = resolveSaveFilename(part.filename, normalizedMime)

    return withContext(Dispatchers.IO) {
        insertAndCopyToMediaStore(
            resolver = context.contentResolver,
            sourceUri = part.partUri,
            destination = destination,
            displayName = displayName,
            normalizedMime = normalizedMime,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun insertAndCopyToMediaStore(
    resolver: ContentResolver,
    sourceUri: Uri,
    destination: MmsMediaStoreDestination,
    displayName: String,
    normalizedMime: String,
): MmsMediaSaveResult {
    val values =
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, normalizedMime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, destination.relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    var insertedUri: Uri? = null
    return try {
        insertedUri =
            resolver.insert(destination.collectionUri, values)
                ?: return MmsMediaSaveResult.Error("Unable to save this attachment right now.")
        copyStreamsOrThrow(resolver, sourceUri, insertedUri)
        val finalizeValues =
            ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
        resolver.update(insertedUri, finalizeValues, null, null)
        MmsMediaSaveResult.Success(displayName = displayName, destinationLabel = destination.destinationLabel)
    } catch (_: IOException) {
        deletePendingRow(resolver, insertedUri)
        MmsMediaSaveResult.Error("Unable to save this attachment. The file may no longer be available.")
    } catch (_: SecurityException) {
        deletePendingRow(resolver, insertedUri)
        MmsMediaSaveResult.Error("Unable to access this attachment right now.")
    } catch (_: IllegalArgumentException) {
        deletePendingRow(resolver, insertedUri)
        MmsMediaSaveResult.Error("Unable to save this attachment.")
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
            "Unable to save this attachment. The file may no longer be available."
        } catch (_: SecurityException) {
            "Unable to access this attachment right now."
        } catch (_: IllegalArgumentException) {
            "Unable to save this attachment."
        }
    }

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
