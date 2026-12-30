package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Locale

/**
 * [SidecarBlobSource] backed by Google Drive (`blobs/<sha256>.psmsblob`).
 * Pre-loads the remote blob SHA index once via [DriveSyncClient.listRemoteBlobs] using a
 * single-flight [CompletableDeferred] (never holding [indexMutex] across network I/O) and streams
 * encrypted sidecar blobs on demand via [DriveSyncClient.openRemoteBlobInputStream].
 */
class DriveSidecarBlobSource(
    private val driveSyncClient: DriveSyncClient,
    private val accessToken: String,
    private val scopeMode: DriveSyncScopeMode,
) : SidecarBlobSource {
    private val indexMutex = Mutex()

    @Volatile
    private var cachedRemoteBlobShas: Set<String>? = null

    private var inFlightIndex: CompletableDeferred<Set<String>>? = null

    override val supportsConcurrentDownloads: Boolean = true

    @Suppress("TooGenericExceptionCaught")
    private suspend fun ensureRemoteBlobShas(): Set<String> {
        cachedRemoteBlobShas?.let { return it }

        val (deferred, isLeader) =
            indexMutex.withLock {
                cachedRemoteBlobShas?.let { return it }
                val existing = inFlightIndex
                if (existing != null) {
                    existing to false
                } else {
                    val created = CompletableDeferred<Set<String>>()
                    inFlightIndex = created
                    created to true
                }
            }

        if (!isLeader) {
            return deferred.await()
        }

        return try {
            val loaded =
                driveSyncClient
                    .listRemoteBlobs(
                        accessToken = accessToken,
                        scopeMode = scopeMode,
                    ).mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
            indexMutex.withLock {
                cachedRemoteBlobShas = loaded
                if (inFlightIndex === deferred) {
                    inFlightIndex = null
                }
            }
            deferred.complete(loaded)
            loaded
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                indexMutex.withLock {
                    if (inFlightIndex === deferred) {
                        inFlightIndex = null
                    }
                }
            }
            deferred.completeExceptionally(t)
            throw t
        }
    }

    override fun blobExists(sha256Hex: String): Boolean {
        val shas = cachedRemoteBlobShas ?: runBlocking { ensureRemoteBlobShas() }
        return sha256Hex.trim().lowercase(Locale.ROOT) in shas
    }

    override suspend fun blobExistsSuspend(sha256Hex: String): Boolean {
        val shas = ensureRemoteBlobShas()
        return sha256Hex.trim().lowercase(Locale.ROOT) in shas
    }

    override fun openBlobInputStream(sha256Hex: String): InputStream =
        runBlocking {
            openBlobInputStreamSuspend(sha256Hex)
        }

    override suspend fun openBlobInputStreamSuspend(sha256Hex: String): InputStream {
        // Ensure the remote blob index is populated once before streaming so clients like
        // OkHttpGoogleDriveSyncClient can resolve the Drive file ID directly without per-blob queries.
        ensureRemoteBlobShas()
        return driveSyncClient.openRemoteBlobInputStream(
            accessToken = accessToken,
            scopeMode = scopeMode,
            sha256Hex = sha256Hex,
        )
    }
}
