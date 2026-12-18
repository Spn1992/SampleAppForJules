package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.InputStream

/**
 * [SidecarBlobSource] backed by Google Drive (`blobs/<sha256>.psmsblob`).
 * Pre-loads the remote blob SHA index once via [DriveSyncClient.listRemoteBlobs] and streams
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

    override val supportsConcurrentDownloads: Boolean = true

    private suspend fun ensureRemoteBlobShas(): Set<String> {
        cachedRemoteBlobShas?.let { return it }
        return indexMutex.withLock {
            cachedRemoteBlobShas?.let { return it }
            driveSyncClient
                .listRemoteBlobs(
                    accessToken = accessToken,
                    scopeMode = scopeMode,
                ).map { it.lowercase() }
                .toSet()
                .also { cachedRemoteBlobShas = it }
        }
    }

    override fun blobExists(sha256Hex: String): Boolean {
        val shas = cachedRemoteBlobShas ?: runBlocking { ensureRemoteBlobShas() }
        return sha256Hex.lowercase() in shas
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
