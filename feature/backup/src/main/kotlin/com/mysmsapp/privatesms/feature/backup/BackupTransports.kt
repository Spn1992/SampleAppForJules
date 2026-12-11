package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Credential used to unlock either Slot 1 (user passphrase) or Slot 2 (256-bit printable recovery key)
 * of a `.psmsbak` backup envelope.
 */
sealed interface BackupUnlockCredential {
    class Passphrase(val chars: CharArray) : BackupUnlockCredential {
        fun zeroize() {
            SecretMemory.zeroize(chars)
        }
    }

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
 * Transactional staged backup handle allowing `StreamingBackupEngine` to write and verify a
 * candidate `.psmsbak` archive before committing over any existing destination archive.
 */
interface StagedBackupWrite {
    /**
     * Whether [commit] copies staged bytes across a transport boundary (e.g., SAF URI or cloud sink)
     * and therefore requires post-commit re-verification of the final destination.
     */
    val requiresPostCommitVerification: Boolean

    @Throws(IOException::class)
    fun openStagedOutputStream(): OutputStream

    @Throws(IOException::class)
    fun openStagedInputStream(): InputStream

    @Throws(IOException::class)
    fun commit(verifyCommitted: (() -> Unit)? = null)

    fun abort()
}

/**
 * Metadata for a verified `.psmsbak` snapshot stored inside a SAF document tree or directory.
 */
data class SafSnapshotMetadata(
    val documentId: String,
    val displayName: String,
    val sizeBytes: Long,
    val lastModifiedEpochMillis: Long,
)

/**
 * Stream-oriented storage abstraction supporting both local SAF document streams and
 * Google Drive `appDataFolder` encrypted backup streams without buffering archives in memory,
 * with transactional staging (`beginStagedWrite` / `commitStagedWrite` / `abortStagedWrite`)
 * so failed or shorter writes never corrupt prior `.psmsbak` archives.
 */
interface BackupArtifactStore {
    val storageKind: BackupStorageKind
    fun openOutputStream(): OutputStream
    fun openInputStream(): InputStream

    @Throws(IOException::class)
    fun beginStagedWrite(): StagedBackupWrite = TempFileFallbackStagedBackupWrite(this)

    @Throws(IOException::class)
    fun commitStagedWrite(
        stagedWrite: StagedBackupWrite,
        verifyCommitted: (() -> Unit)? = null,
    ) {
        stagedWrite.commit(verifyCommitted)
    }

    fun abortStagedWrite(stagedWrite: StagedBackupWrite) {
        stagedWrite.abort()
    }
}

/**
 * Extension of [BackupArtifactStore] supporting atomic `.tmp` staging, verification before rename,
 * atomic rename to `.psmsbak`, and `keepLastN` snapshot pruning only after verification succeeds.
 */
interface VersionedBackupArtifactStore : BackupArtifactStore {
    /** Allocates a new `backup-<timestamp>-<shortId>.psmsbak.tmp` staging artifact. */
    fun beginStagedBackup(backupId: UUID, createdAtEpochMillis: Long): String

    /** Opens the currently staged `.tmp` artifact for verification reads. */
    fun openStagedInputStream(): InputStream

    /** Deletes the currently staged `.tmp` artifact without modifying any existing `.psmsbak` snapshots. */
    fun abortStagedBackup()

    /** Renames the verified `.tmp` artifact to its final `.psmsbak` filename and returns its metadata. */
    fun commitStagedBackup(): SafSnapshotMetadata

    /** Lists all committed `.psmsbak` snapshots sorted newest-first. */
    fun listVerifiedSnapshots(): List<SafSnapshotMetadata>

