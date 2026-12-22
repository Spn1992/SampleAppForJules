package com.mysmsapp.privatesms.feature.backup.saf

import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference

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
