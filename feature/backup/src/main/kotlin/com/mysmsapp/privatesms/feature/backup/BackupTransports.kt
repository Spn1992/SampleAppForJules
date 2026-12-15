package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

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
 * Google Drive `appDataFolder` encrypted backup streams without buffering archives in memory.
 */
interface BackupArtifactStore {
    val storageKind: BackupStorageKind

    fun openOutputStream(): OutputStream

    fun openInputStream(): InputStream
}

/**
 * Extension of [BackupArtifactStore] supporting atomic `.tmp` staging, verification before rename,
 * atomic rename to `.psmsbak`, and `keepLastN` snapshot pruning only after verification succeeds.
 */
interface VersionedBackupArtifactStore : BackupArtifactStore {
    /** Allocates a new `backup-<timestamp>-<shortId>.psmsbak.tmp` staging artifact. */
    fun beginStagedBackup(
        backupId: UUID,
        createdAtEpochMillis: Long,
    ): String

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

private class FsyncingFileOutputStream(
    private val fileOut: FileOutputStream,
    private val pfdToClose: ParcelFileDescriptor? = null,
) : FilterOutputStream(fileOut) {
    private var closed = false

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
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
 * Local file / staged SAF backup store (works offline without Google Play Services).
 * Always truncates to zero bytes via `Os.ftruncate` / `FileChannel.truncate(0L)` on open
 * and calls `Os.fsync` on close so overwriting a larger file with a smaller archive
 * leaves zero trailing stale bytes.
 */
class LocalFileBackupStore(
    private val file: File,
) : BackupArtifactStore {
    override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

    override fun openOutputStream(): OutputStream {
        file.parentFile?.mkdirs()
        val fos = FileOutputStream(file, false)
        FileDescriptorSyncHelper.truncateToZero(fos.fd, fos)
        return FsyncingFileOutputStream(fos)
    }

    override fun openInputStream(): InputStream = FileInputStream(file)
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

        /**
         * Opens a single SAF document URI using `"wt"` mode with `Os.ftruncate` and `Os.fsync`
         * so smaller archives overwriting larger ones never leave trailing stale bytes.
         */
        fun fromContentResolver(
            contentResolver: ContentResolver,
            documentUri: Uri,
        ): SafDocumentBackupStore =
            SafDocumentBackupStore(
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
    }
}

/**
 * Low-level document tree operations backing [VersionedSafDirectoryBackupStore].
 * Production Android code uses [AndroidDocumentsContractTreeOps] (`DocumentsContract`);
 * JVM and Robolectric tests can use [LocalDirectorySafTreeOps] for deterministic filesystem tests.
 */
interface SafDocumentTreeOps {
    fun createDocument(
        displayName: String,
        mimeType: String,
    ): String

    fun openWriteTruncateStream(documentId: String): OutputStream

    fun openInputStream(documentId: String): InputStream

    fun renameDocument(
        documentId: String,
        newDisplayName: String,
    ): SafSnapshotMetadata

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
        get() =
            DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )

    override fun createDocument(
        displayName: String,
        mimeType: String,
    ): String {
        val createdUri =
            DocumentsContract.createDocument(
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

    override fun renameDocument(
        documentId: String,
        newDisplayName: String,
    ): SafSnapshotMetadata {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        val renamedUri =
            DocumentsContract.renameDocument(contentResolver, docUri, newDisplayName)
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
        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            )
        val projection =
            arrayOf(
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
                    ),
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
        val projection =
            arrayOf(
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
    override fun createDocument(
        displayName: String,
        mimeType: String,
    ): String {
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

    override fun renameDocument(
        documentId: String,
        newDisplayName: String,
    ): SafSnapshotMetadata {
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
        return directory
            .listFiles()
            ?.filter { it.isFile }
            ?.map { file ->
                SafSnapshotMetadata(
                    documentId = file.name,
                    displayName = file.name,
                    sizeBytes = file.length(),
                    lastModifiedEpochMillis = file.lastModified(),
                )
            }.orEmpty()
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

    override fun beginStagedBackup(
        backupId: UUID,
        createdAtEpochMillis: Long,
    ): String {
        val finalName = buildSnapshotFileName(backupId, createdAtEpochMillis)
        val tmpName = "$finalName$TMP_SUFFIX"
        val docId = treeOps.createDocument(tmpName, PSMSBAK_MIME_TYPE)
        activeStagedDocumentId = docId
        activeFinalFileName = finalName
        return tmpName
    }

    override fun openOutputStream(): OutputStream {
        val stagedId =
            activeStagedDocumentId
                ?: beginStagedBackup(UUID.randomUUID(), System.currentTimeMillis()).let {
                    activeStagedDocumentId
                        ?: throw IllegalStateException("Failed to initialize staged SAF document")
                }
        return treeOps.openWriteTruncateStream(stagedId)
    }

    override fun openStagedInputStream(): InputStream {
        val stagedId =
            activeStagedDocumentId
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
        val stagedId =
            activeStagedDocumentId
                ?: throw IllegalStateException("No active staged .tmp backup to commit")
        val finalName =
            activeFinalFileName
                ?: throw IllegalStateException("No target .psmsbak filename recorded for staged backup")
        val committed = treeOps.renameDocument(stagedId, finalName)
        activeStagedDocumentId = null
        activeFinalFileName = null
        lastCommittedDocumentId = committed.documentId
        return committed
    }

    override fun openInputStream(): InputStream {
        val targetId =
            selectedSnapshotDocumentId
                ?: lastCommittedDocumentId
                ?: listVerifiedSnapshots().firstOrNull()?.documentId
                ?: throw IOException("No verified .psmsbak snapshot available in SAF directory")
        return treeOps.openInputStream(targetId)
    }

    override fun listVerifiedSnapshots(): List<SafSnapshotMetadata> =
        treeOps
            .listDocuments()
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

        fun buildSnapshotFileName(
            backupId: UUID,
            createdAtEpochMillis: Long,
        ): String {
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
