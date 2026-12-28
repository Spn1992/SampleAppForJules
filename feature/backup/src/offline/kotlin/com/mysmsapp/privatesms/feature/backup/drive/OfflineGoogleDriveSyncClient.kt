package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.CloudBackupDisabledException
import java.io.InputStream

class OfflineGoogleDriveSyncClient : DriveSyncClient {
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
            diagnosticCode = "offline_flavor_disabled",
        )

    override suspend fun uploadEncryptedArchiveStream(request: DriveArchiveUploadRequest): DriveUploadOutcome =
        DriveUploadOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "offline_flavor_disabled",
        )

    override suspend fun uploadEncryptedBlobStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
        encryptedSizeBytes: Long,
        openBlobStream: () -> InputStream,
    ): DriveUploadOutcome =
        DriveUploadOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "offline_flavor_disabled",
        )

    override suspend fun listRemoteArchives(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveArchiveListOutcome =
        DriveArchiveListOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "offline_flavor_disabled",
        )

    override suspend fun openRemoteArchiveInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): InputStream = throw CloudBackupDisabledException("Google Drive is disabled in the offline build flavor")

    override suspend fun openRemoteBlobInputStream(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        sha256Hex: String,
    ): InputStream = throw CloudBackupDisabledException("Google Drive is disabled in the offline build flavor")

    override suspend fun deleteRemoteArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileId: String,
    ): DriveDeleteOutcome =
        DriveDeleteOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "offline_flavor_disabled",
        )

    override suspend fun deleteAllRemoteBackups(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
    ): DriveDeleteAllOutcome =
        DriveDeleteAllOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "offline_flavor_disabled",
        )
}

object DriveSyncClientFactory {
    fun create(
        @Suppress("UNUSED_PARAMETER") logger: PrivacySafeLogger,
    ): DriveSyncClient = OfflineGoogleDriveSyncClient()
}
