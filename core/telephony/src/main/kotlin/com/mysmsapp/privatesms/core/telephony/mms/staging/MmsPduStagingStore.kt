package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.notifications.NotificationThumbnailFileSupport
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handle to a temporary single-file PDU staged in app-private cache (`cacheDir/mms_pdu_staging`).
 */
data class StagedPduSlot(
    val slotId: String,
    val contentUri: Uri,
    val byteLength: Long,
)

/**
 * Handle to a temporary single-file MMS media attachment exported to app-private cache
 * (`cacheDir/mms_media_export`) for `Intent.ACTION_VIEW` or `Intent.ACTION_SEND` handoff.
 */
data class ExportedMmsMediaSlot(
    val slotId: String,
    val contentUri: Uri,
    val mimeType: String,
    val byteLength: Long,
)

/**
 * Handle to a temporary single-file chat transcript exported to app-private cache
 * (`cacheDir/chat_transcript_export`) for `Intent.ACTION_SEND` share handoff.
 */
data class ExportedTranscriptSlot(
    val slotId: String,
    val contentUri: Uri,
    val mimeType: String,
    val byteLength: Long,
)

/**
 * Handle to a temporary, downscaled, EXIF-stripped MMS image thumbnail staged in app-private cache
 * (`cacheDir/mms_notification_thumbs`) for `NotificationCompat.MessagingStyle.Message.setData`.
 */
data class StagedNotificationThumbnailSlot(
    val slotId: String,
    val contentUri: Uri,
    val mimeType: String,
    val byteLength: Long,
    val widthPx: Int,
    val heightPx: Int,
)

/**
 * Manages ephemeral outbound and inbound MMS PDU files in app-private cache
 * and vends single-file `content://` URIs through [MmsPduFileProvider].
 *
 * Security invariants:
 * - Zero phone numbers, sender IDs, or transaction IDs appear in filenames (`pdu_<32-hex>.mms`).
 * - Canonical path confinement prevents directory traversal outside `cacheDir/mms_pdu_staging`.
 * - Files are removed immediately upon `PendingIntent` completion, with orphaned files swept by [MmsStagedFilePruneWorker].
 */
