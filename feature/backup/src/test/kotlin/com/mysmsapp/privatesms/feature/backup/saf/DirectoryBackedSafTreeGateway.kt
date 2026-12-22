package com.mysmsapp.privatesms.feature.backup.saf

import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Directory-backed SAF tree gateway supporting multiple simulated SAF URIs/providers
 * (Local storage, Syncthing, Nextcloud, Google Drive DocumentsProvider) with explicit
 * persisted permission state for deterministic offline and WorkManager verification.
 */
@Suppress("TooManyFunctions")
class DirectoryBackedSafTreeGateway(
    private val baseDir: File,
) : SafTreeGateway {
    private val grantedTreeUris = mutableSetOf<String>()

    fun grantPersistablePermission(treeUri: String) {
        grantedTreeUris.add(treeUri)
    }

    fun revokePersistablePermission(treeUri: String) {
        grantedTreeUris.remove(treeUri)
    }

    override fun hasWritePermission(treeUri: String): Boolean = treeUri in grantedTreeUris

    override fun openArchiveOutputStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
    ): SafArchiveWriteSession {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED)
        }
        val folder = folderForUri(treeUri).apply { mkdirs() }
        val file = File(folder, fileName)
        val countingOut = CountingOutputStream(FileOutputStream(file))
        return SafArchiveWriteSession(
            outputStream = countingOut,
            onComplete = {
                file.setLastModified(epochMs)
                SafArchiveEntry(
                    name = file.name,
                    uriString = file.toURI().toString(),
                    sizeBytes = file.length(),
                    lastModifiedEpochMs = epochMs,
                )
            },
        )
    }

    override fun openArchiveInputStream(
        treeUri: String,
        fileUriOrName: String,
    ): InputStream {
        val file = resolveArchiveFile(treeUri, fileUriOrName)
        if (!file.exists()) {
            throw IOException(SafStorageErrorMessages.BACKUP_FILE_NOT_FOUND)
        }
        return FileInputStream(file)
    }

    override fun listArchives(treeUri: String): List<SafArchiveEntry> {
        val folder = folderForUri(treeUri)
        if (!folder.exists()) return emptyList()
        return folder
            .listFiles()
            ?.filter { it.isFile && it.name.endsWith(AndroidDocumentFileTreeGateway.PSMSBAK_EXTENSION) }
            ?.map { file ->
                SafArchiveEntry(
                    name = file.name,
                    uriString = file.toURI().toString(),
                    sizeBytes = file.length(),
                    lastModifiedEpochMs = file.lastModified(),
                )
            }?.sortedWith(
                compareByDescending<SafArchiveEntry> { it.lastModifiedEpochMs }
                    .thenByDescending { it.name },
            ).orEmpty()
    }

    override fun deleteArchive(
        treeUri: String,
        fileUriOrName: String,
    ): Boolean {
        val file = resolveArchiveFile(treeUri, fileUriOrName)
        return file.exists() && file.delete()
    }

    override fun blobExists(
        treeUri: String,
        sha256Hex: String,
    ): Boolean {
        val file = blobFile(treeUri, sha256Hex)
        return file.exists() && file.isFile
    }

    @Suppress("TooGenericExceptionCaught")
    override fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED)
        }
        val dir = blobsDir(treeUri).apply { mkdirs() }
        val finalFile = File(dir, SidecarBlobCipher.blobFileName(sha256Hex))
        val tempFile = File(dir, "${finalFile.name}.${UUID.randomUUID()}.tmp")
        val countingOut = CountingOutputStream(FileOutputStream(tempFile))
        try {
            countingOut.use { out ->
                writer(out)
                out.flush()
            }
            if (finalFile.exists()) {
                finalFile.delete()
            }
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            return countingOut.bytesWritten
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    override fun openBlobInputStream(
        treeUri: String,
        sha256Hex: String,
    ): InputStream {
        val file = blobFile(treeUri, sha256Hex)
        if (!file.exists()) {
            throw IOException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
        }
        return FileInputStream(file)
    }

    override fun listBlobs(treeUri: String): Set<String> {
        val dir = blobsDir(treeUri)
        if (!dir.exists()) return emptySet()
        return dir
            .listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.mapNotNull { file -> parseBlobShaFromName(file.name) }
            ?.toSet()
            .orEmpty()
    }

    override fun deleteBlob(
        treeUri: String,
        sha256Hex: String,
    ): Boolean {
        val file = blobFile(treeUri, sha256Hex)
        return file.exists() && file.delete()
    }

    override fun openBlobIndex(treeUri: String): SafBlobIndex =
        DirectorySafBlobIndex(
            blobsDir = blobsDir(treeUri),
            checkWritePermission = { hasWritePermission(treeUri) },
        )

    fun folderForUri(treeUri: String): File {
        val bucket = Integer.toHexString(treeUri.hashCode())
        return File(baseDir, "saf_tree_$bucket")
    }

    private fun blobsDir(treeUri: String): File = File(folderForUri(treeUri), SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)

    private fun blobFile(
        treeUri: String,
        sha256Hex: String,
    ): File = File(blobsDir(treeUri), SidecarBlobCipher.blobFileName(sha256Hex))

    private fun resolveArchiveFile(
        treeUri: String,
        fileUriOrName: String,
    ): File =
        if (fileUriOrName.startsWith("file:")) {
            File(java.net.URI.create(fileUriOrName))
        } else {
            File(folderForUri(treeUri), fileUriOrName)
        }
}
