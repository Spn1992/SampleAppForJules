package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore

sealed interface DriveUploadOutcome {
    data class Success(
        val fileId: String,
        val folderId: String?,
        val rotatedOutCount: Int,
    ) : DriveUploadOutcome

    data class Failure(
        val errorType: DriveOAuthErrorType,
        val diagnosticCode: String,
    ) : DriveUploadOutcome
}

interface DriveSyncClient {
    val isSupportedInFlavor: Boolean

    fun validateAllowedScope(scopeMode: DriveSyncScopeMode) {
        val allowedScopes = setOf(
            DriveSyncScopeMode.DRIVE_FILE_VISIBLE.oauthScope,
            DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN.oauthScope,
        )
        require(scopeMode.oauthScope in allowedScopes) {
            "Disallowed Google Drive scope requested: ${scopeMode.oauthScope}"
        }
    }

    suspend fun uploadEncryptedArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveStore: BackupArtifactStore,
        archiveSizeBytes: Long,
        keepLastN: Int,
    ): DriveUploadOutcome

    companion object {
        const val VISIBLE_BACKUP_FOLDER_NAME = "PrivateSMS Backups"
    }
}
