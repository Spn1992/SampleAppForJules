package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.content.res.Resources
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupRetentionPolicy
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupVerificationResult
import com.mysmsapp.privatesms.feature.backup.ExtractedManifestBlobs
import com.mysmsapp.privatesms.feature.backup.MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.SafDocumentBackupStore
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.readBytesBounded
import com.mysmsapp.privatesms.feature.backup.storageIdOrNull
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.security.GeneralSecurityException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

data class SafArchiveEntry(
    val name: String,
    val uriString: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

class SafArchiveWriteSession(
    val outputStream: OutputStream,
    private val onComplete: () -> SafArchiveEntry,
) {
    fun complete(): SafArchiveEntry = onComplete()
}

interface SafBlobIndex {
    fun contains(sha256Hex: String): Boolean

    fun listBlobs(): Set<String>

    fun openInputStream(sha256Hex: String): InputStream

    fun writeBlobStream(
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long

    fun deleteBlob(sha256Hex: String): Boolean
}

interface SafTreeGateway {
    fun hasWritePermission(treeUri: String): Boolean

    fun openArchiveOutputStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
    ): SafArchiveWriteSession

    fun openArchiveInputStream(
        treeUri: String,
        fileUriOrName: String,
    ): InputStream

    fun listArchives(treeUri: String): List<SafArchiveEntry>

    fun deleteArchive(
        treeUri: String,
        fileUriOrName: String,
    ): Boolean

    // Sidecar blobs/ subfolder operations
    fun blobExists(
        treeUri: String,
        sha256Hex: String,
    ): Boolean

    fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long

    fun openBlobInputStream(
        treeUri: String,
        sha256Hex: String,
    ): InputStream

    fun listBlobs(treeUri: String): Set<String>

    fun deleteBlob(
        treeUri: String,
        sha256Hex: String,
    ): Boolean

    fun openBlobIndex(treeUri: String): SafBlobIndex =
        FallbackSafBlobIndex(
            gateway = this,
            treeUri = treeUri,
        )
}

internal object SafStorageErrorMessages {
    const val FOLDER_ACCESS_EXPIRED =
        "Backup folder access expired. Choose the backup folder again to restore access."
    const val UNABLE_TO_OPEN_FOLDER =
        "Unable to open the selected backup folder. Please choose the folder again."
    const val UNABLE_TO_CREATE_BACKUP_FILE =
        "Could not create the backup file in the selected folder."
    const val UNABLE_TO_WRITE_BACKUP_FILE =
        "Could not write to the backup file in the selected folder."
    const val BACKUP_FILE_NOT_FOUND =
        "Backup file could not be found in the selected folder."
    const val UNABLE_TO_READ_BACKUP_FILE =
        "Could not read the backup file from the selected folder."
    const val UNABLE_TO_ACCESS_ATTACHMENTS_FOLDER =
        "Could not access the media attachments folder inside the backup folder."
    const val UNABLE_TO_CREATE_ATTACHMENT =
        "Could not save a media attachment in the backup folder."
    const val UNABLE_TO_WRITE_ATTACHMENT =
        "Could not write a media attachment to the backup folder."
    const val ATTACHMENTS_FOLDER_NOT_FOUND =
        "Media attachments folder was not found in the backup folder."
    const val ATTACHMENT_NOT_FOUND =
        "A required media attachment could not be found in the backup folder."
    const val UNABLE_TO_READ_ATTACHMENT =
        "Could not read a media attachment from the backup folder."
    const val UNABLE_TO_VERIFY_BACKUP_FILE =
        "Backup file could not be verified in the selected folder."

    fun resolve(
        resources: Resources?,
        @StringRes resId: Int,
        fallback: String,
    ): String = resources?.getString(resId) ?: fallback

    fun folderAccessExpired(resources: Resources?): String =
        resolve(resources, R.string.backup_saf_error_folder_access_expired, FOLDER_ACCESS_EXPIRED)

    fun unableToVerifyBackupFile(resources: Resources?): String =
        resolve(resources, R.string.backup_saf_error_unable_to_verify_backup_file, UNABLE_TO_VERIFY_BACKUP_FILE)
}

class AndroidDocumentFileTreeGateway(
    private val context: Context,
) : SafTreeGateway {
    private fun msg(
        @StringRes resId: Int,
        fallback: String,
    ): String = SafStorageErrorMessages.resolve(context.resources, resId, fallback)

    override fun hasWritePermission(treeUri: String): Boolean {
        val uri = treeUri.toUri()
        if (!SafBackupFolderManager.hasPersistedReadWritePermission(context.contentResolver, uri)) {
            return false
        }
        val root = DocumentFile.fromTreeUri(context, uri) ?: return false
        return root.exists() && root.canRead() && root.canWrite()
    }

    override fun openArchiveOutputStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
    ): SafArchiveWriteSession {
        val uri = treeUri.toUri()
        if (!hasWritePermission(treeUri)) {
            throw SecurityException(
                msg(R.string.backup_saf_error_folder_access_expired, SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED),
            )
        }
        val root =
            DocumentFile.fromTreeUri(context, uri)
                ?: throw IOException(
                    msg(R.string.backup_saf_error_unable_to_open_folder, SafStorageErrorMessages.UNABLE_TO_OPEN_FOLDER),
                )

        root.findFile(fileName)?.delete()
        val created =
            root.createFile(PSMSBAK_MIME_TYPE, fileName)
                ?: throw IOException(
                    msg(
                        R.string.backup_saf_error_unable_to_create_backup_file,
                        SafStorageErrorMessages.UNABLE_TO_CREATE_BACKUP_FILE,
                    ),
                )

        val rawOut =
            context.contentResolver.openOutputStream(created.uri, "wt")
                ?: throw IOException(
                    msg(
                        R.string.backup_saf_error_unable_to_write_backup_file,
                        SafStorageErrorMessages.UNABLE_TO_WRITE_BACKUP_FILE,
                    ),
                )
        val countingOut = CountingOutputStream(rawOut)

        return SafArchiveWriteSession(
            outputStream = countingOut,
            onComplete = {
                SafArchiveEntry(
                    name = created.name ?: fileName,
                    uriString = created.uri.toString(),
                    sizeBytes = countingOut.bytesWritten,
                    lastModifiedEpochMs = created.lastModified().takeIf { it > 0L } ?: epochMs,
                )
            },
        )
    }

    override fun openArchiveInputStream(
        treeUri: String,
        fileUriOrName: String,
    ): InputStream {
        val targetUri =
            if (fileUriOrName.contains("://")) {
                fileUriOrName.toUri()
            } else {
                val root =
                    DocumentFile.fromTreeUri(context, treeUri.toUri())
                        ?: throw IOException(
                            msg(R.string.backup_saf_error_unable_to_open_folder, SafStorageErrorMessages.UNABLE_TO_OPEN_FOLDER),
                        )
                root.findFile(fileUriOrName)?.uri
                    ?: throw IOException(
                        msg(R.string.backup_saf_error_backup_file_not_found, SafStorageErrorMessages.BACKUP_FILE_NOT_FOUND),
                    )
            }
        return context.contentResolver.openInputStream(targetUri)
            ?: throw IOException(
                msg(
                    R.string.backup_saf_error_unable_to_read_backup_file,
                    SafStorageErrorMessages.UNABLE_TO_READ_BACKUP_FILE,
                ),
            )
    }

    override fun listArchives(treeUri: String): List<SafArchiveEntry> {
        val parsedTreeUri = treeUri.toUri()
        val rootDocId = resolveTreeRootDocumentId(parsedTreeUri) ?: return emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parsedTreeUri, rootDocId)
        val cursor = queryChildrenSafely(childrenUri, ARCHIVE_LIST_PROJECTION) ?: return emptyList()
        val entries = ArrayList<SafArchiveEntry>()
        cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val lastModIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (c.moveToNext()) {
                val docId = c.getStringOrNull(idIdx)
                val displayName = c.getStringOrNull(nameIdx)
                val mimeType = c.getStringOrNull(mimeIdx)
                if (docId.isNullOrBlank() ||
                    mimeType == DocumentsContract.Document.MIME_TYPE_DIR ||
                    displayName?.endsWith(PSMSBAK_EXTENSION) != true
                ) {
                    continue
                }
                val docUri = DocumentsContract.buildDocumentUriUsingTree(parsedTreeUri, docId)
                entries.add(
                    SafArchiveEntry(
                        name = displayName,
                        uriString = docUri.toString(),
                        sizeBytes = c.getLongOrDefault(sizeIdx, 0L),
                        lastModifiedEpochMs = c.getLongOrDefault(lastModIdx, 0L),
                    ),
                )
            }
        }
        return entries.sortedWith(
            compareByDescending<SafArchiveEntry> { it.lastModifiedEpochMs }
                .thenByDescending { it.name },
        )
    }

    override fun deleteArchive(
        treeUri: String,
        fileUriOrName: String,
    ): Boolean {
        val targetUri =
            if (fileUriOrName.contains("://")) {
                fileUriOrName.toUri()
            } else {
                findArchiveDocumentUriByName(treeUri.toUri(), fileUriOrName) ?: return false
            }
        return deleteDocumentSafely(targetUri)
    }

    private fun resolveTreeRootDocumentId(parsedTreeUri: Uri): String? =
        try {
            DocumentsContract.getTreeDocumentId(parsedTreeUri)?.takeIf { it.isNotBlank() }
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun queryChildrenSafely(
        childrenUri: Uri,
        projection: Array<String>,
    ) = try {
        context.contentResolver.query(childrenUri, projection, null, null, null)
    } catch (_: FileNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun findArchiveDocumentUriByName(
        parsedTreeUri: Uri,
        fileName: String,
    ): Uri? {
        val rootDocId = resolveTreeRootDocumentId(parsedTreeUri) ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(parsedTreeUri, rootDocId)
        val cursor = queryChildrenSafely(childrenUri, ARCHIVE_NAME_LOOKUP_PROJECTION) ?: return null
        return cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            var foundUri: Uri? = null
            while (c.moveToNext() && foundUri == null) {
                val displayName = c.getStringOrNull(nameIdx)
                val docId = c.getStringOrNull(idIdx)
                if (displayName == fileName && !docId.isNullOrBlank()) {
                    foundUri = DocumentsContract.buildDocumentUriUsingTree(parsedTreeUri, docId)
                }
            }
            foundUri
        }
    }

    private fun deleteDocumentSafely(targetUri: Uri): Boolean =
        try {
            DocumentsContract.deleteDocument(context.contentResolver, targetUri)
        } catch (_: FileNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

    private fun Cursor.getStringOrNull(index: Int): String? = if (index >= 0 && !isNull(index)) getString(index) else null

    private fun Cursor.getLongOrDefault(
        index: Int,
        defaultValue: Long,
    ): Long = if (index >= 0 && !isNull(index)) getLong(index) else defaultValue

    override fun blobExists(
        treeUri: String,
        sha256Hex: String,
    ): Boolean {
        val blobsDir = findBlobsDir(treeUri, createIfMissing = false) ?: return false
        val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
        val existing = blobsDir.findFile(fileName)
        return existing != null && existing.isFile && existing.exists()
    }

    override fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException(
                msg(R.string.backup_saf_error_folder_access_expired, SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED),
            )
        }
        val blobsDir =
            findBlobsDir(treeUri, createIfMissing = true)
                ?: throw IOException(
                    msg(
                        R.string.backup_saf_error_unable_to_access_attachments_folder,
                        SafStorageErrorMessages.UNABLE_TO_ACCESS_ATTACHMENTS_FOLDER,
                    ),
                )
        val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
        blobsDir.findFile(fileName)?.delete()
        val created =
            blobsDir.createFile(PSMSBAK_MIME_TYPE, fileName)
                ?: throw IOException(
                    msg(
                        R.string.backup_saf_error_unable_to_create_attachment,
                        SafStorageErrorMessages.UNABLE_TO_CREATE_ATTACHMENT,
                    ),
                )

        val rawOut =
            context.contentResolver.openOutputStream(created.uri, "wt")
                ?: throw IOException(
                    msg(
                        R.string.backup_saf_error_unable_to_write_attachment,
                        SafStorageErrorMessages.UNABLE_TO_WRITE_ATTACHMENT,
                    ),
                )
        val countingOut = CountingOutputStream(rawOut)
        try {
            countingOut.use { out ->
                writer(out)
                out.flush()
            }
            return countingOut.bytesWritten
        } catch (t: Throwable) {
            created.delete()
            throw t
        }
    }

    override fun openBlobInputStream(
        treeUri: String,
        sha256Hex: String,
    ): InputStream {
        val blobsDir =
            findBlobsDir(treeUri, createIfMissing = false)
                ?: throw IOException(
                    msg(
                        R.string.backup_saf_error_attachments_folder_not_found,
                        SafStorageErrorMessages.ATTACHMENTS_FOLDER_NOT_FOUND,
                    ),
                )
        val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
        val blobFile =
            blobsDir.findFile(fileName)
                ?: throw IOException(
                    msg(R.string.backup_saf_error_attachment_not_found, SafStorageErrorMessages.ATTACHMENT_NOT_FOUND),
                )
        return context.contentResolver.openInputStream(blobFile.uri)
            ?: throw IOException(
                msg(
                    R.string.backup_saf_error_unable_to_read_attachment,
                    SafStorageErrorMessages.UNABLE_TO_READ_ATTACHMENT,
                ),
            )
    }

    override fun listBlobs(treeUri: String): Set<String> {
        val blobsDir = findBlobsDir(treeUri, createIfMissing = false) ?: return emptySet()
        return blobsDir
            .listFiles()
            .asSequence()
            .filter { it.isFile }
            .mapNotNull { file -> parseBlobShaFromName(file.name) }
            .toSet()
    }

    override fun deleteBlob(
        treeUri: String,
        sha256Hex: String,
    ): Boolean {
        val blobsDir = findBlobsDir(treeUri, createIfMissing = false) ?: return false
        val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
        return blobsDir.findFile(fileName)?.delete() == true
    }

    override fun openBlobIndex(treeUri: String): SafBlobIndex =
        AndroidSafBlobIndex(
            context = context,
            treeUri = treeUri.toUri(),
            checkWritePermission = { hasWritePermission(treeUri) },
        )

    private fun findBlobsDir(
        treeUri: String,
        createIfMissing: Boolean,
    ): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, treeUri.toUri()) ?: return null
        val existing = root.findFile(SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
        if (existing != null && existing.isDirectory) return existing
        if (!createIfMissing) return null
        return root.createDirectory(SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
    }

    companion object {
        const val PSMSBAK_EXTENSION = ".psmsbak"
        const val PSMSBAK_MIME_TYPE = "application/octet-stream"
        internal val ARCHIVE_LIST_PROJECTION: Array<String> =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
        internal val ARCHIVE_NAME_LOOKUP_PROJECTION: Array<String> =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            )
    }
}

