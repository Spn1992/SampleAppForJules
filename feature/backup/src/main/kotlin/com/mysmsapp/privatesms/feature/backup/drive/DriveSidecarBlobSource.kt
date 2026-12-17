package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import kotlinx.coroutines.runBlocking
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
    private val remoteBlobShas: Set<String> by lazy {
        runBlocking {
            driveSyncClient
                .listRemoteBlobs(
                    accessToken = accessToken,
                    scopeMode = scopeMode,
                ).map { it.lowercase() }
                .toSet()
        }
    }

    override fun blobExists(sha256Hex: String): Boolean = sha256Hex.lowercase() in remoteBlobShas

    override fun openBlobInputStream(sha256Hex: String): InputStream {
        // Ensure the remote blob index is populated once before streaming so clients like
        // OkHttpGoogleDriveSyncClient can resolve the Drive file ID directly without per-blob queries.
        remoteBlobShas
        return runBlocking {
            driveSyncClient.openRemoteBlobInputStream(
                accessToken = accessToken,
                scopeMode = scopeMode,
                sha256Hex = sha256Hex,
            )
        }
    }
}