@Singleton
@Suppress("TooManyFunctions")
class MmsPduStagingStore(
    private val context: Context,
    private val uriResolver: (Context, File) -> Uri,
    private val clockEpochMs: () -> Long,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        uriResolver = { ctx, file ->
            FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
        },
        clockEpochMs = System::currentTimeMillis,
    )

    init {
        val weakSelf = WeakReference(this)
        DatabaseDataErasureNotifier.registerListener {
            weakSelf.get()?.clearAllStagedAndExportedFiles()
        }
    }

    fun stagingDirectory(): File {
        val dir = File(context.cacheDir, STAGING_SUBDIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Unable to create MMS PDU staging cache directory")
        }
        return dir
    }

    fun mediaExportDirectory(): File {
        val dir = File(context.cacheDir, MEDIA_EXPORT_SUBDIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Unable to create MMS media export cache directory")
        }
        return dir
    }

    fun transcriptExportDirectory(): File {
        val dir = File(context.cacheDir, TRANSCRIPT_EXPORT_SUBDIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Unable to create chat transcript export cache directory")
        }
        return dir
    }

    fun notificationThumbnailDirectory(): File {
        val dir = File(context.cacheDir, NOTIFICATION_THUMBNAIL_SUBDIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Unable to create MMS notification thumbnail cache directory")
        }
        return dir
    }

    /**
     * Decodes a raster image part from [sourceUri] with bounded `inSampleSize`, normalizes EXIF
     * orientation, downscales so the longest edge is at most [maxLongestEdgePx], re-encodes
     * pixels to strip all EXIF metadata, writes to an opaque zero-PII filename inside
     * `cacheDir/mms_notification_thumbs/`, and returns a single-file [MmsPduFileProvider] [Uri].
     *
     * Returns `null` without leaving partial files on unsupported MIME types, unreadable streams,
     * malformed/corrupt images, or decoding/OOM failures so callers fall back safely to text-only
     * notifications.
     */
    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    fun stageNotificationThumbnail(
        sourceUri: Uri,
        mimeType: String,
        maxLongestEdgePx: Int = DEFAULT_MAX_NOTIFICATION_THUMBNAIL_EDGE_PX,
        jpegQuality: Int = DEFAULT_NOTIFICATION_THUMBNAIL_JPEG_QUALITY,
    ): StagedNotificationThumbnailSlot? {
        require(maxLongestEdgePx > 0) { "maxLongestEdgePx must be positive" }
        val normalizedMime = normalizeBaseMimeType(mimeType)
        if (normalizedMime !in SUPPORTED_NOTIFICATION_THUMBNAIL_MIME_TYPES) {
            return null
        }
        val usePngOutput = normalizedMime == "image/png"
        val outputMime = if (usePngOutput) "image/png" else "image/jpeg"
        val extension = if (usePngOutput) ".png" else ".jpg"
        val compressFormat = if (usePngOutput) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val slotId = generateSlotId()
        var targetFile: File? = null
        var finalBitmap: Bitmap? = null
        return try {
            finalBitmap = decodeDownscaledOrientedBitmap(context, sourceUri, maxLongestEdgePx) ?: return null
            val outFile = resolveConfinedNotificationThumbnailFile(notificationThumbnailDirectory(), slotId, extension)
            targetFile = outFile
            val compressed =
                outFile.outputStream().use { out ->
                    val ok = finalBitmap.compress(compressFormat, jpegQuality.coerceIn(1, 100), out)
                    out.flush()
                    out.fd.sync()
                    ok
                }
            val writtenLength = outFile.length()
            if (!compressed || writtenLength <= 0L) {
                outFile.delete()
                return null
            }
            StagedNotificationThumbnailSlot(
                slotId = slotId,
                contentUri = uriResolver(context, outFile),
                mimeType = outputMime,
                byteLength = writtenLength,
                widthPx = finalBitmap.width,
                heightPx = finalBitmap.height,
            )
        } catch (_: Throwable) {
            targetFile?.delete()
            null
        } finally {
            finalBitmap?.takeUnless(Bitmap::isRecycled)?.recycle()
        }
    }

    /**
     * Streams a chat transcript into an opaque, canonical-confined file inside
     * `cacheDir/chat_transcript_export/` and returns a single-file `FileProvider` [Uri]
     * suitable for `Intent.ACTION_SEND` with `FLAG_GRANT_READ_URI_PERMISSION`.
     *
     * Security invariants:
     * - Allows only passive transcript MIME types (`text/plain`, `text/csv`, `application/json`,
     *   `application/pdf`, `application/xml`).
     * - Uses random 32-hex filenames (`transcript_<32-hex>.<ext>`) with zero PII.
     * - Enforces [maxBytes] during streaming and deletes partial files on any failure.
     */
    suspend fun stageTranscriptExport(
        mimeType: String,
        maxBytes: Long = DEFAULT_MAX_TRANSCRIPT_EXPORT_BYTES,
        writer: suspend (OutputStream) -> Unit,
    ): ExportedTranscriptSlot {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        val normalizedMime = normalizeBaseMimeType(mimeType)
        val extension =
            TRANSCRIPT_MIME_EXTENSION_MAP[normalizedMime]
                ?: throw IllegalArgumentException("Unsupported transcript export MIME type")
        val slotId = generateSlotId()
        val targetFile = resolveConfinedTranscriptFile(transcriptExportDirectory(), slotId, extension)
        try {
            var totalBytes = 0L
            targetFile.outputStream().use { fileOut ->
                val boundedOut =
                    object : OutputStream() {
                        override fun write(b: Int) {
                            totalBytes += 1L
                            if (totalBytes > maxBytes) {
                                throw IOException("Chat transcript export exceeds maximum allowed size")
                            }
                            fileOut.write(b)
                        }

                        override fun write(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ) {
                            if (len <= 0) return
                            totalBytes += len.toLong()
                            if (totalBytes > maxBytes) {
                                throw IOException("Chat transcript export exceeds maximum allowed size")
                            }
                            fileOut.write(b, off, len)
                        }

                        override fun flush() {
                            fileOut.flush()
                        }
                    }
                writer(boundedOut)
                boundedOut.flush()
                fileOut.fd.sync()
            }
            if (totalBytes <= 0L) {
                throw IOException("Chat transcript export was empty")
            }
            val contentUri = uriResolver(context, targetFile)
            return ExportedTranscriptSlot(
                slotId = slotId,
                contentUri = contentUri,
                mimeType = normalizedMime,
                byteLength = totalBytes,
            )
        } catch (t: Throwable) {
            targetFile.delete()
            throw t
        }
    }

    /**
     * Streams a `content://mms/part/{id}` (or local attachment) [sourceUri] into an opaque,
     * canonical-confined file inside `cacheDir/mms_media_export/` and returns a single-file
     * `FileProvider` [Uri] suitable for `Intent.ACTION_VIEW` or `Intent.ACTION_SEND` with
     * `FLAG_GRANT_READ_URI_PERMISSION`.
     *
     * Security invariants:
     * - Zero phone numbers, sender names, or original attachment filenames appear in disk paths.
     * - Enforces [maxBytes] during streaming to prevent unbounded cache growth.
     */
    fun exportMediaPart(
        sourceUri: Uri,
        mimeType: String,
        maxBytes: Long = DEFAULT_MAX_MEDIA_EXPORT_BYTES,
    ): ExportedMmsMediaSlot {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        val normalizedMime = normalizeBaseMimeType(mimeType).ifBlank { "application/octet-stream" }
        val slotId = generateSlotId()
        val extension = safeExtensionForMimeType(normalizedMime)
        val targetFile = resolveConfinedExportFile(mediaExportDirectory(), slotId, extension)
        return runCatching {
            val input =
                context.contentResolver.openInputStream(sourceUri)
                    ?: throw IOException("Unable to open MMS media part stream")
            var totalBytes = 0L
            input.use { source ->
                targetFile.outputStream().use { output ->
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        totalBytes += read.toLong()
                        if (totalBytes > maxBytes) {
                            throw IOException("MMS media part exceeds maximum export size")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            if (totalBytes <= 0L) {
                throw IOException("MMS media part stream was empty")
            }
            val contentUri = uriResolver(context, targetFile)
            ExportedMmsMediaSlot(
                slotId = slotId,
                contentUri = contentUri,
                mimeType = normalizedMime,
                byteLength = totalBytes,
            )
        }.getOrElse { error ->
            targetFile.delete()
            throw error
        }
    }

    /**
     * Writes an encoded outbound PDU (`Send.req`, `NotifyResp.ind`, or `Acknowledge.ind`)
     * to a fresh single-file cache slot and returns its temporary `FileProvider` [Uri].
     */
    fun stageOutboundPdu(pduBytes: ByteArray): StagedPduSlot {
        require(pduBytes.isNotEmpty()) { "Outbound PDU bytes cannot be empty" }
        val slotId = generateSlotId()
        val targetFile = resolveConfinedFile(slotId)
        try {
            targetFile.outputStream().use { stream ->
                stream.write(pduBytes)
                stream.fd.sync()
            }
            val uri = uriResolver(context, targetFile)
            return StagedPduSlot(
                slotId = slotId,
                contentUri = uri,
                byteLength = pduBytes.size.toLong(),
            )
        } catch (t: Throwable) {
            targetFile.delete()
            throw t
        }
    }

    /**
     * Allocates an empty destination file in app-private cache for `SmsManager.downloadMultimediaMessage`
     * and returns its writable single-file `FileProvider` [Uri].
     */
    fun createInboundDownloadSlot(): StagedPduSlot {
        val slotId = generateSlotId()
        val targetFile = resolveConfinedFile(slotId)
        try {
            targetFile.outputStream().use { stream ->
                stream.fd.sync()
            }
            val uri = uriResolver(context, targetFile)
            return StagedPduSlot(
                slotId = slotId,
                contentUri = uri,
                byteLength = 0L,
            )
        } catch (t: Throwable) {
            targetFile.delete()
            throw t
        }
    }

    /**
     * Reads a downloaded inbound PDU from [slotId] up to [maxBytes], rejecting oversized carrier responses
     * before allocating heap memory.
     */
    fun readStagedPduBytes(
        slotId: String,
        maxBytes: Int = MmsDecoderLimits.DEFAULT_MAX_PDU_BYTES,
    ): ByteArray {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val file = resolveConfinedFile(slotId)
        if (!file.exists() || !file.isFile) {
            throw IOException("Staged MMS PDU file does not exist")
        }
        val length = file.length()
        if (length > maxBytes.toLong()) {
            throw IOException("Staged MMS PDU exceeds maximum allowed size")
        }
        return file.inputStream().use { input ->
            val buffer = ByteArray(length.toInt())
            var offset = 0
            while (offset < buffer.size) {
                val read = input.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
            }
            if (offset == buffer.size) buffer else buffer.copyOf(offset)
        }
    }

    /**
     * Immediately removes the staged PDU file for [slotId] after a `PendingIntent` callback completes.
     */
    fun deleteSlot(slotId: String): Boolean {
        if (!SLOT_ID_REGEX.matches(slotId)) return false
        val file = runCatching { resolveConfinedFile(slotId) }.getOrNull() ?: return false
        return file.exists() && file.delete()
    }

    fun exists(slotId: String): Boolean {
        if (!SLOT_ID_REGEX.matches(slotId)) return false
        val file = runCatching { resolveConfinedFile(slotId) }.getOrNull() ?: return false
        return file.exists()
    }

    /**
     * Sweeps orphaned staged `.mms` PDU files in `cacheDir/mms_pdu_staging`, exported
     * media files in `cacheDir/mms_media_export`, transcript exports, and unreferenced
     * notification thumbnails in `cacheDir/mms_notification_thumbs` older than [maxAgeMillis].
     * Any thumbnail file referenced by [activeThumbnailUris] is preserved.
     * Returns the total count of deleted files.
     */
    fun pruneOrphanedFiles(
        maxAgeMillis: Long = DEFAULT_ORPHAN_MAX_AGE_MS,
        nowEpochMs: Long = clockEpochMs(),
        activeThumbnailUris: Set<Uri> = emptySet(),
    ): Int {
        require(maxAgeMillis >= 0L) { "maxAgeMillis must be non-negative" }
        val stagingPruned = pruneConfinedDirectory(File(context.cacheDir, STAGING_SUBDIR), maxAgeMillis, nowEpochMs)
        val exportPruned = pruneConfinedDirectory(File(context.cacheDir, MEDIA_EXPORT_SUBDIR), maxAgeMillis, nowEpochMs)
        val transcriptPruned =
            pruneConfinedDirectory(File(context.cacheDir, TRANSCRIPT_EXPORT_SUBDIR), maxAgeMillis, nowEpochMs)
        val protectedThumbnails =
            if (activeThumbnailUris.isEmpty()) {
                emptySet()
            } else {
                activeThumbnailUris
                    .mapNotNull { uri ->
                        NotificationThumbnailFileSupport.resolveConfinedThumbnailFile(context, uri)
                    }.toSet()
            }
        val thumbnailPruned =
            pruneConfinedDirectory(
                root = File(context.cacheDir, NOTIFICATION_THUMBNAIL_SUBDIR),
                maxAgeMillis = maxAgeMillis,
                nowEpochMs = nowEpochMs,
                protectedCanonicalFiles = protectedThumbnails,
            )
        return stagingPruned + exportPruned + transcriptPruned + thumbnailPruned
    }

    /**
     * Immediately deletes all staged MMS PDU files, exported MMS media files, staged chat
     * transcript files, and staged notification thumbnails from app-private cache regardless of age.
     * Called during full app data erasure.
     */
    fun clearAllStagedAndExportedFiles(): Int {
        val stagingCleared = pruneConfinedDirectory(File(context.cacheDir, STAGING_SUBDIR), maxAgeMillis = 0L, nowEpochMs = Long.MAX_VALUE)
        val exportCleared =
            pruneConfinedDirectory(File(context.cacheDir, MEDIA_EXPORT_SUBDIR), maxAgeMillis = 0L, nowEpochMs = Long.MAX_VALUE)
        val transcriptCleared =
            pruneConfinedDirectory(
                File(context.cacheDir, TRANSCRIPT_EXPORT_SUBDIR),
                maxAgeMillis = 0L,
                nowEpochMs = Long.MAX_VALUE,
            )
        val thumbnailCleared =
            pruneConfinedDirectory(
                File(context.cacheDir, NOTIFICATION_THUMBNAIL_SUBDIR),
                maxAgeMillis = 0L,
                nowEpochMs = Long.MAX_VALUE,
            )
        return stagingCleared + exportCleared + transcriptCleared + thumbnailCleared
    }

    internal fun resolveConfinedFile(slotId: String): File {
        require(SLOT_ID_REGEX.matches(slotId)) { "Invalid MMS staging slot identifier" }
        val root = stagingDirectory().canonicalFile
        val candidate = File(root, "$FILE_PREFIX$slotId$FILE_SUFFIX").canonicalFile
        if (candidate.parentFile != root) {
            throw SecurityException("Path traversal rejected in MMS PDU staging store")
        }
        return candidate
    }

    companion object {
        const val STAGING_SUBDIR: String = "mms_pdu_staging"
        const val MEDIA_EXPORT_SUBDIR: String = "mms_media_export"
        const val TRANSCRIPT_EXPORT_SUBDIR: String = "chat_transcript_export"
        const val NOTIFICATION_THUMBNAIL_SUBDIR: String = "mms_notification_thumbs"
        const val FILE_PREFIX: String = "pdu_"
        const val FILE_SUFFIX: String = ".mms"
        const val MEDIA_EXPORT_PREFIX: String = "media_"
        const val TRANSCRIPT_EXPORT_PREFIX: String = "transcript_"
        const val NOTIFICATION_THUMBNAIL_PREFIX: String = "thumb_"
        const val DEFAULT_ORPHAN_MAX_AGE_MS: Long = 30L * 60L * 1_000L // 30 minutes
        const val DEFAULT_MAX_MEDIA_EXPORT_BYTES: Long = 50L * 1024L * 1024L // 50 MiB
        const val DEFAULT_MAX_TRANSCRIPT_EXPORT_BYTES: Long = 25L * 1024L * 1024L // 25 MiB
        const val DEFAULT_MAX_NOTIFICATION_THUMBNAIL_EDGE_PX: Int = 1_024
        const val DEFAULT_NOTIFICATION_THUMBNAIL_JPEG_QUALITY: Int = 85
        private const val STREAM_BUFFER_BYTES: Int = 8_192
        internal val SLOT_ID_REGEX = Regex("^[a-f0-9]{32}$")
        internal val EXTENSION_REGEX = Regex("^\\.[a-z0-9]{2,5}$")

        /**
         * Explicit allowlist of raster image MIME types eligible for inline MMS notification
         * thumbnail previews.
         */
        val SUPPORTED_NOTIFICATION_THUMBNAIL_MIME_TYPES: Set<String> =
            setOf(
                "image/jpeg",
                "image/jpg",
                "image/png",
                "image/webp",
                "image/gif",
            )

        /**
         * Explicit allowlist of passive media/document MIME types safe to export and hand off
         * to external viewer or share apps. Excludes active/executable types such as `text/html`,
         * `application/xhtml+xml`, `image/svg+xml`, and `application/vnd.android.package-archive`.
         */
        val ALLOWED_EXTERNAL_MEDIA_MIME_TYPES: Set<String> = MIME_EXTENSION_MAP.keys

        /**
         * Strips optional RFC 2045 MIME parameters (anything after `;`), trims whitespace, and
         * lowercases the base media type.
         */
        fun normalizeBaseMimeType(rawMimeType: String): String =
            rawMimeType
                .substringBefore(';')
                .trim()
                .lowercase(Locale.ROOT)
    }
}

private fun resolveConfinedNotificationThumbnailFile(
    thumbnailDir: File,
    slotId: String,
    extension: String,
): File {
    require(MmsPduStagingStore.SLOT_ID_REGEX.matches(slotId)) { "Invalid notification thumbnail slot identifier" }
    require(MmsPduStagingStore.EXTENSION_REGEX.matches(extension)) { "Invalid notification thumbnail extension" }
    val root = thumbnailDir.canonicalFile
    val candidate = File(root, "${MmsPduStagingStore.NOTIFICATION_THUMBNAIL_PREFIX}$slotId$extension").canonicalFile
    if (candidate.parentFile != root) {
        throw SecurityException("Path traversal rejected in MMS notification thumbnail store")
    }
    return candidate
}

private fun resolveConfinedExportFile(
    exportDir: File,
    slotId: String,
    extension: String,
): File {
    require(MmsPduStagingStore.SLOT_ID_REGEX.matches(slotId)) { "Invalid MMS media export slot identifier" }
    require(MmsPduStagingStore.EXTENSION_REGEX.matches(extension)) { "Invalid MMS media export extension" }
    val root = exportDir.canonicalFile
    val candidate = File(root, "${MmsPduStagingStore.MEDIA_EXPORT_PREFIX}$slotId$extension").canonicalFile
    if (candidate.parentFile != root) {
        throw SecurityException("Path traversal rejected in MMS media export store")
    }
    return candidate
}

private fun resolveConfinedTranscriptFile(
    exportDir: File,
    slotId: String,
    extension: String,
): File {
    require(MmsPduStagingStore.SLOT_ID_REGEX.matches(slotId)) { "Invalid transcript export slot identifier" }
    require(MmsPduStagingStore.EXTENSION_REGEX.matches(extension)) { "Invalid transcript export extension" }
    val root = exportDir.canonicalFile
    val candidate = File(root, "${MmsPduStagingStore.TRANSCRIPT_EXPORT_PREFIX}$slotId$extension").canonicalFile
    if (candidate.parentFile != root) {
        throw SecurityException("Path traversal rejected in chat transcript export store")
    }
    return candidate
}

private val TRANSCRIPT_MIME_EXTENSION_MAP: Map<String, String> =
    mapOf(
        "text/plain" to ".txt",
        "text/csv" to ".csv",
        "application/json" to ".json",
        "application/pdf" to ".pdf",
        "application/xml" to ".xml",
    )

private val MIME_EXTENSION_MAP: Map<String, String> =
    mapOf(
        "image/jpeg" to ".jpg",
        "image/jpg" to ".jpg",
        "image/png" to ".png",
        "image/gif" to ".gif",
        "image/webp" to ".webp",
        "video/mp4" to ".mp4",
        "video/3gpp" to ".3gp",
        "video/webm" to ".webm",
        "audio/mpeg" to ".mp3",
        "audio/mp4" to ".m4a",
        "audio/amr" to ".amr",
        "audio/ogg" to ".ogg",
        "text/x-vcard" to ".vcf",
        "text/vcard" to ".vcf",
        "application/pdf" to ".pdf",
        "text/plain" to ".txt",
    )

private fun safeExtensionForMimeType(normalizedMimeType: String): String = MIME_EXTENSION_MAP[normalizedMimeType] ?: ".bin"

private fun generateSlotId(): String =
    UUID
        .randomUUID()
        .toString()
        .replace("-", "")
        .lowercase(Locale.ROOT)

private fun pruneConfinedDirectory(
    root: File,
    maxAgeMillis: Long,
    nowEpochMs: Long,
    protectedCanonicalFiles: Set<File> = emptySet(),
): Int {
    if (!root.exists() || !root.isDirectory) return 0
    val canonicalRoot = root.canonicalFile
    val children = root.listFiles() ?: return 0
    var deletedCount = 0
    for (child in children) {
        val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
        if (canonicalChild.parentFile != canonicalRoot || !canonicalChild.isFile) {
            continue
        }
        if (canonicalChild in protectedCanonicalFiles) {
            continue
        }
        val ageMs = nowEpochMs - canonicalChild.lastModified()
        if (ageMs >= maxAgeMillis && canonicalChild.delete()) {
            deletedCount++
        }
    }
    return deletedCount
}
