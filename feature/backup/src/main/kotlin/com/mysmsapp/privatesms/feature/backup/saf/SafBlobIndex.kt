package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.AtomicReference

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
    private data class SafSnapshot(
        val blobsBySha: Map<String, Uri> = emptyMap(),
        val blobsDirUri: Uri? = null,
    )

    private val snapshotRef = AtomicReference(SafSnapshot())
    private val stateLock = Any()
    private val dirCreationLock = Any()
    private var inFlightRefresh: CompletableFuture<Unit>? = null
    private val pendingMutations = LinkedHashMap<String, Uri?>()
    private var pendingDirUri: Uri? = null

    init {
        refreshIndex()
    }

    override fun contains(sha256Hex: String): Boolean = normalizeSha(sha256Hex) in snapshotRef.get().blobsBySha

    override fun listBlobs(): Set<String> = snapshotRef.get().blobsBySha.keys

    override fun openInputStream(sha256Hex: String): InputStream {
        val sha = normalizeSha(sha256Hex)
        val indexedUri =
            snapshotRef.get().blobsBySha[sha]
                ?: throw FileNotFoundException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
        return openStreamWithSingleRefresh(sha, indexedUri)
    }

    override fun writeBlobStream(
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!checkWritePermission()) {
            throw SecurityException(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED)
        }
        val sha = normalizeSha(sha256Hex)
        val fileName = SidecarBlobCipher.blobFileName(sha)
        val dirUri = ensureBlobsDirUri()
        updateBlobInSnapshot(sha, uri = null)?.let { existingUri ->
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, existingUri) }
        }
        val createdUri = createBlobDocumentWithRetry(dirUri, fileName)
        val rawOut =
            context.contentResolver.openOutputStream(createdUri, "wt")
                ?: throw IOException(SafStorageErrorMessages.UNABLE_TO_WRITE_ATTACHMENT)
        val countingOut = CountingOutputStream(rawOut)
        var succeeded = false
        try {
            countingOut.use { out ->
                writer(out)
                out.flush()
            }
            updateBlobInSnapshot(sha, createdUri)
            succeeded = true
            return countingOut.bytesWritten
        } finally {
            if (!succeeded) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, createdUri) }
                updateBlobInSnapshot(sha, uri = null)
            }
        }
    }

    override fun deleteBlob(sha256Hex: String): Boolean {
        val sha = normalizeSha(sha256Hex)
        val existingUri = snapshotRef.get().blobsBySha[sha] ?: return false
        val deleted =
            try {
                DocumentsContract.deleteDocument(context.contentResolver, existingUri)
            } catch (_: FileNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        if (deleted) {
            updateBlobInSnapshot(sha, uri = null)
            return true
        }
        refreshIndex()
        val refreshedUri = snapshotRef.get().blobsBySha[sha] ?: return false
        val retryDeleted =
            try {
                DocumentsContract.deleteDocument(context.contentResolver, refreshedUri)
            } catch (_: FileNotFoundException) {
                updateBlobInSnapshot(sha, uri = null)
                return false
            }
        if (retryDeleted) {
            updateBlobInSnapshot(sha, uri = null)
        }
        return retryDeleted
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
        val refreshedUri =
            snapshotRef.get().blobsBySha[sha]
                ?: throw FileNotFoundException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
        return context.contentResolver.openInputStream(refreshedUri)
            ?: throw IOException(SafStorageErrorMessages.UNABLE_TO_READ_ATTACHMENT)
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
        return created ?: throw IOException(SafStorageErrorMessages.UNABLE_TO_CREATE_ATTACHMENT)
    }

    private fun ensureBlobsDirUri(): Uri {
        snapshotRef.get().blobsDirUri?.let { return it }
        return synchronized(dirCreationLock) {
            snapshotRef.get().blobsDirUri?.let { return@synchronized it }
            val rootDocId =
                runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                    ?: throw IOException(SafStorageErrorMessages.UNABLE_TO_OPEN_FOLDER)
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            val createdDir =
                DocumentsContract.createDocument(
                    context.contentResolver,
                    rootDocUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    SidecarBlobCipher.BLOBS_SUBFOLDER_NAME,
                ) ?: throw IOException(SafStorageErrorMessages.UNABLE_TO_ACCESS_ATTACHMENTS_FOLDER)
            synchronized(stateLock) {
                val current = snapshotRef.get()
                snapshotRef.set(current.copy(blobsDirUri = createdDir))
                if (inFlightRefresh != null) {
                    pendingDirUri = createdDir
                }
            }
            createdDir
        }
    }

    private fun updateBlobInSnapshot(
        sha: String,
        uri: Uri?,
    ): Uri? =
        synchronized(stateLock) {
            val current = snapshotRef.get()
            val previous = current.blobsBySha[sha]
            if (uri != null) {
                val updated = LinkedHashMap<String, Uri>(current.blobsBySha.size + 1)
                updated.putAll(current.blobsBySha)
                updated[sha] = uri
                snapshotRef.set(current.copy(blobsBySha = Collections.unmodifiableMap(updated)))
            } else if (previous != null) {
                val updated = LinkedHashMap<String, Uri>(current.blobsBySha.size)
                updated.putAll(current.blobsBySha)
                updated.remove(sha)
                snapshotRef.set(current.copy(blobsBySha = Collections.unmodifiableMap(updated)))
            }
            if (inFlightRefresh != null) {
                pendingMutations[sha] = uri
            }
            previous
        }

    @Suppress("TooGenericExceptionCaught")
    private fun refreshIndex() {
        var existingFuture: CompletableFuture<Unit>? = null
        var ownedFuture: CompletableFuture<Unit>? = null
        synchronized(stateLock) {
            val active = inFlightRefresh
            if (active != null) {
                existingFuture = active
            } else {
                ownedFuture = CompletableFuture<Unit>()
                inFlightRefresh = ownedFuture
                pendingMutations.clear()
                pendingDirUri = null
            }
        }
        existingFuture?.let {
            awaitRefreshFuture(it)
            return
        }
        val future = ownedFuture!!
        var failure: Throwable? = null
        try {
            val (scannedDirUri, scannedBlobs) = scanSafBlobsDirectory(context, treeUri)
            synchronized(stateLock) {
                val merged = LinkedHashMap<String, Uri>(scannedBlobs.size + pendingMutations.size)
                merged.putAll(scannedBlobs)
                for ((sha, uri) in pendingMutations) {
                    if (uri != null) {
                        merged[sha] = uri
                    } else {
                        merged.remove(sha)
                    }
                }
                val resolvedDirUri = pendingDirUri ?: scannedDirUri
                snapshotRef.set(
                    SafSnapshot(
                        blobsBySha = Collections.unmodifiableMap(merged),
                        blobsDirUri = resolvedDirUri,
                    ),
                )
            }
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            synchronized(stateLock) {
                if (inFlightRefresh === future) {
                    inFlightRefresh = null
                    pendingMutations.clear()
                    pendingDirUri = null
                }
            }
            val caught = failure
            if (caught != null) {
                future.completeExceptionally(caught)
            } else {
                future.complete(Unit)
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

private fun scanSafBlobsDirectory(
    context: Context,
    treeUri: Uri,
): Pair<Uri?, Map<String, Uri>> {
    val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null to emptyMap()
    val blobsDocId = findBlobsDirectoryDocumentId(context, treeUri, rootDocId) ?: return null to emptyMap()
    val blobsDirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, blobsDocId)
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, blobsDocId)
    val cursor =
        context.contentResolver.query(childrenUri, AndroidSafBlobIndex.BLOB_INDEX_PROJECTION, null, null, null)
            ?: return blobsDirUri to emptyMap()
    val scanned = LinkedHashMap<String, Uri>()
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
            scanned[sha] = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        }
    }
    return blobsDirUri to scanned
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
    private val snapshotRef = AtomicReference<Map<String, File>>(emptyMap())
    private val stateLock = Any()
    private var inFlightRefresh: CompletableFuture<Unit>? = null
    private val pendingMutations = LinkedHashMap<String, File?>()

    init {
        refreshIndex()
    }

    override fun contains(sha256Hex: String): Boolean = normalizeSha(sha256Hex) in snapshotRef.get()

    override fun listBlobs(): Set<String> = snapshotRef.get().keys

    override fun openInputStream(sha256Hex: String): InputStream {
        val sha = normalizeSha(sha256Hex)
        val file =
            snapshotRef.get()[sha]
                ?: throw FileNotFoundException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
        return try {
            FileInputStream(file)
        } catch (_: FileNotFoundException) {
            refreshIndex()
            val refreshed =
                snapshotRef.get()[sha]
                    ?: throw FileNotFoundException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
            FileInputStream(refreshed)
        }
    }

    override fun writeBlobStream(
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!checkWritePermission()) {
            throw SecurityException(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED)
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
            putBlobInSnapshot(sha, finalFile)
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
        val file = snapshotRef.get()[sha] ?: return false
        if (!file.exists()) {
            refreshIndex()
            val refreshed = snapshotRef.get()[sha] ?: return false
            val deleted = refreshed.exists() && refreshed.delete()
            if (deleted) {
                removeBlobFromSnapshot(sha)
            }
            return deleted
        }
        val deleted = file.delete()
        if (deleted) {
            removeBlobFromSnapshot(sha)
        }
        return deleted
    }

    private fun putBlobInSnapshot(
        sha: String,
        file: File,
    ) {
        synchronized(stateLock) {
            val current = snapshotRef.get()
            val updated = LinkedHashMap<String, File>(current.size + 1)
            updated.putAll(current)
            updated[sha] = file
            snapshotRef.set(Collections.unmodifiableMap(updated))
            if (inFlightRefresh != null) {
                pendingMutations[sha] = file
            }
        }
    }

    private fun removeBlobFromSnapshot(sha: String) {
        synchronized(stateLock) {
            val current = snapshotRef.get()
            if (sha in current) {
                val updated = LinkedHashMap<String, File>(current.size)
                updated.putAll(current)
                updated.remove(sha)
                snapshotRef.set(Collections.unmodifiableMap(updated))
            }
            if (inFlightRefresh != null) {
                pendingMutations[sha] = null
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun refreshIndex() {
        var existingFuture: CompletableFuture<Unit>? = null
        var ownedFuture: CompletableFuture<Unit>? = null
        synchronized(stateLock) {
            val active = inFlightRefresh
            if (active != null) {
                existingFuture = active
            } else {
                ownedFuture = CompletableFuture<Unit>()
                inFlightRefresh = ownedFuture
                pendingMutations.clear()
            }
        }
        existingFuture?.let {
            awaitRefreshFuture(it)
            return
        }
        val future = ownedFuture!!
        var failure: Throwable? = null
        try {
            val scanned = scanDirectoryBlobs(blobsDir)
            synchronized(stateLock) {
                val merged = LinkedHashMap<String, File>(scanned.size + pendingMutations.size)
                merged.putAll(scanned)
                for ((sha, file) in pendingMutations) {
                    if (file != null) {
                        merged[sha] = file
                    } else {
                        merged.remove(sha)
                    }
                }
                snapshotRef.set(Collections.unmodifiableMap(merged))
            }
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            synchronized(stateLock) {
                if (inFlightRefresh === future) {
                    inFlightRefresh = null
                    pendingMutations.clear()
                }
            }
            val caught = failure
            if (caught != null) {
                future.completeExceptionally(caught)
            } else {
                future.complete(Unit)
            }
        }
    }
}

private fun scanDirectoryBlobs(blobsDir: File): Map<String, File> {
    if (!blobsDir.exists()) return emptyMap()
    val scanned = LinkedHashMap<String, File>()
    blobsDir
        .listFiles()
        ?.asSequence()
        ?.filter { it.isFile }
        ?.forEach { file ->
            val sha = parseBlobShaFromName(file.name)
            if (sha != null) {
                scanned[sha] = file
            }
        }
    return scanned
}

private fun awaitRefreshFuture(future: CompletableFuture<Unit>) {
    try {
        future.join()
    } catch (e: CompletionException) {
        throw e.cause ?: e
    }
}

private fun normalizeSha(sha256Hex: String): String = sha256Hex.trim().lowercase(Locale.ROOT)