    /** Prunes committed `.psmsbak` snapshots beyond [keepLastN], returning the count deleted. */
    fun pruneSnapshots(keepLastN: Int): Int
}

internal object FileDescriptorSyncHelper {
    fun truncateToZero(fd: FileDescriptor, stream: FileOutputStream? = null) {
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

private class FsyncingFileOutputStream(
    private val fileOut: FileOutputStream,
    private val pfdToClose: ParcelFileDescriptor? = null,
) : FilterOutputStream(fileOut) {
    private var closed = false

    override fun write(b: ByteArray, off: Int, len: Int) {
        fileOut.write(b, off, len)
    }

    override fun close() {
        if (closed) return
        closed = true
        var firstError: Throwable? = null
        try {
            fileOut.flush()
            FileDescriptorSyncHelper.fsync(fileOut.fd)
        } catch (t: Throwable) {
            firstError = t
        } finally {
            try {
                fileOut.close()
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
            try {
                pfdToClose?.close()
            } catch (t: Throwable) {
                if (firstError == null) firstError = t
            }
        }
        if (firstError != null) {
            throw firstError
        }
    }
}

/**
 * Local file backup store (works offline without Google Play Services).
 *
 * Stages candidate archives into a sibling `<name>.part-<uuid>` file, flushes and calls
 * `fd.sync()`, and atomically renames over [file] only after verification passes.
 */
class LocalFileBackupStore(
    private val file: File,
) : BackupArtifactStore {
    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

    override fun openOutputStream(): OutputStream {
        file.absoluteFile.parentFile?.mkdirs()
        val fos = FileOutputStream(file, false)
        FileDescriptorSyncHelper.truncateToZero(fos.fd, fos)
        return FsyncingFileOutputStream(fos)
    }

    override fun openInputStream(): InputStream = FileInputStream(file)

    override fun beginStagedWrite(): StagedBackupWrite {
        val parentDir = file.absoluteFile.parentFile
            ?: throw IOException("Target backup file '${file.path}' has no parent directory")
        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.exists()) {
            throw IOException("Unable to create parent directory '${parentDir.path}' for staged backup")
        }
        val stagedPartFile = File(parentDir, "${file.name}.part-${UUID.randomUUID()}")
        return LocalStagedBackupWrite(targetFile = file, stagedPartFile = stagedPartFile)
    }

    private class LocalStagedBackupWrite(
        private val targetFile: File,
        private val stagedPartFile: File,
    ) : StagedBackupWrite {
        override val requiresPostCommitVerification: Boolean = false

        private var activeOut: SyncOnCloseFileOutputStream? = null
        private var finished: Boolean = false

        override fun openStagedOutputStream(): OutputStream {
            check(!finished) { "Staged backup write has already been committed or aborted" }
            stagedPartFile.parentFile?.mkdirs()
            return SyncOnCloseFileOutputStream(stagedPartFile).also { activeOut = it }
        }

        override fun openStagedInputStream(): InputStream {
            if (!stagedPartFile.exists()) {
                throw FileNotFoundException("Staged backup part file does not exist: ${stagedPartFile.name}")
            }
            return FileInputStream(stagedPartFile)
        }

        override fun commit(verifyCommitted: (() -> Unit)?) {
            check(!finished) { "Staged backup write has already been committed or aborted" }
            if (!stagedPartFile.exists()) {
                throw IOException("Cannot commit missing staged backup part file: ${stagedPartFile.name}")
            }
            activeOut?.close()
            activeOut = null

            val parentDir = targetFile.absoluteFile.parentFile
            var rollbackFile: File? = null
            val hadExistingTarget = targetFile.exists()
            try {
                if (verifyCommitted != null && hadExistingTarget && parentDir != null) {
                    val rb = File(parentDir, "${targetFile.name}.rollback.part-${UUID.randomUUID()}")
                    Files.copy(targetFile.toPath(), rb.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    rollbackFile = rb
                }

                atomicReplaceFile(source = stagedPartFile, target = targetFile)
                syncDirectoryBestEffort(parentDir)
                verifyCommitted?.invoke()
                finished = true
            } catch (e: IOException) {
                rollbackLocalCommit(rollbackFile, stagedPartFile, parentDir, e)
                finished = true
                throw e
            } catch (e: RuntimeException) {
                rollbackLocalCommit(rollbackFile, stagedPartFile, parentDir, e)
                finished = true
                throw e
            } catch (e: Error) {
                rollbackLocalCommit(rollbackFile, stagedPartFile, parentDir, e)
                finished = true
                throw e
            } catch (t: Throwable) {
                rollbackLocalCommit(rollbackFile, stagedPartFile, parentDir, t)
                finished = true
                throw IOException("Failed committing staged local backup", t)
            } finally {
                rollbackFile?.let(BackupStagingCleaner::secureZeroWipeAndDelete)
            }
        }

        private fun rollbackLocalCommit(
            rollbackFile: File?,
            stagedPartFile: File,
            parentDir: File?,
            failure: Throwable,
        ) {
            if (rollbackFile != null && rollbackFile.exists()) {
                try {
                    atomicReplaceFile(source = rollbackFile, target = targetFile)
                    if (parentDir != null) {
                        syncDirectoryBestEffort(parentDir)
                    }
                } catch (rollbackError: Throwable) {
                    failure.addSuppressed(rollbackError)
                }
            }
            BackupStagingCleaner.secureZeroWipeAndDelete(stagedPartFile)
        }

        override fun abort() {
            if (finished) return
            finished = true
            runCatching { activeOut?.abortWithoutSync() }
            activeOut = null
            BackupStagingCleaner.secureZeroWipeAndDelete(stagedPartFile)
        }
    }
}

/**
 * Writable SAF descriptor contract supporting explicit mode `"wt"`, truncation, and `fsync`.
 */
interface SafWritableDescriptor : Closeable {
    fun outputStream(): OutputStream

    @Throws(IOException::class)
    fun truncate(length: Long)

    @Throws(IOException::class)
    fun sync()
}

/**
 * Storage Access Framework (`ContentResolver.openFileDescriptor(uri, "wt")` / `openInputStream(uri)`)
 * backup store with staging and rollback in `noBackupFilesDir`:
 * 1. Stages and verifies candidate archives inside `noBackupFilesDir` before opening the target URI for write.
 * 2. Snapshots any existing target URI content to a rollback `.part-*` file in `noBackupFilesDir`.
 * 3. Opens the target SAF descriptor exclusively with mode `"wt"`, calls `Os.ftruncate` and `Os.fsync`,
 *    and re-verifies the committed URI (rolling back if write, sync, or post-commit verification fails).
 */
class SafDocumentBackupStore(
    private val noBackupFilesDir: File,
    private val descriptorOpener: (mode: String) -> SafWritableDescriptor?,
    private val inputOpener: () -> InputStream?,
) : BackupArtifactStore {

    constructor(
        context: Context,
        targetUri: Uri,
    ) : this(
        contentResolver = context.contentResolver,
        targetUri = targetUri,
        noBackupFilesDir = context.noBackupFilesDir,
    )

    constructor(
        contentResolver: ContentResolver,
        targetUri: Uri,
        noBackupFilesDir: File,
    ) : this(
        noBackupFilesDir = noBackupFilesDir,
        descriptorOpener = { mode ->
            require(mode == SAF_WRITE_TRUNCATE_MODE) {
                "SafDocumentBackupStore must open writable SAF descriptors with mode '$SAF_WRITE_TRUNCATE_MODE', got '$mode'"
            }
            contentResolver.openFileDescriptor(targetUri, mode)?.let(::ParcelFileDescriptorSafWritableDescriptor)
        },
        inputOpener = { contentResolver.openInputStream(targetUri) },
    )

    constructor(
        outputOpener: () -> OutputStream?,
        inputOpener: () -> InputStream?,
    ) : this(
        outputOpener = outputOpener,
        inputOpener = inputOpener,
        noBackupFilesDir = defaultFallbackStagingDir(),
    )

    constructor(
        outputOpener: () -> OutputStream?,
        inputOpener: () -> InputStream?,
        noBackupFilesDir: File,
    ) : this(
        noBackupFilesDir = noBackupFilesDir,
        descriptorOpener = { mode ->
            require(mode == SAF_WRITE_TRUNCATE_MODE) {
                "SafDocumentBackupStore must open writable SAF descriptors with mode '$SAF_WRITE_TRUNCATE_MODE', got '$mode'"
            }
            outputOpener()?.let(::OutputStreamSafWritableDescriptor)
        },
        inputOpener = inputOpener,
    )

    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

    override fun openOutputStream(): OutputStream {
        val descriptor = descriptorOpener(SAF_WRITE_TRUNCATE_MODE)
            ?: throw IllegalStateException("SAF ContentResolver returned null writable descriptor")
        return DescriptorClosingOutputStream(descriptor)
    }

    override fun openInputStream(): InputStream =
        inputOpener() ?: throw IllegalStateException("SAF ContentResolver returned null InputStream")

    override fun beginStagedWrite(): StagedBackupWrite {
        if (!noBackupFilesDir.exists() && !noBackupFilesDir.mkdirs() && !noBackupFilesDir.exists()) {
            throw IOException("Unable to create noBackupFilesDir '${noBackupFilesDir.path}' for SAF staging")
        }
        val stagedFile = File(
            noBackupFilesDir,
            "saf-stage.psmsbak.part-${UUID.randomUUID()}",
        )
        return SafStagedBackupWrite(
            noBackupFilesDir = noBackupFilesDir,
            stagedFile = stagedFile,
            descriptorOpener = descriptorOpener,
            inputOpener = inputOpener,
        )
    }

    private class SafStagedBackupWrite(
        private val noBackupFilesDir: File,
        private val stagedFile: File,
        private val descriptorOpener: (mode: String) -> SafWritableDescriptor?,
        private val inputOpener: () -> InputStream?,
    ) : StagedBackupWrite {
        override val requiresPostCommitVerification: Boolean = true

        private var activeOut: SyncOnCloseFileOutputStream? = null
        private var finished: Boolean = false

        override fun openStagedOutputStream(): OutputStream {
            check(!finished) { "Staged SAF backup write has already been committed or aborted" }
            noBackupFilesDir.mkdirs()
            return SyncOnCloseFileOutputStream(stagedFile).also { activeOut = it }
        }

        override fun openStagedInputStream(): InputStream {
            if (!stagedFile.exists()) {
                throw FileNotFoundException("Staged SAF backup file does not exist: ${stagedFile.name}")
            }
            return FileInputStream(stagedFile)
        }

        override fun commit(verifyCommitted: (() -> Unit)?) {
            check(!finished) { "Staged SAF backup write has already been committed or aborted" }
            if (!stagedFile.exists()) {
                throw IOException("Cannot commit missing staged SAF backup file: ${stagedFile.name}")
            }
            activeOut?.close()
            activeOut = null

            val rollbackFile = File(
                noBackupFilesDir,
                "saf-rollback.psmsbak.part-${UUID.randomUUID()}",
            )
            var hasRollbackSnapshot = false

            try {
                hasRollbackSnapshot = captureExistingTargetForRollback(rollbackFile)

                val (stagedByteCount, stagedSha256) = writeFileToSafTarget(stagedFile)
                verifyTargetMatchesStagedDigest(
                    expectedByteCount = stagedByteCount,
                    expectedSha256 = stagedSha256,
                )
                verifyCommitted?.invoke()
                finished = true
            } catch (e: IOException) {
                rollbackSafCommit(hasRollbackSnapshot, rollbackFile, e)
                finished = true
                throw e
            } catch (e: RuntimeException) {
                rollbackSafCommit(hasRollbackSnapshot, rollbackFile, e)
                finished = true
                throw e
            } catch (e: Error) {
                rollbackSafCommit(hasRollbackSnapshot, rollbackFile, e)
                finished = true
                throw e
            } catch (commitFailure: Throwable) {
                rollbackSafCommit(hasRollbackSnapshot, rollbackFile, commitFailure)
                finished = true
                throw IOException("Failed committing staged SAF backup", commitFailure)
            } finally {
                BackupStagingCleaner.secureZeroWipeAndDelete(stagedFile)
                BackupStagingCleaner.secureZeroWipeAndDelete(rollbackFile)
            }
        }

        private fun rollbackSafCommit(
            hasRollbackSnapshot: Boolean,
            rollbackFile: File,
            commitFailure: Throwable,
        ) {
            if (hasRollbackSnapshot && rollbackFile.exists()) {
                try {
                    writeFileToSafTarget(rollbackFile)
                } catch (rollbackError: Throwable) {
                    commitFailure.addSuppressed(rollbackError)
                }
            }
        }

        override fun abort() {
            if (finished) return
            finished = true
            runCatching { activeOut?.abortWithoutSync() }
            activeOut = null
            BackupStagingCleaner.secureZeroWipeAndDelete(stagedFile)
        }

        private fun captureExistingTargetForRollback(rollbackFile: File): Boolean {
            val existingInput = try {
                inputOpener()
            } catch (_: FileNotFoundException) {
                null
            } ?: return false

            var copiedBytes = 0L
            val copyBuf = ByteArray(COPY_BUFFER_BYTES)
            try {
                existingInput.use { input ->
                    SyncOnCloseFileOutputStream(rollbackFile).use { out ->
                        while (true) {
                            val read = input.read(copyBuf)
                            if (read < 0) break
                            if (read == 0) continue
                            out.write(copyBuf, 0, read)
                            copiedBytes += read
                        }
                    }
                }
            } finally {
                SecretMemory.zeroize(copyBuf)
            }

            if (copiedBytes == 0L) {
                BackupStagingCleaner.secureZeroWipeAndDelete(rollbackFile)
                return false
            }
            return true
        }

        private fun writeFileToSafTarget(sourceFile: File): Pair<Long, ByteArray> {
            val descriptor = descriptorOpener(SAF_WRITE_TRUNCATE_MODE)
                ?: throw IOException("SAF ContentResolver returned null descriptor for mode '$SAF_WRITE_TRUNCATE_MODE'")

            val digest = MessageDigest.getInstance(SHA256_ALGORITHM)
            val copyBuf = ByteArray(COPY_BUFFER_BYTES)
            var totalWritten = 0L

            try {
                descriptor.use { target ->
                    target.truncate(0L)
                    val targetOut = target.outputStream()
                    FileInputStream(sourceFile).use { sourceIn ->
                        while (true) {
                            val read = sourceIn.read(copyBuf)
                            if (read < 0) break
                            if (read == 0) continue
                            digest.update(copyBuf, 0, read)
                            targetOut.write(copyBuf, 0, read)
                            totalWritten += read
                        }
                    }
                    targetOut.flush()
                    target.truncate(totalWritten)
                    target.sync()
                }
            } finally {
                SecretMemory.zeroize(copyBuf)
            }

            return totalWritten to digest.digest()
        }

        private fun verifyTargetMatchesStagedDigest(
            expectedByteCount: Long,
            expectedSha256: ByteArray,
        ) {
            val verifyInput = inputOpener()
                ?: throw IOException("SAF target URI returned null InputStream during post-commit verification")
            val digest = MessageDigest.getInstance(SHA256_ALGORITHM)
            val verifyBuf = ByteArray(COPY_BUFFER_BYTES)
            var actualBytes = 0L

            try {
                verifyInput.use { input ->
                    while (true) {
                        val read = input.read(verifyBuf)
                        if (read < 0) break
                        if (read == 0) continue
                        digest.update(verifyBuf, 0, read)
                        actualBytes += read
                    }
                }
            } finally {
                SecretMemory.zeroize(verifyBuf)
            }

            if (actualBytes != expectedByteCount) {
                throw IOException(
                    "SAF post-commit byte length mismatch (expected $expectedByteCount bytes, found $actualBytes bytes)"
                )
            }
            val actualSha256 = digest.digest()
            if (!SecretMemory.constantTimeEquals(expectedSha256, actualSha256)) {
                throw IOException("SAF post-commit SHA-256 verification failed")
            }
        }
    }

    private class ParcelFileDescriptorSafWritableDescriptor(
        private val pfd: ParcelFileDescriptor,
    ) : SafWritableDescriptor {
        private val fos = FileOutputStream(pfd.fileDescriptor)

        override fun outputStream(): OutputStream = fos

        override fun truncate(length: Long) {
            fos.flush()
            try {
                Os.ftruncate(pfd.fileDescriptor, length)
            } catch (e: ErrnoException) {
                throw IOException("Os.ftruncate failed on SAF descriptor (errno=${e.errno})", e)
            }
            runCatching {
                if (fos.channel.isOpen && fos.channel.size() != length) {
                    fos.channel.truncate(length)
                }
            }
        }

        override fun sync() {
            fos.flush()
            try {
                Os.fsync(pfd.fileDescriptor)
            } catch (e: ErrnoException) {
                throw IOException("Os.fsync failed on SAF descriptor (errno=${e.errno})", e)
            }
            runCatching { pfd.fileDescriptor.sync() }
        }

        override fun close() {
            var firstError: Throwable? = null
            try {
                fos.close()
            } catch (t: Throwable) {
                firstError = t
            }
            try {
                pfd.close()
            } catch (t: Throwable) {
                if (firstError == null) firstError = t else firstError.addSuppressed(t)
            }
            if (firstError != null) {
                if (firstError is IOException) throw firstError
                throw IOException("Failed closing SAF ParcelFileDescriptor", firstError)
            }
        }
    }

    private class OutputStreamSafWritableDescriptor(
        private val delegate: OutputStream,
    ) : SafWritableDescriptor {
        override fun outputStream(): OutputStream = delegate

        override fun truncate(length: Long) {
            delegate.flush()
            if (delegate is FileOutputStream) {
                delegate.channel.truncate(length)
            }
        }

        override fun sync() {
            delegate.flush()
            if (delegate is FileOutputStream) {
                delegate.fd.sync()
            }
        }

        override fun close() {
            delegate.close()
        }
    }

    private class DescriptorClosingOutputStream(
        private val descriptor: SafWritableDescriptor,
    ) : OutputStream() {
        private var closed = false

        override fun write(b: Int) {
            descriptor.outputStream().write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            descriptor.outputStream().write(b, off, len)
        }

        override fun flush() {
            descriptor.outputStream().flush()
        }

        override fun close() {
            if (closed) return
            closed = true
            try {
                descriptor.outputStream().flush()
                descriptor.sync()
            } finally {
                descriptor.close()
            }
        }
    }

    companion object {
        const val SAF_WRITE_TRUNCATE_MODE = "wt"
        const val WRITE_TRUNCATE_MODE = SAF_WRITE_TRUNCATE_MODE
        private const val COPY_BUFFER_BYTES = 65_536
        private const val SHA256_ALGORITHM = "SHA-256"

        /**
         * Opens a single SAF document URI using `"wt"` mode with `Os.ftruncate` and `Os.fsync`
         * so smaller archives overwriting larger ones never leave trailing stale bytes.
         */
        fun fromContentResolver(
            contentResolver: ContentResolver,
            documentUri: Uri,
        ): SafDocumentBackupStore = SafDocumentBackupStore(
            outputOpener = { openTruncatedSafOutputStream(contentResolver, documentUri) },
            inputOpener = { contentResolver.openInputStream(documentUri) },
        )

        internal fun openTruncatedSafOutputStream(
            contentResolver: ContentResolver,
            documentUri: Uri,
        ): OutputStream {
            val pfd = contentResolver.openFileDescriptor(documentUri, WRITE_TRUNCATE_MODE)
            if (pfd != null) {
                val fos = FileOutputStream(pfd.fileDescriptor)
                FileDescriptorSyncHelper.truncateToZero(pfd.fileDescriptor, fos)
                return FsyncingFileOutputStream(fos, pfd)
            }
            return contentResolver.openOutputStream(documentUri, WRITE_TRUNCATE_MODE)
                ?: throw IOException("SAF ContentResolver returned null OutputStream for mode $WRITE_TRUNCATE_MODE")
        }

        /**
         * File-backed SAF document store for JVM tests simulating real Android SAF descriptor
         * behavior where opening a file without `"wt"` / `ftruncate` does NOT truncate trailing
         * bytes from larger prior backups.
         */
        fun forFileBackedSafDocument(
            documentFile: File,
            noBackupFilesDir: File,
            onModeOpened: ((String) -> Unit)? = null,
            maxTargetCapacityBytes: Long? = null,
        ): SafDocumentBackupStore = SafDocumentBackupStore(
            noBackupFilesDir = noBackupFilesDir,
            descriptorOpener = { mode ->
                onModeOpened?.invoke(mode)
                documentFile.absoluteFile.parentFile?.mkdirs()
                val raf = RandomAccessFile(documentFile, "rw")
                if ('t' in mode) {
                    raf.setLength(0L)
                }
                raf.seek(0L)
                RandomAccessFileSafWritableDescriptor(
                    raf = raf,
                    failAfterBytes = maxTargetCapacityBytes,
                )
            },
            inputOpener = {
                if (!documentFile.exists()) {
                    throw FileNotFoundException("SAF target document does not exist: ${documentFile.name}")
                }
                FileInputStream(documentFile)
            },
        )
    }
}

private class RandomAccessFileSafWritableDescriptor(
    private val raf: RandomAccessFile,
    private val failAfterBytes: Long? = null,
) : SafWritableDescriptor {
    private var bytesWritten = 0L

    private val stream = object : OutputStream() {
        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            val limit = failAfterBytes
            if (limit != null && bytesWritten + len > limit) {
                val allowed = (limit - bytesWritten).coerceAtLeast(0L).toInt()
                if (allowed > 0) {
                    raf.write(b, off, allowed)
                    bytesWritten += allowed
                }
                throw IOException("ENOSPC: No space left on device during SAF descriptor write")
            }
            raf.write(b, off, len)
            bytesWritten += len
        }
    }

    override fun outputStream(): OutputStream = stream

    override fun truncate(length: Long) {
        raf.setLength(length)
        if (raf.filePointer > length) {
            raf.seek(length)
        }
    }

    override fun sync() {
        raf.fd.sync()
    }

    override fun close() {
        raf.close()
    }
}

/**
 * Low-level document tree operations backing [VersionedSafDirectoryBackupStore].
 * Production Android code uses [AndroidDocumentsContractTreeOps] (`DocumentsContract`);
 * JVM and Robolectric tests can use [LocalDirectorySafTreeOps] for deterministic filesystem tests.
 */
interface SafDocumentTreeOps {
    fun createDocument(displayName: String, mimeType: String): String
    fun openWriteTruncateStream(documentId: String): OutputStream
    fun openInputStream(documentId: String): InputStream
    fun renameDocument(documentId: String, newDisplayName: String): SafSnapshotMetadata
    fun deleteDocument(documentId: String): Boolean
    fun listDocuments(): List<SafSnapshotMetadata>
}

/**
 * Production Android SAF `DocumentsContract` implementation targeting a tree URI acquired via
 * [Intent.ACTION_OPEN_DOCUMENT_TREE].
 */
class AndroidDocumentsContractTreeOps(
    private val contentResolver: ContentResolver,
    private val treeUri: Uri,
) : SafDocumentTreeOps {

    private val rootDocumentUri: Uri
        get() = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )

    override fun createDocument(displayName: String, mimeType: String): String {
        val createdUri = DocumentsContract.createDocument(
            contentResolver,
            rootDocumentUri,
            mimeType,
            displayName,
        ) ?: throw IOException("DocumentsContract.createDocument returned null for $displayName")
        return DocumentsContract.getDocumentId(createdUri)
    }

    override fun openWriteTruncateStream(documentId: String): OutputStream {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return SafDocumentBackupStore.openTruncatedSafOutputStream(contentResolver, docUri)
    }

    override fun openInputStream(documentId: String): InputStream {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return contentResolver.openInputStream(docUri)
            ?: throw IOException("SAF ContentResolver returned null InputStream for $documentId")
    }

    override fun renameDocument(documentId: String, newDisplayName: String): SafSnapshotMetadata {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        val renamedUri = DocumentsContract.renameDocument(contentResolver, docUri, newDisplayName)
            ?: throw IOException("DocumentsContract.renameDocument failed for $newDisplayName")
        val renamedId = DocumentsContract.getDocumentId(renamedUri)
        return queryDocumentMetadata(renamedUri, renamedId, newDisplayName)
    }

    override fun deleteDocument(documentId: String): Boolean {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        return try {
            DocumentsContract.deleteDocument(contentResolver, docUri)
        } catch (_: Exception) {
            false
        }
    }

    override fun listDocuments(): List<SafSnapshotMetadata> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val results = mutableListOf<SafSnapshotMetadata>()
        contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getString(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                val modified = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                results.add(
                    SafSnapshotMetadata(
                        documentId = id,
                        displayName = name,
                        sizeBytes = size,
                        lastModifiedEpochMillis = modified,
                    )
                )
            }
        }
        return results
    }

