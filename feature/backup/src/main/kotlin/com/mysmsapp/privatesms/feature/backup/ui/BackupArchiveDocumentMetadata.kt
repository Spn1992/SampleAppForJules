package com.mysmsapp.privatesms.feature.backup.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns

internal data class BackupArchiveDocumentMetadata(
    val displayName: String?,
    val sizeBytes: Long?,
)

internal fun fallbackArchiveDisplayName(uri: Uri): String? =
    uri.lastPathSegment
        ?.substringAfterLast('/')
        ?.substringAfterLast(':')
        ?.takeIf { it.isNotBlank() }

internal fun queryBackupArchiveDocumentMetadata(
    contentResolver: ContentResolver,
    uri: Uri,
): BackupArchiveDocumentMetadata {
    var displayName: String? = null
    var sizeBytes: Long? = null
    runCatching {
        contentResolver
            .query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx).takeIf { it >= 0L }
                    }
                }
            }
    }
    if (displayName == null) {
        displayName = fallbackArchiveDisplayName(uri)
    }
    return BackupArchiveDocumentMetadata(
        displayName = displayName,
        sizeBytes = sizeBytes,
    )
}
