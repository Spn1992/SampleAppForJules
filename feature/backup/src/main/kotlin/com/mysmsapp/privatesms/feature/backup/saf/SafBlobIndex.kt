package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID

internal class FallbackSafBlobIndex(
    private val gateway: SafTreeGateway,
    private val treeUri: String,
) : SafBlobIndex {
    override fun contains(sha256Hex: String): Boolean = gateway.blobExists(treeUri, normalizeSha(sha256Hex))

    override fun listBlobs(): Set<String> = gateway.listBlobs(treeUri)

    override fun openInputStream(sha256Hex: String): InputStream = gateway.openBlobInputStream(treeUri, normalizeSha(sha256Hex))

    override fun writeBlobStream(
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long = gateway.writeBlobStream(treeUri, normalizeSha(sha256Hex), writer)

    override fun deleteBlob(sha256Hex: String): Boolean = gateway.deleteBlob(treeUri, normalizeSha(sha256Hex))
}

internal class AndroidSafBlobIndex(
    private val context: Context,
    private val treeUri: Uri,
    private val checkWritePermission: () -> Boolean,
) : SafBlobIndex {
    private val indexLock = Any()
    private val blobsBySha = LinkedHashMap<String, Uri>()
    private var blobsDirUri: Uri? = null

    init {
        refreshIndex()
    }

    override fun contains(sha256Hex: String): Boolean =
        synchronized(indexLock) {
            normalizeSha(sha256Hex) in blobsBySha
        }

    override fun listBlobs(): Set<String> =
        synchronized(indexLock) {
            blobsBySha.keys.toSet()
        }

    override fun openInputStream(sha256Hex: String): InputStream {
        val sha = normalizeSha(sha256Hex)
        val indexedUri =
            synchronized(indexLock) { blobsBySha[sha] }
                ?: throw FileNotFoundException(
                    "Sidecar blob not found in SAF blobs/: ${SidecarBlobCipher.blobFileName(sha)}",
                )
        return openStreamWithSingleRefresh(sha, indexedUri)
    }

    override fun writeBlobStream(
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!checkWritePermission()) {
            throw SecurityException("Missing persisted read/write SAF permission for selected folder")
        }
        val sha = normalizeSha(sha256Hex)
        val fileName = SidecarBlobCipher.blobFileName(sha)
        val dirUri = ensureBlobsDirUri()
        synchronized(indexLock) { blobsBySha.remove(sha) }?.let { existingUri ->
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, existingUri) }
        }
        val createdUri = createBlobDocumentWithRetry(dirUri, fileName)
        val rawOut =
            context.contentResolver.openOutputStream(createdUri, "wt")
                ?: throw IOException("Failed to open SAF blob output stream")
        val countingOut = CountingOutputStream(rawOut)
        var succeeded = false
        try {
            countingOut.use { out ->
                writer(out)
                out.flush()
            }
            synchronized(indexLock) {
                blobsBySha[sha] = createdUri
            }
            succeeded = true
            return countingOut.bytesWritten
        } finally {
            if (!succeeded) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, createdUri) }
                synchronized(indexLock) {
                    blobsBySha.remove(sha)
                }
            }
        }
    }

    override fun deleteBlob(sha256Hex: String): Boolean {
        val sha = normalizeSha(sha256Hex)
        val existingUri = synchronized(indexLock) { blobsBySha[sha] } ?: return false
        val deleted =
            try {
                DocumentsContract.deleteDocument(context.contentResolver, existingUri)
            } catch (_: FileNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        if (deleted) {
            synchronized(indexLock) {
                blobsBySha.remove(sha)
            }
            return true
        }
        return retryDeleteAfterRefresh(sha)
    }

    private fun openStreamWithSingleRefresh(
        sha: String,
        initialUri: Uri,
    ): InputStream {
        val initialStream =
            try {
                context.contentResolver.openInputStream(initialUri)
            } catch (_: FileNotFoundException) {
                null
            } catch (_: SecurityException) {
                null
            }
        if (initialStream != null) {
            return initialStream
        }
        refreshIndex()
        val fileName = SidecarBlobCipher.blobFileName(sha)
        val refreshedUri =
            synchronized(indexLock) { blobsBySha[sha] }
                ?: throw FileNotFoundException("Sidecar blob not found in SAF blobs/: $fileName")
        return context.contentResolver.openInputStream(refreshedUri)
            ?: throw IOException("Failed to open SAF blob input stream for $fileName")
    }

    private fun retryDeleteAfterRefresh(sha: String): Boolean {
        refreshIndex()
        val refreshedUri = synchronized(indexLock) { blobsBySha[sha] } ?: return false
        val deleted =
            try {
                DocumentsContract.deleteDocument(context.contentResolver, refreshedUri)
            } catch (_: FileNotFoundException) {
                synchronized(indexLock) {
                    blobsBySha.remove(sha)
                }
                return false
            }
        if (deleted) {
            synchronized(indexLock) {
                blobsBySha.remove(sha)
            }
        }
        return deleted
    }

    private fun createBlobDocumentWithRetry(
        dirUri: Uri,
        fileName: String,
    ): Uri {
        val created =
            try {
                DocumentsContract.createDocument(
                    context.contentResolver,
                    dirUri,
                    AndroidDocumentFileTreeGateway.PSMSBAK_MIME_TYPE,
                    fileName,
                )
            } catch (_: FileNotFoundException) {
                refreshIndex()
                val refreshedDirUri = ensureBlobsDirUri()
                DocumentsContract.createDocument(
                    context.contentResolver,
                    refreshedDirUri,
                    AndroidDocumentFileTreeGateway.PSMSBAK_MIME_TYPE,
                    fileName,
                )
            }
        return created ?: throw IOException("DocumentsProvider refused to create blob $fileName")
    }

    private fun ensureBlobsDirUri(): Uri =
        synchronized(indexLock) {
            blobsDirUri?.let { return it }
            val rootDocId =
                runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                    ?: throw IOException("Unable to resolve SAF tree root")
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            val createdDir =
                DocumentsContract.createDocument(
                    context.contentResolver,
                    rootDocUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    SidecarBlobCipher.BLOBS_SUBFOLDER_NAME,
                ) ?: throw IOException("Unable to resolve or create SAF blobs/ directory")
            blobsDirUri = createdDir
            createdDir
        }

    private fun refreshIndex() {
        synchronized(indexLock) {
            blobsBySha.clear()
            blobsDirUri = null
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
            val blobsDocId = findBlobsDirectoryDocumentId(context, treeUri, rootDocId) ?: return
            blobsDirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, blobsDocId)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, blobsDocId)
            val cursor = context.contentResolver.query(childrenUri, BLOB_INDEX_PROJECTION, null, null, null) ?: return
            cursor.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext()) {
                    val docId = if (idIdx >= 0) c.getString(idIdx) else null
                    val displayName = if (nameIdx >= 0) c.getString(nameIdx) else null
                    val mimeType = if (mimeIdx >= 0) c.getString(mimeIdx) else null
                    if (docId.isNullOrBlank() || mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val sha = parseBlobShaFromName(displayName) ?: continue
                    blobsBySha[sha] = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                }
            }
        }
    }

    companion object {
        internal val BLOB_INDEX_PROJECTION: Array<String> =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
    }
}

