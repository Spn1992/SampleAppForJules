package com.mysmsapp.privatesms.feature.backup

interface BackupTransportPolicy {
    val supportsLocalSafBackup: Boolean
    val supportsGoogleDriveAppDataBackup: Boolean
    val requiresNetworkPermission: Boolean
    val encryptionCipher: String
}
