package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore

class OfflineGoogleDriveSyncClient : DriveSyncClient {
    override val isSupportedInFlavor: Boolean = false

    override suspend fun uploadEncryptedArchive(
        accessToken: String,
        scopeMode: DriveSyncScopeMode,
        fileName: String,
        archiveStore: BackupArtifactStore,
        archiveSizeBytes: Long,
        keepLastN: Int,
    ): DriveUploadOutcome {
        return DriveUploadOutcome.Failure(
            errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
            diagnosticCode = "offline_flavor_disabled",
        )
    }
}

object DriveSyncClientFactory {
    fun create(@Suppress("UNUSED_PARAMETER") logger: PrivacySafeLogger): DriveSyncClient =
        OfflineGoogleDriveSyncClient()
}
