package com.mysmsapp.privatesms.feature.backup.saf

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object SafBackupFolderManager {
    const val PERSISTABLE_RW_FLAGS: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    /**
     * Takes a persistable read/write URI permission on [treeUri] and returns the resolved
     * [SafFolderConfig] describing the provider and display path.
     */
    fun persistSelectedTreeUri(
        contentResolver: ContentResolver,
        treeUri: Uri,
    ): SafFolderConfig {
        contentResolver.takePersistableUriPermission(treeUri, PERSISTABLE_RW_FLAGS)
        val hasPermission = hasPersistedReadWritePermission(contentResolver, treeUri)
        val providerType = detectProviderType(treeUri.authority)
        val displayPath = extractDisplayPath(treeUri)
        return SafFolderConfig(
            treeUri = treeUri.toString(),
            displayPath = displayPath,
            providerType = providerType,
            hasPersistedReadWritePermission = hasPermission,
        )
    }

    fun hasPersistedReadWritePermission(
        contentResolver: ContentResolver,
        treeUri: Uri,
    ): Boolean =
        contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == treeUri && perm.isReadPermission && perm.isWritePermission
        }

    /**
     * Releases persistable URI permissions for the optionally supplied [configuredTreeUri] and any
     * persisted SAF document tree URIs currently held by [contentResolver].
     *
     * Non-tree persisted URIs (such as single-file shared attachments) are left untouched.
     */
    fun releasePersistedTreeUriPermissions(
        contentResolver: ContentResolver,
        configuredTreeUri: String? = null,
    ): Int {
        val persistedPermissions =
            runCatching { contentResolver.persistedUriPermissions }.getOrDefault(emptyList())
        val flagsByUri = LinkedHashMap<Uri, Int>()

        if (!configuredTreeUri.isNullOrBlank()) {
            runCatching { configuredTreeUri.toUri() }
                .getOrNull()
                ?.let { parsedUri -> flagsByUri[parsedUri] = PERSISTABLE_RW_FLAGS }
        }

        for (perm in persistedPermissions) {
            val isTreeUri = runCatching { DocumentsContract.isTreeUri(perm.uri) }.getOrDefault(false)
            if (isTreeUri || flagsByUri.containsKey(perm.uri)) {
                val flags =
                    (if (perm.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                        (if (perm.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                flagsByUri[perm.uri] = if (flags != 0) flags else PERSISTABLE_RW_FLAGS
            }
        }

        var releasedCount = 0
        for ((uri, flags) in flagsByUri) {
            val released =
                runCatching {
                    contentResolver.releasePersistableUriPermission(uri, flags)
                }.isSuccess
            if (released) {
                releasedCount++
            }
        }
        return releasedCount
    }

    fun detectProviderType(authority: String?): SafProviderType {
        val normalized = authority?.lowercase().orEmpty()
        return when {
            normalized == "com.android.externalstorage.documents" ->
                SafProviderType.LOCAL_STORAGE
            normalized.contains("syncthing") ->
                SafProviderType.SYNCTHING
            normalized.contains("nextcloud") ->
                SafProviderType.NEXTCLOUD
            normalized == "com.google.android.apps.docs.storage" ||
                normalized == "com.google.android.apps.docs.storage.legacy" ||
                normalized.contains("google.android.apps.docs") ->
                SafProviderType.GOOGLE_DRIVE_PROVIDER
            else ->
                SafProviderType.CUSTOM_PROVIDER
        }
    }

    fun extractDisplayPath(treeUri: Uri): String {
        val rawDocId =
            runCatching { DocumentsContract.getTreeDocumentId(treeUri) }
                .getOrNull()
                ?: treeUri.lastPathSegment
                ?: treeUri.path
                ?: "Backups"

        val decoded =
            runCatching {
                URLDecoder.decode(rawDocId, StandardCharsets.UTF_8.name())
            }.getOrDefault(rawDocId)

        val cleaned =
            decoded
                .substringAfter("tree/", decoded)
                .let { doc ->
                    when {
                        doc.startsWith("primary:") -> doc.removePrefix("primary:")
                        doc.startsWith("home:") -> "Documents/" + doc.removePrefix("home:")
                        doc.contains(':') -> doc.substringAfter(':')
                        else -> doc
                    }
                }.trim('/')

        return cleaned.ifBlank { "SMSBackups" }
    }
}
