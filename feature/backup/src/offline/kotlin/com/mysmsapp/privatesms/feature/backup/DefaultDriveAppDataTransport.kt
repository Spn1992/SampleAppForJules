package com.mysmsapp.privatesms.feature.backup

import java.io.IOException

/**
 * Offline-flavor implementation of [DriveAppDataTransport] with zero network API references.
 */
class OfflineDisabledDriveAppDataTransport : DriveAppDataTransport {
    override fun uploadBackupBlob(
        fileName: String,
        ciphertext: ByteArray,
        bearerAccessToken: String,
    ): String = throw IOException("Cloud Drive backup is disabled in the offline flavor.")

    override fun downloadBackupBlob(
        fileId: String,
        bearerAccessToken: String,
    ): ByteArray = throw IOException("Cloud Drive backup is disabled in the offline flavor.")
}

internal fun createDefaultDriveAppDataTransport(): DriveAppDataTransport = OfflineDisabledDriveAppDataTransport()
