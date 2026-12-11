package com.mysmsapp.privatesms.core.telephony.mms

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * UI-friendly draft attachment selected by the user from the local device media/document picker.
 */
data class DraftMmsAttachment(
    val uri: String,
    val contentType: String,
    val displayName: String,
    val sizeBytes: Long = 0L,
) {
    val isImage: Boolean
        get() = contentType.lowercase(Locale.ROOT).startsWith("image/")
}

/**
 * Reads local `content://` attachment metadata and bytes using Android's `ContentResolver`
 * without any network access.
 */
interface MmsAttachmentUriLoader {
    fun inspectUri(uri: Uri): DraftMmsAttachment?

    fun readAttachmentInput(uri: Uri): MmsAttachmentInput?
}

@Singleton
class AndroidMmsAttachmentUriLoader
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : MmsAttachmentUriLoader {
        override fun inspectUri(uri: Uri): DraftMmsAttachment? {
            val resolver = context.contentResolver
            val rawMime = runCatching { resolver.getType(uri) }.getOrNull()
            var displayName: String? = null
            var sizeBytes = 0L

            runCatching {
                resolver
                    .query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                                displayName = cursor.getString(nameIdx)?.trim()
                            }
                            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                            }
                        }
                    }
            }

            val resolvedName =
                displayName?.takeIf { it.isNotBlank() }
                    ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    ?: "attachment"
            val resolvedMime = normalizeMimeType(rawMime, resolvedName)

            return DraftMmsAttachment(
                uri = uri.toString(),
                contentType = resolvedMime,
                displayName = resolvedName,
                sizeBytes = sizeBytes,
            )
        }

        override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
            val draft = inspectUri(uri) ?: return null
            val bytes =
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(BUFFER_SIZE)
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_READ_BYTES) {
                                return@use null
                            }
                            out.write(buffer, 0, read)
                        }
                        out.toByteArray()
                    }
                }.getOrNull() ?: return null

            return MmsAttachmentInput(
                contentType = draft.contentType,
                bytes = bytes,
                filename = draft.displayName,
            )
        }

        companion object {
            private const val BUFFER_SIZE = 8 * 1024
            private const val MAX_READ_BYTES = 25 * 1024 * 1024

            internal fun normalizeMimeType(
                rawMime: String?,
                filename: String,
            ): String {
                val cleaned = rawMime?.trim()?.lowercase(Locale.ROOT)
                if (!cleaned.isNullOrBlank() && cleaned != "application/octet-stream") {
                    return cleaned
                }
                val ext = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                return when (ext) {
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    "gif" -> "image/gif"
                    "mp4", "m4v" -> "video/mp4"
                    "3gp" -> "video/3gpp"
                    "mp3" -> "audio/mpeg"
                    "m4a", "aac" -> "audio/mp4"
                    "ogg" -> "audio/ogg"
                    "amr" -> "audio/amr"
                    "vcf" -> "text/x-vcard"
                    "pdf" -> "application/pdf"
                    else -> cleaned?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
                }
            }
        }
    }
