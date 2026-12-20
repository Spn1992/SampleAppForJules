package com.mysmsapp.privatesms.feature.backup

import android.system.ErrnoException
import android.system.Os
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Credential used to unlock either Slot 1 (user passphrase) or Slot 2 (256-bit printable recovery key)
 * of a `.psmsbak` backup envelope.
 */
sealed interface BackupUnlockCredential {
    class Passphrase(
        val chars: CharArray,
    ) : BackupUnlockCredential {
        fun zeroize() {
            SecretMemory.zeroize(chars)
        }
    }

    class PrintableRecoveryKey(
        val recoveryKey: RecoveryKey,
    ) : BackupUnlockCredential {
        constructor(printableCode: CharSequence) : this(RecoveryKey.parse(printableCode))
    }
}

enum class BackupStorageKind {
    /** Local file exported/imported via Android Storage Access Framework (available in all flavors). */
    LOCAL_SAF,

    /** Google Drive REST API `appDataFolder` scope (`drive.appdata`, available only in `standard` flavor). */
    GOOGLE_DRIVE_APPDATA,
}

class CloudBackupDisabledException(
    message: String,
) : SecurityException(message)

/**
 * Stream-oriented storage abstraction supporting both local SAF document streams and
 * Google Drive `appDataFolder` encrypted backup streams without buffering archives in memory.
 */
interface BackupArtifactStore {
    val storageKind: BackupStorageKind

    fun openOutputStream(): OutputStream

    fun openInputStream(): InputStream

    suspend fun openInputStreamSuspend(): InputStream = openInputStream()
}

internal object FileDescriptorSyncHelper {
    fun truncateToZero(
        fd: FileDescriptor,
        stream: FileOutputStream? = null,
    ) {
        try {
            Os.ftruncate(fd, 0L)
            return
        } catch (_: ErrnoException) {
            // Fall back to FileChannel.truncate below if provider does not support ftruncate.
        } catch (_: LinkageError) {
            // Host JVM without Android Os.ftruncate.
        } catch (_: RuntimeException) {
            // Android unit-test stub ("Method ftruncate in android.system.Os not mocked").
        }
        stream?.channel?.truncate(0L)
    }

    fun fsync(fd: FileDescriptor) {
        try {
            Os.fsync(fd)
            return
        } catch (_: ErrnoException) {
            // Fall back to FileDescriptor.sync below.
        } catch (_: LinkageError) {
            // Host JVM without Android Os.fsync.
        } catch (_: RuntimeException) {
            // Android unit-test stub ("Method fsync in android.system.Os not mocked").
        }
        try {
            fd.sync()
        } catch (_: IOException) {
            // Best-effort sync on virtual or pipe-backed descriptors.
        }
    }
}

/**
 * Storage Access Framework (`ContentResolver.openFileDescriptor(uri, "wt")` / `openOutputStream(uri, "wt")`)
 * single-document adapter.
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

    companion object {
        const val WRITE_TRUNCATE_MODE = "wt"
    }
}
