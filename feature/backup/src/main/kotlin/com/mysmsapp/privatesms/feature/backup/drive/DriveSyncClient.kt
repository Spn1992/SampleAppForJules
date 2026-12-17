package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import java.io.ByteArrayInputStream
import java.io.InputStream

sealed interface DriveUploadOutcome {
    data class Success(
        val fileId: String,
        val folderId: String?,
        val rotatedOutCount: Int,
        val prunedBlobCount: Int = 0,
    ) : DriveUploadOutcome

    data class Failure(
        val errorType: DriveOAuthErrorType,
        val diagnosticCode: String,
    ) : DriveUploadOutcome
}

data class DriveRemoteArchive(
    val fileId: String,
    val name: String,
    val sizeBytes: Long? = null,
    val createdTimeEpochMs: Long? = null,
    val createdTimeIso: String? = null,
    val scopeMode: DriveSyncScopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
)

sealed interface DriveArchiveListOutcome {
    data class Success(
        val archives: List<DriveRemoteArchive>,
    ) : DriveArchiveListOutcome

    data class Failure(
        val errorType: DriveOAuthErrorType,
        val diagnosticCode: String,
    ) : DriveArchiveListOutcome
}

sealed interface DriveDeleteOutcome {
    data class Success(
        val deletedFileId: String,
    ) : DriveDeleteOutcome

    data class Failure(
        val errorType: DriveOAuthErrorType,
        val diagnosticCode: String,
    ) : DriveDeleteOutcome
}

sealed interface DriveDeleteAllOutcome {
    data class Success(
        val deletedArchiveCount: Int,
        val deletedBlobCount: Int,
    ) : DriveDeleteAllOutcome

    data class Failure(
        val errorType: DriveOAuthErrorType,
        val diagnosticCode: String,
    ) : DriveDeleteAllOutcome
}

@Suppress("TooManyFunctions")
interface DriveSyncClient {
    val isSupportedInFlavor: Boolean

    fun validateAllowedScope(scopeMode: DriveSyncScopeMode) {
        val allowedScopes =
            setOf(
                DriveSyncScopeMode.DRIVE_FILE_VISIBLE.oauthScope,
                DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN.oauthScope,
            )
        require(scopeMode.oauthScope in allowedScopes) {
            "Disallowed Google Drive scope requested: ${scopeMode.oauthScope}"
        }
    }

    suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome

    suspend fun uploadEncryptedArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        encryptedPsmsbakBytes: ByteArray,
        keepLastN: Int,
    ): DriveUploadOutcome =
        uploadEncryptedArchiveStream(
            accessToken = accessToken,
            scopeMode = scopeMode,
            fileName = fileName,
            archiveSizeBytes = encryptedPsmsbakBytes.size.toLong(),
            openArchiveStream = { ByteArrayInputStream(encryptedPsmsbakBytes) },
            keepLastN = keepLastN,
        )

    suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome =
        DriveArchiveListOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "archive_list_not_supported",
        )

    suspend fun openRemoteArchiveInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): InputStream = throw UnsupportedOperationException("Remote archive download is not supported in this client")

    suspend fun listRemoteBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): Set<String> = emptySet()

    suspend fun blobExists(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): Boolean = false

    suspend fun uploadEncryptedBlobStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
        encryptedSizeBytes: Long,
        openBlobStream: () -> InputStream,
    ): DriveUploadOutcome =
        DriveUploadOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "blob_upload_not_supported",
        )

    suspend fun openRemoteBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): InputStream = throw UnsupportedOperationException("Remote blob download is not supported in this client")

    suspend fun pruneUnreferencedBlobs(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        referencedBlobShas: Set<String>,
    ): Int = 0

    suspend fun deleteRemoteArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): DriveDeleteOutcome =
        DriveDeleteOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "archive_delete_not_supported",
        )

    suspend fun deleteAllRemoteBackups(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveDeleteAllOutcome =
        DriveDeleteAllOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "delete_all_not_supported",
        )

    companion object {
        const val VISIBLE_BACKUP_FOLDER_NAME = "PrivateSMS Backups"
        const val BLOBS_SUBFOLDER_NAME = SidecarBlobCipher.BLOBS_SUBFOLDER_NAME
    }
}

object NoOpDriveSyncClient : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = false

    override suspend fun uploadEncryptedArchiveStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveSizeBytes: Long,
        openArchiveStream: () -> InputStream,
        keepLastN: Int,
    ): DriveUploadOutcome =
        DriveUploadOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "drive_sync_not_configured",
        )
}