data class SafWriteAndVerifyResult(
    val writtenEntry: SafArchiveEntry,
    val verifiedPayloadSha256: String,
    val rotatedOutCount: Int,
    val retainedArchiveCount: Int,
    val prunedBlobCount: Int = 0,
)

data class SafArchiveVerificationResult(
    val verifiedEntry: SafArchiveEntry,
    val verifiedPayloadSha256: String,
    val plaintextByteCount: Long,
    val archiveCreatedAtEpochMs: Long,
    val verifiedBlobCount: Int = 0,
)

data class SafDeleteArchiveResult(
    val deletedArchive: SafArchiveEntry,
    val remainingArchives: List<SafArchiveEntry>,
    val prunedBlobCount: Int,
    val skippedBlobPruningReason: String? = null,
)

/**
 * Result of a single pre-backup scan over retained SAF archives, reused across both
 * incremental blob-key seeding and post-rotation mark-and-sweep GC.
 */
data class RetainedArchiveBlobScan(
    val existingBlobRefs: Map<String, SidecarBlobReference> = emptyMap(),
    val referencedShasByArchiveUri: Map<String, Set<String>> = emptyMap(),
    val unauthenticatedArchiveUris: Set<String> = emptySet(),
)

class SafBackupStorage(
    val gateway: SafTreeGateway,
    private val logger: PrivacySafeLogger,
    private val streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
    private val resources: Resources? = null,
) {
    private val timestampFormatter =
        DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC)

    fun listBackups(treeUri: String): List<SafArchiveEntry> = gateway.listArchives(treeUri)

    fun openBackupStream(
        treeUri: String,
        fileUriOrName: String,
    ): InputStream = gateway.openArchiveInputStream(treeUri, fileUriOrName)

    fun blobExists(
        treeUri: String,
        sha256Hex: String,
    ): Boolean = gateway.blobExists(treeUri, sha256Hex)

    fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long = gateway.writeBlobStream(treeUri, sha256Hex, writer)

    fun openBlobStream(
        treeUri: String,
        sha256Hex: String,
    ): InputStream = gateway.openBlobInputStream(treeUri, sha256Hex)

    fun listBlobs(treeUri: String): Set<String> = gateway.listBlobs(treeUri)

    fun openBlobIndex(treeUri: String): SafBlobIndex = gateway.openBlobIndex(treeUri)

    /**
     * Deletes a single `.psmsbak` archive in [treeUri] and safely prunes unreferenced sidecar blobs
     * ONLY when zero archives remain or all remaining archives verify cleanly.
     *
     * Copies and zeroizes [passphrase] in a `finally` block. If saved credentials are missing or
     * any remaining archive fails verification, the selected archive remains deleted, sidecar blob
     * pruning is skipped, and [SafDeleteArchiveResult.skippedBlobPruningReason] explains that local
     * attachments were kept safely.
     */
    fun deleteArchiveWithSafeBlobPruning(
        treeUri: String,
        archive: SafArchiveEntry,
        passphrase: CharArray? = null,
        recoveryKey: RecoveryKey? = null,
    ): SafDeleteArchiveResult {
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_delete_permission_missing")
            throw SecurityException(SafStorageErrorMessages.folderAccessExpired(resources))
        }
        val deleted = gateway.deleteArchive(treeUri, archive.uriString)
        if (!deleted) {
            logger.error("saf_backup_delete_failed")
            throw IOException(
                resources?.getString(R.string.backup_saf_delete_single_error, archive.name)
                    ?: "Could not delete ${archive.name} from the backup folder. Please try again.",
            )
        }
        val remainingArchives = gateway.listArchives(treeUri)
        val passphraseCopy = passphrase?.copyOf()
        val (prunedCount, skippedReason) =
            try {
                pruneSidecarBlobsAfterSingleDelete(
                    treeUri = treeUri,
                    remainingArchives = remainingArchives,
                    passphrase = passphraseCopy,
                    recoveryKey = recoveryKey,
                )
            } finally {
                passphraseCopy?.let(SecretMemory::zeroize)
            }
        logger.info(
            event = "saf_backup_archive_deleted",
            attributes =
                mapOf(
                    "remainingArchiveCount" to remainingArchives.size.toString(),
                    "prunedBlobCount" to prunedCount.toString(),
                    "skippedPruning" to (skippedReason != null).toString(),
                ),
        )
        return SafDeleteArchiveResult(
            deletedArchive = archive,
            remainingArchives = remainingArchives,
            prunedBlobCount = prunedCount,
            skippedBlobPruningReason = skippedReason,
        )
    }

    private fun pruneSidecarBlobsAfterSingleDelete(
        treeUri: String,
        remainingArchives: List<SafArchiveEntry>,
        passphrase: CharArray?,
        recoveryKey: RecoveryKey?,
    ): Pair<Int, String?> {
        if (remainingArchives.isEmpty()) {
            val blobIndex = gateway.openBlobIndex(treeUri)
            val (pruned, _) =
                markAndSweepSidecarBlobs(
                    treeUri = treeUri,
                    retainedArchives = emptyList(),
                    finalizedArchiveUri = "",
                    passphrase = null,
                    recoveryKey = null,
                    blobIndex = blobIndex,
                )
            return pruned to null
        }
        if (passphrase == null && recoveryKey == null) {
            logger.warn("saf_blob_gc_skipped_missing_credentials")
            val reason =
                resources?.getString(R.string.backup_saf_delete_verify_remaining_skipped)
                    ?: "Could not verify remaining local backups; local attachments were kept safely."
            return 0 to reason
        }
        val blobIndex = gateway.openBlobIndex(treeUri)
        val existingBlobs = blobIndex.listBlobs()
        val (pruned, verified) =
            markAndSweepSidecarBlobs(
                treeUri = treeUri,
                retainedArchives = remainingArchives,
                finalizedArchiveUri = "",
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                blobIndex = blobIndex,
            )
        if (existingBlobs.isNotEmpty() && !verified) {
            val reason =
                resources?.getString(R.string.backup_saf_delete_some_remaining_skipped)
                    ?: "Some remaining local backups could not be verified; local attachments were kept safely."
            return 0 to reason
        }
        return pruned to null
    }

    /**
     * Locates the latest `.psmsbak` archive in [treeUri] and verifies its authenticated decryption
     * and SHA-256 integrity without writing any plaintext bytes to disk or modifying any files.
     * Prefers Slot 2 ([recoveryKey]) and falls back to Slot 1 ([passphrase]) if Slot 2 fails.
     */
    fun verifyLatestBackup(
        treeUri: String,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): SafArchiveVerificationResult {
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_verify_permission_missing")
            throw SecurityException(SafStorageErrorMessages.folderAccessExpired(resources))
        }
        val latestArchive =
            gateway.listArchives(treeUri).firstOrNull()
                ?: throw IOException(
                    SafStorageErrorMessages.resolve(
                        resources,
                        R.string.backup_saf_error_backup_file_not_found,
                        SafStorageErrorMessages.BACKUP_FILE_NOT_FOUND,
                    ),
                )

        return try {
            val result = verifyArchiveEntry(treeUri, latestArchive, passphrase, recoveryKey)
            logger.info(
                event = "saf_backup_verified_on_demand",
                attributes = mapOf("sizeBytes" to latestArchive.sizeBytes.toString()),
            )
            result
        } catch (e: Exception) {
            logger.error("saf_backup_on_demand_verification_failed")
            throw e
        }
    }

    private fun verifyArchiveEntry(
        treeUri: String,
        archive: SafArchiveEntry,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): SafArchiveVerificationResult =
        gateway.openArchiveInputStream(treeUri, archive.uriString).use { raw ->
            val pushback = PushbackInputStream(raw, 8)
            val prefix = ByteArray(8)
            val read = pushback.read(prefix)
            if (read > 0) pushback.unread(prefix, 0, read)

            when {
                read == 8 && PsmsbakArchiveCodec.hasStreamingMagic(prefix) ->
                    verifyStreamingArchivePreferSlot2(treeUri, archive, pushback, passphrase, recoveryKey)
                read == 8 && PsmsbakArchiveCodec.hasLegacyMagic(prefix) -> {
                    val passphraseCopy = passphrase.copyOf()
                    try {
                        val bytes = pushback.readBytesBounded(MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES)
                        val verified =
                            PsmsbakArchiveCodec.decryptAndVerify(
                                archiveBytes = bytes,
                                credential = CoreBackupUnlockCredential.Passphrase(passphraseCopy),
                            )
                        SafArchiveVerificationResult(
                            verifiedEntry = archive,
                            verifiedPayloadSha256 = verified.header.payloadSha256Hex,
                            plaintextByteCount = bytes.size.toLong(),
                            archiveCreatedAtEpochMs = verified.header.createdAtEpochMs,
                            verifiedBlobCount = 0,
                        )
                    } finally {
                        SecretMemory.zeroize(passphraseCopy)
                    }
                }
                else ->
                    throw GeneralSecurityException(SafStorageErrorMessages.unableToVerifyBackupFile(resources))
            }
        }

    private fun verifyStreamingArchivePreferSlot2(
        treeUri: String,
        archive: SafArchiveEntry,
        pushback: PushbackInputStream,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): SafArchiveVerificationResult {
        val (verified, extractedBlobs) =
            verifyStreamingManifestPreferSlot2(treeUri, archive, pushback, passphrase, recoveryKey)
        val verifiedBlobCount = verifyReferencedSidecarBlobs(treeUri, extractedBlobs)
        return SafArchiveVerificationResult(
            verifiedEntry = archive,
            verifiedPayloadSha256 = verified.plaintextSha256Hex,
            plaintextByteCount = verified.plaintextByteCount,
            archiveCreatedAtEpochMs = verified.createdAtEpochMillis,
            verifiedBlobCount = verifiedBlobCount,
        )
    }

    private fun verifyStreamingManifestPreferSlot2(
        treeUri: String,
        archive: SafArchiveEntry,
        pushback: PushbackInputStream,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): Pair<BackupVerificationResult, ExtractedManifestBlobs> =
        try {
            streamingEngine.verifyArchiveStream(
                encryptedInputStream = pushback,
                credential = StreamingUnlockCredential.PrintableRecoveryKey(recoveryKey),
            ) { decrypted ->
                BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
            }
        } catch (_: GeneralSecurityException) {
            val passphraseCopy = passphrase.copyOf()
            try {
                gateway.openArchiveInputStream(treeUri, archive.uriString).use { retryRaw ->
                    streamingEngine.verifyArchiveStream(
                        encryptedInputStream = retryRaw,
                        credential = StreamingUnlockCredential.Passphrase(passphraseCopy),
                    ) { decrypted ->
                        BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
                    }
                }
            } finally {
                SecretMemory.zeroize(passphraseCopy)
            }
        }

    private fun verifyReferencedSidecarBlobs(
        treeUri: String,
        extractedBlobs: ExtractedManifestBlobs,
    ): Int {
        if (extractedBlobs.referencedBlobShas.isEmpty()) {
            return 0
        }
        val blobIndex = gateway.openBlobIndex(treeUri)
        var verifiedCount = 0
        for (sha in extractedBlobs.referencedBlobShas) {
            val blobRef =
                extractedBlobs.blobReferencesBySha[sha]
                    ?: throw GeneralSecurityException(
                        "Backup manifest is missing sidecar blob key reference",
                    )
            val storageId = blobRef.storageIdOrNull()
            val resolvedBlobId =
                when {
                    storageId != null && blobIndex.contains(storageId) -> storageId
                    blobIndex.contains(sha) -> sha
                    else -> throw FileNotFoundException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
                }
            val originBackupId =
                try {
                    UUID.fromString(blobRef.originBackupId)
                } catch (e: IllegalArgumentException) {
                    throw GeneralSecurityException("Malformed sidecar blob originBackupId UUID", e)
                }
            blobIndex.openInputStream(resolvedBlobId).use { blobStream ->
                SidecarBlobCipher.verifyBlob(
                    ciphertextInput = blobStream,
                    keyBase64 = blobRef.keyBase64,
                    expectedSha256Hex = sha,
                    originBackupId = originBackupId,
                )
            }
            verifiedCount++
        }
        return verifiedCount
    }

    /**
     * Performs a single scan over pre-existing retained `PSMSBK01` archives (newest-first),
     * preferring Slot 2 (`HKDF-SHA256`) via [recoveryKey] and falling back to Slot 1 (`Argon2id`)
     * only when Slot 2 unwrapping fails with [GeneralSecurityException].
     *
     * Collects both incremental per-blob key references (for blobs already on disk) and per-archive
     * referenced blob SHA-256 sets so post-rotation mark-and-sweep GC never re-decrypts retained
     * archives. Returns immediately with zero archive reads when `blobs/` is empty.
     */
    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    fun scanRetainedArchiveBlobs(
        treeUri: String,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        blobIndex: SafBlobIndex? = null,
        retentionPolicy: BackupRetentionPolicy? = null,
        nowEpochMs: Long? = null,
    ): RetainedArchiveBlobScan {
        val existingOnDisk = blobIndex?.listBlobs() ?: gateway.listBlobs(treeUri)
        if (existingOnDisk.isEmpty()) {
            return RetainedArchiveBlobScan()
        }

        val knownRefs = LinkedHashMap<String, SidecarBlobReference>()
        val referencedShasByArchiveUri = LinkedHashMap<String, Set<String>>()
        val unauthenticatedArchiveUris = LinkedHashSet<String>()
        val archivesToScan = filterArchivesForPreScan(gateway.listArchives(treeUri), retentionPolicy, nowEpochMs)

        for (archive in archivesToScan) {
            if (retentionPolicy != null && knownRefs.size >= existingOnDisk.size) {
                break
            }
            try {
                val extracted =
                    extractManifestBlobsFromArchive(
                        gateway = gateway,
                        streamingEngine = streamingEngine,
                        treeUri = treeUri,
                        archive = archive,
                        passphrase = passphrase,
                        recoveryKey = recoveryKey,
                    )
                referencedShasByArchiveUri[archive.uriString] = extracted.referencedBlobStorageIds
                recordKnownBlobRefs(existingOnDisk, extracted.blobReferencesBySha, knownRefs)
            } catch (_: Exception) {
                unauthenticatedArchiveUris.add(archive.uriString)
            }
        }
        return RetainedArchiveBlobScan(
            existingBlobRefs = knownRefs,
            referencedShasByArchiveUri = referencedShasByArchiveUri,
            unauthenticatedArchiveUris = unauthenticatedArchiveUris,
        )
    }

    private fun filterArchivesForPreScan(
        archives: List<SafArchiveEntry>,
        retentionPolicy: BackupRetentionPolicy?,
        nowEpochMs: Long?,
    ): List<SafArchiveEntry> {
        if (retentionPolicy?.mode != BackupRetentionMode.DAYS || nowEpochMs == null) {
            return archives
        }
        val cutoffEpochMs = computeDaysRetentionCutoffEpochMs(retentionPolicy, nowEpochMs)
        return archives.filterNot { entry -> isExpiredForDaysRetention(entry, cutoffEpochMs) }
    }

    private fun computeDaysRetentionCutoffEpochMs(
        retentionPolicy: BackupRetentionPolicy,
        nowEpochMs: Long,
    ): Long {
        val maxAgeDays = retentionPolicy.maxAgeDays.coerceAtLeast(1)
        return nowEpochMs - (maxAgeDays.toLong() * BackupRetentionPolicy.MILLIS_PER_DAY)
    }

    private fun isExpiredForDaysRetention(
        entry: SafArchiveEntry,
        cutoffEpochMs: Long,
    ): Boolean = entry.lastModifiedEpochMs > 0L && entry.lastModifiedEpochMs < cutoffEpochMs

    private fun recordKnownBlobRefs(
        existingOnDisk: Set<String>,
        extractedRefs: Map<String, SidecarBlobReference>,
        target: MutableMap<String, SidecarBlobReference>,
    ) {
        for ((sha, ref) in extractedRefs) {
            val storageId = ref.storageIdOrNull()
            if (storageId != null && storageId in existingOnDisk && sha !in target) {
                target[sha] = ref
            }
        }
    }

    /**
     * Streams a new `PSMSBK01` encrypted archive to SAF, runs mandatory post-write decrypt +
     * SHA-256 verification via [StreamingBackupEngine], rotates `.psmsbak` archives beyond
     * [keepLastN], and executes safe mark-and-sweep garbage collection on `blobs/`.
     *
     * Safe pruning invariant: never deletes a sidecar blob unless ALL retained `.psmsbak` manifests
     * are authenticated and confirm zero remaining references.
     */
    @Suppress("LongParameterList")
    suspend fun writeStreamVerifyAndRotateSuspend(
        treeUri: String,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        keepLastN: Int,
        nowEpochMs: Long,
        blobIndex: SafBlobIndex? = null,
        preScannedArchiveBlobs: RetainedArchiveBlobScan? = null,
        newArchiveReferencedBlobShasProvider: (() -> Set<String>)? = null,
        retentionPolicy: BackupRetentionPolicy =
            BackupRetentionPolicy(
                mode = BackupRetentionMode.COUNT,
                keepLastN = keepLastN,
            ),
        writePlaintextNdjson: suspend (OutputStream) -> Unit,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException(SafStorageErrorMessages.folderAccessExpired(resources))
        }

        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"
        var writtenEntry: SafArchiveEntry? = null
        val store = createArchiveBackupStore(treeUri, fileName, nowEpochMs, { writtenEntry }, { writtenEntry = it })

        val summary =
            try {
                streamingEngine.createAndVerifyBackupSuspend(
                    destinationStore = store,
                    passphrase = passphrase.copyOf(),
                    recoveryKey = recoveryKey,
                    argon2Config = argon2Config,
                    backupId = backupId,
                    createdAtEpochMillis = nowEpochMs,
                    writePlaintext = writePlaintextNdjson,
                )
            } catch (e: Exception) {
                gateway.deleteArchive(treeUri, writtenEntry?.uriString ?: fileName)
                logger.error("saf_backup_verification_failed")
                throw e
            }

        val finalizedEntry =
            writtenEntry
                ?: gateway.listArchives(treeUri).firstOrNull { it.name == fileName }
                ?: throw IOException(SafStorageErrorMessages.unableToVerifyBackupFile(resources))

        val rotatedCount = rotateStaleArchives(treeUri, retentionPolicy, nowEpochMs)
        val retainedArchives = gateway.listArchives(treeUri)
        val (prunedBlobCount, _) =
            markAndSweepSidecarBlobs(
                treeUri = treeUri,
                retainedArchives = retainedArchives,
                finalizedArchiveUri = finalizedEntry.uriString,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                blobIndex = blobIndex,
                preScannedArchiveBlobs = preScannedArchiveBlobs,
                newArchiveReferencedBlobShas = newArchiveReferencedBlobShasProvider?.invoke(),
            )

        logBackupVerifiedAndRotated(finalizedEntry.sizeBytes, rotatedCount, retainedArchives.size, prunedBlobCount)

        return SafWriteAndVerifyResult(
            writtenEntry = finalizedEntry,
            verifiedPayloadSha256 = summary.plaintextSha256Hex,
            rotatedOutCount = rotatedCount,
            retainedArchiveCount = retainedArchives.size,
            prunedBlobCount = prunedBlobCount,
        )
    }

    private fun logBackupVerifiedAndRotated(
        sizeBytes: Long,
        rotatedCount: Int,
        archiveCount: Int,
        prunedBlobCount: Int,
    ) {
        logger.info(
            event = "saf_backup_verified_and_rotated",
            attributes =
                mapOf(
                    "sizeBytes" to sizeBytes.toString(),
                    "rotatedCount" to rotatedCount.toString(),
                    "archiveCount" to archiveCount.toString(),
                    "prunedBlobCount" to prunedBlobCount.toString(),
                ),
        )
    }

    private fun createArchiveBackupStore(
        treeUri: String,
        fileName: String,
        nowEpochMs: Long,
        getWrittenEntry: () -> SafArchiveEntry?,
        setWrittenEntry: (SafArchiveEntry) -> Unit,
    ): SafDocumentBackupStore =
        SafDocumentBackupStore(
            outputOpener = {
                val session = gateway.openArchiveOutputStream(treeUri, fileName, nowEpochMs)
                object : FilterOutputStream(session.outputStream) {
                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        out.write(b, off, len)
                    }

                    override fun close() {
                        super.close()
                        setWrittenEntry(session.complete())
                    }
                }
            },
            inputOpener = {
                val target = getWrittenEntry()?.uriString ?: fileName
                gateway.openArchiveInputStream(treeUri, target)
            },
        )

    internal fun rotateStaleArchives(
        treeUri: String,
        retentionPolicy: BackupRetentionPolicy,
        nowEpochMs: Long,
    ): Int {
        val allArchives = gateway.listArchives(treeUri)
        if (allArchives.size <= BackupRetentionPolicy.MIN_RETAINED_ARCHIVES) return 0
        val staleArchives =
            when (retentionPolicy.mode) {
                BackupRetentionMode.COUNT -> {
                    val keepCount = retentionPolicy.keepLastN.coerceAtLeast(BackupRetentionPolicy.MIN_RETAINED_ARCHIVES)
                    if (allArchives.size <= keepCount) emptyList() else allArchives.drop(keepCount)
                }
                BackupRetentionMode.DAYS -> {
                    val cutoffEpochMs = computeDaysRetentionCutoffEpochMs(retentionPolicy, nowEpochMs)
                    val newestFirst = allArchives.sortedByDescending { it.lastModifiedEpochMs }
                    newestFirst.drop(BackupRetentionPolicy.MIN_RETAINED_ARCHIVES).filter { entry ->
                        isExpiredForDaysRetention(entry, cutoffEpochMs)
                    }
                }
            }
        var rotatedCount = 0
        for (stale in staleArchives) {
            if (gateway.deleteArchive(treeUri, stale.uriString)) {
                rotatedCount++
            }
        }
        return rotatedCount
    }

    /**
     * Mark-and-sweep garbage collection for `blobs/<sha256>.psmsblob`.
     *
     * Marks every blob SHA-256 referenced by ANY retained `.psmsbak` archive. Returns early when
     * `blobs/` is empty or all blobs on disk are already referenced by the newly written archive.
     * Reuses in-memory references for the newly verified archive and pre-scanned results for older
     * retained archives. If ANY retained archive fails authentication or parsing, aborts sweep and
     * deletes zero blobs.
     */
    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private fun markAndSweepSidecarBlobs(
        treeUri: String,
        retainedArchives: List<SafArchiveEntry>,
        finalizedArchiveUri: String,
        passphrase: CharArray?,
        recoveryKey: RecoveryKey?,
        blobIndex: SafBlobIndex? = null,
        preScannedArchiveBlobs: RetainedArchiveBlobScan? = null,
        newArchiveReferencedBlobShas: Set<String>? = null,
    ): Pair<Int, Boolean> {
        val existingBlobs = blobIndex?.listBlobs() ?: gateway.listBlobs(treeUri)
        if (existingBlobs.isEmpty()) {
            return 0 to true
        }
        if (newArchiveReferencedBlobShas != null &&
            existingBlobs.all { it in newArchiveReferencedBlobShas }
        ) {
            return 0 to true
        }

        val referencedBlobs =
            collectRetainedReferencedBlobs(
                treeUri = treeUri,
                retainedArchives = retainedArchives,
                finalizedArchiveUri = finalizedArchiveUri,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
                preScannedArchiveBlobs = preScannedArchiveBlobs,
                newArchiveReferencedBlobShas = newArchiveReferencedBlobShas,
            ) ?: return 0 to false

        var prunedCount = 0
        for (blobSha in existingBlobs) {
            if (blobSha !in referencedBlobs) {
                val deleted = blobIndex?.deleteBlob(blobSha) ?: gateway.deleteBlob(treeUri, blobSha)
                if (deleted) {
                    prunedCount++
                }
            }
        }
        return prunedCount to true
    }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private fun collectRetainedReferencedBlobs(
        treeUri: String,
        retainedArchives: List<SafArchiveEntry>,
        finalizedArchiveUri: String,
        passphrase: CharArray?,
        recoveryKey: RecoveryKey?,
        preScannedArchiveBlobs: RetainedArchiveBlobScan?,
        newArchiveReferencedBlobShas: Set<String>?,
    ): Set<String>? {
        val referencedBlobs = LinkedHashSet<String>()
        for (archive in retainedArchives) {
            val archiveRefs =
                resolveArchiveReferencedBlobs(
                    treeUri = treeUri,
                    archive = archive,
                    finalizedArchiveUri = finalizedArchiveUri,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                    preScannedArchiveBlobs = preScannedArchiveBlobs,
                    newArchiveReferencedBlobShas = newArchiveReferencedBlobShas,
                )
            if (archiveRefs == null) {
                // Safe pruning guardrail: abort sweep if ANY retained manifest cannot confirm its references.
                logger.warn("saf_blob_gc_aborted_unverified_retained_archive")
                return null
            }
            referencedBlobs.addAll(archiveRefs)
        }
        return referencedBlobs
    }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private fun resolveArchiveReferencedBlobs(
        treeUri: String,
        archive: SafArchiveEntry,
        finalizedArchiveUri: String,
        passphrase: CharArray?,
        recoveryKey: RecoveryKey?,
        preScannedArchiveBlobs: RetainedArchiveBlobScan?,
        newArchiveReferencedBlobShas: Set<String>?,
    ): Set<String>? {
        if (archive.uriString == finalizedArchiveUri && newArchiveReferencedBlobShas != null) {
            return newArchiveReferencedBlobShas
        }
        if (preScannedArchiveBlobs != null) {
            if (archive.uriString in preScannedArchiveBlobs.unauthenticatedArchiveUris) {
                return null
            }
            preScannedArchiveBlobs.referencedShasByArchiveUri[archive.uriString]?.let { cached ->
                return cached
            }
        }
        return try {
            extractManifestBlobsFromArchive(
                gateway = gateway,
                streamingEngine = streamingEngine,
                treeUri = treeUri,
                archive = archive,
                passphrase = passphrase,
                recoveryKey = recoveryKey,
            ).referencedBlobStorageIds
        } catch (_: Exception) {
            null
        }
    }
}

