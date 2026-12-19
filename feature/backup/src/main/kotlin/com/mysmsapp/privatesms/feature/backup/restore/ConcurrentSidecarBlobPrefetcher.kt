package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files

internal const val DEFAULT_MAX_CONCURRENT_BLOB_DOWNLOADS = 4
internal const val MMS_CONCURRENT_RESTORE_BATCH_SIZE = 16

/**
 * Local encrypted-ciphertext cache backed by temporary files prefetched concurrently from a
 * remote [SidecarBlobSource] (e.g. Google Drive). Only encrypted `.psmsblob` ciphertext is
 * stored on disk; decryption remains strictly in-memory/streaming and all temporary files are
 * deleted in [close].
 */
internal class PrefetchedSidecarBlobSource(
    private val tempDir: File,
    private val filesBySha: Map<String, File>,
    private val delegate: SidecarBlobSource,
) : SidecarBlobSource,
    AutoCloseable {
    override fun blobExists(sha256Hex: String): Boolean {
        val normalized = sha256Hex.lowercase()
        return normalized in filesBySha || delegate.blobExists(normalized)
    }

    override suspend fun blobExistsSuspend(sha256Hex: String): Boolean {
        val normalized = sha256Hex.lowercase()
        return normalized in filesBySha || delegate.blobExistsSuspend(normalized)
    }

    override fun openBlobInputStream(sha256Hex: String): InputStream {
        val normalized = sha256Hex.lowercase()
        val cached = filesBySha[normalized]
        if (cached != null && cached.isFile) {
            return FileInputStream(cached)
        }
        return delegate.openBlobInputStream(normalized)
    }

    override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
        val normalized = sha256Hex.lowercase()
        val cached = filesBySha[normalized]
        if (cached != null && cached.isFile) {
            return FileInputStream(cached)
        }
        return delegate.openBlobInputStreamSuspend(normalized)
    }

    override fun close() {
        runCatching { tempDir.deleteRecursively() }
    }
}

@Suppress("TooGenericExceptionCaught")
internal suspend fun prefetchSidecarBlobs(
    requestedShas: Set<String>,
    blobTable: Map<String, SidecarBlobReference>,
    blobSource: SidecarBlobSource,
    maxConcurrentDownloads: Int = DEFAULT_MAX_CONCURRENT_BLOB_DOWNLOADS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): PrefetchedSidecarBlobSource {
    val seen = LinkedHashSet<String>()
    val shasToFetch = ArrayList<String>()
    for (rawSha in requestedShas) {
        val normalized = rawSha.trim().lowercase()
        val shouldCheck = normalized.isNotEmpty() && normalized in blobTable && seen.add(normalized)
        if (shouldCheck && blobSource.blobExistsSuspend(normalized)) {
            shasToFetch.add(normalized)
        }
    }
    val tempDir = Files.createTempDirectory("psms-blob-prefetch-").toFile()
    if (shasToFetch.isEmpty()) {
        return PrefetchedSidecarBlobSource(tempDir, emptyMap(), blobSource)
    }
    val semaphore = Semaphore(maxConcurrentDownloads.coerceAtLeast(1))
    try {
        val downloaded =
            coroutineScope {
                shasToFetch
                    .map { sha ->
                        async(ioDispatcher) {
                            semaphore.withPermit {
                                val targetFile = File(tempDir, "$sha.psmsblob")
                                blobSource.openBlobInputStreamSuspend(sha).use { remoteIn ->
                                    FileOutputStream(targetFile).use { localOut ->
                                        remoteIn.copyTo(localOut)
                                    }
                                }
                                sha to targetFile
                            }
                        }
                    }.awaitAll()
            }
        return PrefetchedSidecarBlobSource(tempDir, downloaded.toMap(), blobSource)
    } catch (t: Throwable) {
        runCatching { tempDir.deleteRecursively() }
        throw t
    }
}