    private fun queryDocumentMetadata(
        docUri: Uri,
        fallbackId: String,
        fallbackName: String,
    ): SafSnapshotMetadata {
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        contentResolver.query(docUri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: fallbackName
                val size = if (!cursor.isNull(1)) cursor.getLong(1) else 0L
                val modified = if (!cursor.isNull(2)) cursor.getLong(2) else System.currentTimeMillis()
                return SafSnapshotMetadata(
                    documentId = fallbackId,
                    displayName = name,
                    sizeBytes = size,
                    lastModifiedEpochMillis = modified,
                )
            }
        }
        return SafSnapshotMetadata(
            documentId = fallbackId,
            displayName = fallbackName,
            sizeBytes = 0L,
            lastModifiedEpochMillis = System.currentTimeMillis(),
        )
    }
}

/**
 * Directory-backed [SafDocumentTreeOps] implementation for deterministic JVM/Robolectric tests
 * using real files, `Os.ftruncate` / `FileChannel.truncate(0L)`, and `Os.fsync` / `fd.sync()`.
 */
class LocalDirectorySafTreeOps(
    private val directory: File,
) : SafDocumentTreeOps {

    override fun createDocument(displayName: String, mimeType: String): String {
        directory.mkdirs()
        val file = File(directory, displayName)
        if (!file.exists()) {
            file.createNewFile()
        }
        return file.name
    }

    override fun openWriteTruncateStream(documentId: String): OutputStream {
        directory.mkdirs()
        val file = File(directory, documentId)
        val fos = FileOutputStream(file, false)
        FileDescriptorSyncHelper.truncateToZero(fos.fd, fos)
        return FsyncingFileOutputStream(fos)
    }

    override fun openInputStream(documentId: String): InputStream {
        val file = File(directory, documentId)
        if (!file.exists()) {
            throw IOException("Snapshot document does not exist: $documentId")
        }
        return FileInputStream(file)
    }

    override fun renameDocument(documentId: String, newDisplayName: String): SafSnapshotMetadata {
        val source = File(directory, documentId)
        val target = File(directory, newDisplayName)
        if (!source.exists()) {
            throw IOException("Cannot rename missing staged file: $documentId")
        }
        if (target.exists() && !target.delete()) {
            throw IOException("Cannot replace existing target file: $newDisplayName")
        }
        if (!source.renameTo(target)) {
            throw IOException("Failed to rename $documentId to $newDisplayName")
        }
        return SafSnapshotMetadata(
            documentId = target.name,
            displayName = target.name,
            sizeBytes = target.length(),
            lastModifiedEpochMillis = target.lastModified(),
        )
    }

    override fun deleteDocument(documentId: String): Boolean {
        val file = File(directory, documentId)
        return file.exists() && file.delete()
    }

    override fun listDocuments(): List<SafSnapshotMetadata> {
        if (!directory.exists()) return emptyList()
        return directory.listFiles()
            ?.filter { it.isFile }
            ?.map { file ->
                SafSnapshotMetadata(
                    documentId = file.name,
                    displayName = file.name,
                    sizeBytes = file.length(),
                    lastModifiedEpochMillis = file.lastModified(),
                )
            }
            .orEmpty()
    }
}