@Suppress("LongParameterList")
private fun extractManifestBlobsFromArchive(
    gateway: SafTreeGateway,
    streamingEngine: StreamingBackupEngine,
    treeUri: String,
    archive: SafArchiveEntry,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
): ExtractedManifestBlobs =
    gateway.openArchiveInputStream(treeUri, archive.uriString).use { raw ->
        val pushback = PushbackInputStream(raw, 8)
        val prefix = ByteArray(8)
        val read = pushback.read(prefix)
        if (read > 0) pushback.unread(prefix, 0, read)

        when {
            read == 8 && PsmsbakArchiveCodec.hasStreamingMagic(prefix) ->
                extractStreamingManifestBlobsPreferSlot2(
                    gateway = gateway,
                    streamingEngine = streamingEngine,
                    treeUri = treeUri,
                    archiveUri = archive.uriString,
                    pushback = pushback,
                    passphrase = passphrase,
                    recoveryKey = recoveryKey,
                )
            read == 8 && PsmsbakArchiveCodec.hasLegacyMagic(prefix) -> {
                // Legacy PSMSBAK1 archives carry no sidecar blobs; verify readability before continuing.
                val bytes = pushback.readBytesBounded(MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES)
                val credential =
                    when {
                        passphrase != null -> CoreBackupUnlockCredential.Passphrase(passphrase)
                        recoveryKey != null -> CoreBackupUnlockCredential.RecoveryKey(recoveryKey.printableCode)
                        else -> throw GeneralSecurityException("No backup credentials available to verify retained archive")
                    }
                PsmsbakArchiveCodec.decryptAndVerify(
                    archiveBytes = bytes,
                    credential = credential,
                )
                ExtractedManifestBlobs(emptySet(), emptyMap())
            }
            else -> throw GeneralSecurityException("Unrecognized retained archive header: ${archive.name}")
        }
    }