private fun findBlobsDirectoryDocumentId(
    context: Context,
    treeUri: Uri,
    rootDocId: String,
): String? {
    val rootChildrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
    val cursor =
        context.contentResolver.query(
            rootChildrenUri,
            AndroidSafBlobIndex.BLOB_INDEX_PROJECTION,
            null,
            null,
            null,
        ) ?: return null
    return cursor.use { c ->
        val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
        var foundDocId: String? = null
        while (c.moveToNext() && foundDocId == null) {
            val displayName = if (nameIdx >= 0) c.getString(nameIdx) else null
            val mimeType = if (mimeIdx >= 0) c.getString(mimeIdx) else null
            if (displayName == SidecarBlobCipher.BLOBS_SUBFOLDER_NAME &&
                mimeType == DocumentsContract.Document.MIME_TYPE_DIR &&
                idIdx >= 0
            ) {
                foundDocId = c.getString(idIdx)
            }
        }
        foundDocId
    }
}

internal class DirectorySafBlobIndex(
    private val blobsDir: File,
    private val checkWritePermission: () -> Boolean,
) : SafBlobIndex {
    private val indexLock = Any()
    private val blobsBySha = LinkedHashMap<String, File>()

    init {
        refreshIndex()
    }

    override fun contains(sha256Hex: String): Boolean =
        synchronized(indexLock) {
            normalizeSha(sha256Hex) in blobsBySha
        }

    override fun listBlobs(): Set<String> =
        synchronized(indexLock) {
            blobsBySha.keys.toSet()
        }

    override fun openInputStream(sha256Hex: String): InputStream {
        val sha = normalizeSha(sha256Hex)
        val file =
            synchronized(indexLock) { blobsBySha[sha] }
                ?: throw FileNotFoundException("Sidecar blob does not exist: ${SidecarBlobCipher.blobFileName(sha)}")
        return try {
            FileInputStream(file)
        } catch (_: FileNotFoundException) {
            refreshIndex()
            val refreshed =
                synchronized(indexLock) { blobsBySha[sha] }
                    ?: throw FileNotFoundException("Sidecar blob does not exist: ${SidecarBlobCipher.blobFileName(sha)}")
            FileInputStream(refreshed)
        }
    }

    override fun writeBlobStream(
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!checkWritePermission()) {
            throw SecurityException("Missing persisted SAF write permission")
        }
        val sha = normalizeSha(sha256Hex)
        blobsDir.mkdirs()
        val finalFile = File(blobsDir, SidecarBlobCipher.blobFileName(sha))
        val tempFile = File(blobsDir, "${finalFile.name}.${UUID.randomUUID()}.tmp")
        val countingOut = CountingOutputStream(FileOutputStream(tempFile))
        var succeeded = false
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
            synchronized(indexLock) {
                blobsBySha[sha] = finalFile
            }
            succeeded = true
            return countingOut.bytesWritten
        } finally {
            if (!succeeded) {
                tempFile.delete()
            }
        }
    }

    override fun deleteBlob(sha256Hex: String): Boolean {
        val sha = normalizeSha(sha256Hex)
        val file = synchronized(indexLock) { blobsBySha[sha] } ?: return false
        if (!file.exists()) {
            refreshIndex()
            val refreshed = synchronized(indexLock) { blobsBySha[sha] } ?: return false
            val deleted = refreshed.exists() && refreshed.delete()
            if (deleted) {
                synchronized(indexLock) {
                    blobsBySha.remove(sha)
                }
            }
            return deleted
        }
        val deleted = file.delete()
        if (deleted) {
            synchronized(indexLock) {
                blobsBySha.remove(sha)
            }
        }
        return deleted
    }

    private fun refreshIndex() {
        synchronized(indexLock) {
            blobsBySha.clear()
            if (!blobsDir.exists()) return
            blobsDir
                .listFiles()
                ?.asSequence()
                ?.filter { it.isFile }
                ?.forEach { file ->
                    val sha = parseBlobShaFromName(file.name)
                    if (sha != null) {
                        blobsBySha[sha] = file
                    }
                }
        }
    }
}

private fun normalizeSha(sha256Hex: String): String = sha256Hex.trim().lowercase(Locale.ROOT)