/**
 * Versioned SAF directory backup store backed by `ACTION_OPEN_DOCUMENT_TREE` and `DocumentsContract`.
 *
 * Each backup creates a new `backup-<timestamp>-<shortId>.psmsbak.tmp` file, writes with `"wt"` +
 * `Os.ftruncate` + `Os.fsync`, renames `.tmp` -> `.psmsbak` only after verification succeeds, and
 * prunes excess older `.psmsbak` snapshots beyond `keepLastN` without ever overwriting existing
 * verified archives.
 */
class VersionedSafDirectoryBackupStore(
    private val treeOps: SafDocumentTreeOps,
    private val selectedSnapshotDocumentId: String? = null,
) : VersionedBackupArtifactStore {

    constructor(
        contentResolver: ContentResolver,
        treeUri: Uri,
        selectedSnapshotDocumentId: String? = null,
    ) : this(
        treeOps = AndroidDocumentsContractTreeOps(contentResolver, treeUri),
        selectedSnapshotDocumentId = selectedSnapshotDocumentId,
    )

    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

    private var activeStagedDocumentId: String? = null
    private var activeFinalFileName: String? = null
    private var lastCommittedDocumentId: String? = null

    override fun beginStagedBackup(backupId: UUID, createdAtEpochMillis: Long): String {
        val finalName = buildSnapshotFileName(backupId, createdAtEpochMillis)
        val tmpName = "$finalName$TMP_SUFFIX"
        val docId = treeOps.createDocument(tmpName, PSMSBAK_MIME_TYPE)
        activeStagedDocumentId = docId
        activeFinalFileName = finalName
        return tmpName
    }

    override fun openOutputStream(): OutputStream {
        val stagedId = activeStagedDocumentId
            ?: beginStagedBackup(UUID.randomUUID(), System.currentTimeMillis()).let {
                activeStagedDocumentId
                    ?: throw IllegalStateException("Failed to initialize staged SAF document")
            }
        return treeOps.openWriteTruncateStream(stagedId)
    }

    override fun openStagedInputStream(): InputStream {
        val stagedId = activeStagedDocumentId
            ?: throw IllegalStateException("No active staged .tmp backup to read")
        return treeOps.openInputStream(stagedId)
    }

    override fun abortStagedBackup() {
        val stagedId = activeStagedDocumentId
        activeStagedDocumentId = null
        activeFinalFileName = null
        if (stagedId != null) {
            treeOps.deleteDocument(stagedId)
        }
    }

    override fun commitStagedBackup(): SafSnapshotMetadata {
        val stagedId = activeStagedDocumentId
            ?: throw IllegalStateException("No active staged .tmp backup to commit")
        val finalName = activeFinalFileName
            ?: throw IllegalStateException("No target .psmsbak filename recorded for staged backup")
        val committed = treeOps.renameDocument(stagedId, finalName)
        activeStagedDocumentId = null
        activeFinalFileName = null
        lastCommittedDocumentId = committed.documentId
        return committed
    }

    override fun openInputStream(): InputStream {
        val targetId = selectedSnapshotDocumentId
            ?: lastCommittedDocumentId
            ?: listVerifiedSnapshots().firstOrNull()?.documentId
            ?: throw IOException("No verified .psmsbak snapshot available in SAF directory")
        return treeOps.openInputStream(targetId)
    }

    override fun listVerifiedSnapshots(): List<SafSnapshotMetadata> =
        treeOps.listDocuments()
            .filter { it.displayName.endsWith(PSMSBAK_EXTENSION) && !it.displayName.endsWith(TMP_SUFFIX) }
            .sortedWith(
                compareByDescending<SafSnapshotMetadata> { it.displayName }
                    .thenByDescending { it.lastModifiedEpochMillis },
            )

    override fun pruneSnapshots(keepLastN: Int): Int {
        require(keepLastN >= 1) { "keepLastN must be at least 1, got $keepLastN" }
        val snapshots = listVerifiedSnapshots()
        if (snapshots.size <= keepLastN) return 0
        var pruned = 0
        for (stale in snapshots.drop(keepLastN)) {
            if (treeOps.deleteDocument(stale.documentId)) {
                pruned++
            }
        }
        return pruned
    }

    companion object {
        const val PSMSBAK_EXTENSION = ".psmsbak"
        const val TMP_SUFFIX = ".tmp"
        const val PSMSBAK_MIME_TYPE = "application/octet-stream"

        private val TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC)

        fun buildSnapshotFileName(backupId: UUID, createdAtEpochMillis: Long): String {
            val timestamp = TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(createdAtEpochMillis))
            val shortId = backupId.toString().substringBefore('-')
            return "backup-$timestamp-$shortId$PSMSBAK_EXTENSION"
        }

        fun createOpenDocumentTreeIntent(): Intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                )
            }
    }
}

