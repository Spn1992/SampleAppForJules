package com.mysmsapp.privatesms.core.security

import java.io.File

/**
 * Atomically writes [bytes] to [target] via a sibling `.tmp` file, optionally forcing
 * `FileDescriptor.sync()` before rename and falling back to overwrite + temp cleanup if
 * `renameTo` fails on the underlying filesystem.
 */
internal fun writeBytesAtomically(
    target: File,
    bytes: ByteArray,
    syncFd: Boolean = false,
) {
    target.parentFile?.mkdirs()
    val tmpFile = File(target.parentFile, "${target.name}.tmp")
    if (syncFd) {
        tmpFile.outputStream().use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
    } else {
        tmpFile.writeBytes(bytes)
    }
    if (!tmpFile.renameTo(target)) {
        if (syncFd) {
            tmpFile.copyTo(target, overwrite = true)
        } else {
            target.writeBytes(bytes)
        }
        tmpFile.delete()
    }
}
