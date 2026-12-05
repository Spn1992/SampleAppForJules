package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.RecoveryKey
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Credential used to unlock either Slot 1 (user passphrase) or Slot 2 (256-bit printable recovery key)
 * of a `.psmsbak` backup envelope.
 */
sealed interface BackupUnlockCredential {
    class Passphrase(val chars: CharArray) : BackupUnlockCredential
    class PrintableRecoveryKey(val recoveryKey: RecoveryKey) : BackupUnlockCredential {
        constructor(printableCode: CharSequence) : this(RecoveryKey.parse(printableCode))
    }
}

enum class BackupStorageKind {
    /** Local file exported/imported via Android Storage Access Framework (available in all flavors). */
    LOCAL_SAF,

    /** Google Drive REST API `appDataFolder` scope (`drive.appdata`, available only in `standard` flavor). */
    GOOGLE_DRIVE_APPDATA,
}

class CloudBackupDisabledException(message: String) : SecurityException(message)

/**
 * Stream-oriented storage abstraction supporting both local SAF document streams and
 * Google Drive `appDataFolder` encrypted backup streams without buffering archives in memory.
 */
interface BackupArtifactStore {
    val storageKind: BackupStorageKind
    fun openOutputStream(): OutputStream
    fun openInputStream(): InputStream
}

/**
 * Local file / staged SAF backup store (works offline without Google Play Services).
 */
class LocalFileBackupStore(
    private val file: File,
) : BackupArtifactStore {
    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

    override fun openOutputStream(): OutputStream {
        file.parentFile?.mkdirs()
        return FileOutputStream(file)
    }

    override fun openInputStream(): InputStream = FileInputStream(file)
}

/**
 * Storage Access Framework (`ContentResolver.openOutputStream(uri)` / `openInputStream(uri)`) adapter.
 */
class SafDocumentBackupStore(
    private val outputOpener: () -> OutputStream?,
    private val inputOpener: () -> InputStream?,
) : BackupArtifactStore {
    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

    override fun openOutputStream(): OutputStream =
        outputOpener() ?: throw IllegalStateException("SAF ContentResolver returned null OutputStream")

    override fun openInputStream(): InputStream =
        inputOpener() ?: throw IllegalStateException("SAF ContentResolver returned null InputStream")
}

/**
 * Google Drive `appDataFolder` (`https://www.googleapis.com/auth/drive.appdata`) transport adapter.
 * Enforces both the `appDataFolder` parent constraint and flavor-level cloud backup policy.
 */
class GoogleDriveAppDataBackupStore(
    val parentFolder: String = APPDATA_FOLDER_NAME,
    private val uploadSinkOpener: () -> OutputStream,
    private val downloadSourceOpener: () -> InputStream,
) : BackupArtifactStore {
    init {
        require(parentFolder == APPDATA_FOLDER_NAME) {
            "Google Drive backups must target '$APPDATA_FOLDER_NAME' exclusively, got '$parentFolder'"
        }
    }

    override val storageKind: BackupStorageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA

    override fun openOutputStream(): OutputStream = uploadSinkOpener()

    override fun openInputStream(): InputStream = downloadSourceOpener()

    companion object {
        const val APPDATA_FOLDER_NAME = "appDataFolder"
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    }
}