/**
 * Google Drive `appDataFolder` (`https://www.googleapis.com/auth/drive.appdata`) transport adapter.
 * Enforces both the `appDataFolder` parent constraint and flavor-level cloud backup policy,
 * staging and verifying candidate archives locally before uploading to [uploadSinkOpener].
 */
class GoogleDriveAppDataBackupStore(
    val parentFolder: String = APPDATA_FOLDER_NAME,
    private val uploadSinkOpener: () -> OutputStream,
    private val downloadSourceOpener: () -> InputStream,
    private val stagingDirectory: File = defaultFallbackStagingDir(),
) : BackupArtifactStore {
    init {
        require(parentFolder == APPDATA_FOLDER_NAME) {
            "Google Drive backups must target '$APPDATA_FOLDER_NAME' exclusively, got '$parentFolder'"
        }
    }

    override val storageKind: BackupStorageKind = BackupStorageKind.GOOGLE_DRIVE_APPDATA

    override fun openOutputStream(): OutputStream = uploadSinkOpener()

    override fun openInputStream(): InputStream = downloadSourceOpener()

    override fun beginStagedWrite(): StagedBackupWrite =
        TempFileFallbackStagedBackupWrite(store = this, stagingDir = stagingDirectory)

    companion object {
        const val APPDATA_FOLDER_NAME = "appDataFolder"
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    }
}

