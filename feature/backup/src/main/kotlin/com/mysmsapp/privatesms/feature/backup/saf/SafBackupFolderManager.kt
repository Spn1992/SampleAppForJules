package com.mysmsapp.privatesms.feature.backup.saf

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object SafBackupFolderManager {
    const val PERSISTABLE_RW_FLAGS: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    const val OPEN_TREE_INTENT_FLAGS: Int =
        PERSISTABLE_RW_FLAGS or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    /**
     * Builds an [Intent.ACTION_OPEN_DOCUMENT_TREE] intent for persistent folder selection
     * across local storage, Syncthing, Nextcloud, and the Google Drive DocumentsProvider.
     */
    fun createOpenDocumentTreeIntent(initialUri: Uri? = null): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(OPEN_TREE_INTENT_FLAGS)
            if (initialUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri)
            }
        }

    /**
     * Builds an [Intent.ACTION_OPEN_DOCUMENT] intent for selecting a `.psmsbak` archive
     * (including archives downloaded from Google Drive in a web browser).
     */
    fun createOpenBackupFileIntent(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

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
