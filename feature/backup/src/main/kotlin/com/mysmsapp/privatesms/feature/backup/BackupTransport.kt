package com.mysmsapp.privatesms.feature.backup

/**
 * `:feature:backup` is the ONLY module in the repository permitted to declare network permissions
 * (standard flavor only, for end-to-end encrypted Drive `appDataFolder` backups).
 * In the `offline` flavor, backups operate strictly over local Storage Access Framework (SAF) files.
 */
interface BackupTransport {
    val supportsCloudUpload: Boolean
}

class LocalSafBackupTransport : BackupTransport {
    override val supportsCloudUpload: Boolean = false
}