private class TempFileFallbackStagedBackupWrite(
    private val store: BackupArtifactStore,
    private val stagingDir: File = defaultFallbackStagingDir(),
) : StagedBackupWrite {
    override val requiresPostCommitVerification: Boolean = true

    private val stagedFile: File = run {
        stagingDir.mkdirs()
        File(stagingDir, "staged-backup.psmsbak.part-${UUID.randomUUID()}")
    }
    private var activeOut: SyncOnCloseFileOutputStream? = null
    private var finished: Boolean = false

    override fun openStagedOutputStream(): OutputStream {
        check(!finished) { "Staged backup write has already been committed or aborted" }
        stagingDir.mkdirs()
        return SyncOnCloseFileOutputStream(stagedFile).also { activeOut = it }
    }

    override fun openStagedInputStream(): InputStream {
        if (!stagedFile.exists()) {
            throw FileNotFoundException("Staged backup file does not exist: ${stagedFile.name}")
        }
        return FileInputStream(stagedFile)
    }

    override fun commit(verifyCommitted: (() -> Unit)?) {
        check(!finished) { "Staged backup write has already been committed or aborted" }
        if (!stagedFile.exists()) {
            throw IOException("Cannot commit missing staged backup file: ${stagedFile.name}")
        }
        activeOut?.close()
        activeOut = null
        val copyBuf = ByteArray(65_536)
        try {
            FileInputStream(stagedFile).use { input ->
                store.openOutputStream().use { out ->
                    while (true) {
                        val read = input.read(copyBuf)
                        if (read < 0) break
                        if (read == 0) continue
                        out.write(copyBuf, 0, read)
                    }
                    out.flush()
                }
            }
            verifyCommitted?.invoke()
            finished = true
        } finally {
            SecretMemory.zeroize(copyBuf)
            BackupStagingCleaner.secureZeroWipeAndDelete(stagedFile)
            finished = true
        }
    }

    override fun abort() {
        if (finished) return
        finished = true
        runCatching { activeOut?.abortWithoutSync() }
        activeOut = null
        BackupStagingCleaner.secureZeroWipeAndDelete(stagedFile)
    }
}