@Suppress("LongParameterList")
private fun extractStreamingManifestBlobsPreferSlot2(
    gateway: SafTreeGateway,
    streamingEngine: StreamingBackupEngine,
    treeUri: String,
    archiveUri: String,
    pushback: PushbackInputStream,
    passphrase: CharArray?,
    recoveryKey: RecoveryKey?,
): ExtractedManifestBlobs {
    if (recoveryKey != null) {
        try {
            // Prefer Slot 2 (HKDF-SHA256) to avoid 64 MiB Argon2id derivations on retained archives.
            return streamingEngine.readAuthenticatedStream(
                encryptedInputStream = pushback,
                credential = StreamingUnlockCredential.PrintableRecoveryKey(recoveryKey),
            ) { decrypted, _ ->
                BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
            }
        } catch (_: GeneralSecurityException) {
            // Fall back to Slot 1 (Argon2id) only if Slot 2 unwrapping fails (e.g. rotated recovery key).
        }
    }
    val fallbackPassphrase =
        passphrase ?: throw GeneralSecurityException("No backup credentials available to verify retained archive")
    val passphraseCopy = fallbackPassphrase.copyOf()
    return try {
        gateway.openArchiveInputStream(treeUri, archiveUri).use { retryRaw ->
            streamingEngine.readAuthenticatedStream(
                encryptedInputStream = retryRaw,
                credential = StreamingUnlockCredential.Passphrase(passphraseCopy),
            ) { decrypted, _ ->
                BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
            }
        }
    } finally {
        SecretMemory.zeroize(passphraseCopy)
    }
}

internal fun parseBlobShaFromName(fileName: String?): String? = SidecarBlobCipher.parseBlobStorageIdFromFileName(fileName)
