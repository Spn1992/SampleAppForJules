package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Confined cache path helper for staged MMS notification thumbnails in
 * `cacheDir/mms_notification_thumbs/`.
 *
 * Lives in `:core:notifications` so [AndroidSmsNotificationDispatcher] can verify existence
 * and delete staged thumbnail files on notification lifecycle transitions without depending
 * on `:core:telephony`.
 */
object NotificationThumbnailFileSupport {
    const val NOTIFICATION_THUMBNAIL_SUBDIR: String = "mms_notification_thumbs"
    private const val FILE_PROVIDER_AUTHORITY_SUFFIX: String = ".mmsfileprovider"

    /**
     * Resolves [contentUri] to a canonical [File] strictly confined inside
     * `cacheDir/mms_notification_thumbs/`, or returns `null` if the URI is not a valid
     * staged notification thumbnail URI or attempts path traversal.
     */
    @Suppress("ReturnCount")
    fun resolveConfinedThumbnailFile(
        context: Context,
        contentUri: Uri,
    ): File? {
        if (contentUri.scheme != "content") return null
        val expectedAuthority = context.packageName + FILE_PROVIDER_AUTHORITY_SUFFIX
        if (contentUri.authority != expectedAuthority) return null

        val segments = contentUri.pathSegments ?: return null
        if (segments.size != 2 || segments[0] != NOTIFICATION_THUMBNAIL_SUBDIR) return null

        val fileName = segments[1]
        if (!isSafeSingleFileName(fileName)) {
            return null
        }

        return runCatching {
            val canonicalRoot = File(context.cacheDir, NOTIFICATION_THUMBNAIL_SUBDIR).canonicalFile
            val canonicalCandidate = File(canonicalRoot, fileName).canonicalFile
            if (canonicalCandidate.parentFile != canonicalRoot) {
                return@runCatching null
            }
            canonicalCandidate
        }.getOrNull()
    }

    private fun isSafeSingleFileName(fileName: String): Boolean {
        if (fileName.isEmpty() || fileName == "." || fileName == "..") return false
        return !fileName.contains('/') && !fileName.contains('\\')
    }

    /**
     * Returns `true` iff [contentUri] resolves to an existing regular file inside
     * canonical `cacheDir/mms_notification_thumbs/`.
     */
    fun thumbnailFileExists(
        context: Context,
        contentUri: Uri,
    ): Boolean {
        val file = resolveConfinedThumbnailFile(context, contentUri) ?: return false
        return runCatching { file.exists() && file.isFile }.getOrDefault(false)
    }

    /**
     * Deletes the staged thumbnail file referenced by [contentUri] if it exists as a regular
     * file inside canonical `cacheDir/mms_notification_thumbs/`.
     */
    fun deleteConfinedThumbnailFile(
        context: Context,
        contentUri: Uri,
    ): Boolean {
        val file = resolveConfinedThumbnailFile(context, contentUri) ?: return false
        return runCatching { file.exists() && file.isFile && file.delete() }.getOrDefault(false)
    }
}