private class SyncOnCloseFileOutputStream(
    file: File,
) : FilterOutputStream(FileOutputStream(file)) {
    private val fos: FileOutputStream = out as FileOutputStream
    private var closed: Boolean = false

    override fun write(b: ByteArray, off: Int, len: Int) {
        fos.write(b, off, len)
    }

    override fun close() {
        if (closed) return
        closed = true
        var syncError: Throwable? = null
        try {
            fos.flush()
            fos.fd.sync()
        } catch (t: Throwable) {
            syncError = t
        } finally {
            try {
                fos.close()
            } catch (closeError: Throwable) {
                if (syncError == null) {
                    syncError = closeError
                } else {
                    syncError.addSuppressed(closeError)
                }
            }
        }
        if (syncError != null) {
            if (syncError is IOException) throw syncError
            throw IOException("Failed syncing staged backup output stream", syncError)
        }
    }

    fun abortWithoutSync() {
        if (closed) return
        closed = true
        runCatching { fos.close() }
    }
}

private fun atomicReplaceFile(source: File, target: File) {
    val sourcePath = source.toPath()
    val targetPath = target.toPath()
    try {
        Files.move(
            sourcePath,
            targetPath,
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(
            sourcePath,
            targetPath,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }
}

private fun syncDirectoryBestEffort(directory: File?) {
    if (directory == null || !directory.exists()) return
    runCatching {
        java.nio.channels.FileChannel.open(directory.toPath(), java.nio.file.StandardOpenOption.READ)
            .use { it.force(true) }
    }
}

private fun defaultFallbackStagingDir(): File {
    val baseTmp = System.getProperty("java.io.tmpdir") ?: "."
    return File(baseTmp, "privatesms-no-backup-staging").apply { mkdirs() }
}
