package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.annotation.StringRes
import androidx.documentfile.provider.DocumentFile
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupVerificationResult
import com.mysmsapp.privatesms.feature.backup.CompletedBackupSummary
import com.mysmsapp.privatesms.feature.backup.ExtractedManifestBlobs
import com.mysmsapp.privatesms.feature.backup.MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.SafDocumentBackupStore
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.readBytesBounded
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.security.GeneralSecurityException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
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

    fun readArchive(
        treeUri: String,
        fileUriOrName: String,
    ): ByteArray = openArchiveInputStream(treeUri, fileUriOrName).use { it.readBytesBounded(MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES) }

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
        val uri = Uri.parse(treeUri)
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
        val uri = Uri.parse(treeUri)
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
                Uri.parse(fileUriOrName)
            } else {
                val root =
                    DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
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
        val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return emptyList()
        return root
            .listFiles()
            .filter { it.isFile && (it.name?.endsWith(PSMSBAK_EXTENSION) == true) }
            .map { file ->
                SafArchiveEntry(
                    name = file.name.orEmpty(),
                    uriString = file.uri.toString(),
                    sizeBytes = file.length(),
                    lastModifiedEpochMs = file.lastModified(),
                )
            }.sortedWith(
                compareByDescending<SafArchiveEntry> { it.lastModifiedEpochMs }
                    .thenByDescending { it.name },
            )
    }

    override fun deleteArchive(
        treeUri: String,
        fileUriOrName: String,
    ): Boolean {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return false
        val target =
            root.listFiles().firstOrNull {
                it.uri.toString() == fileUriOrName || it.name == fileUriOrName
            } ?: return false
        return target.delete()
    }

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
            treeUri = Uri.parse(treeUri),
            checkWritePermission = { hasWritePermission(treeUri) },
        )

    private fun findBlobsDir(
        treeUri: String,
        createIfMissing: Boolean,
    ): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return null
        val existing = root.findFile(SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
        if (existing != null && existing.isDirectory) return existing
        if (!createIfMissing) return null
        return root.createDirectory(SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)
    }

    companion object {
        const val PSMSBAK_EXTENSION = ".psmsbak"
        const val PSMSBAK_MIME_TYPE = "application/octet-stream"
    }
}

/**
 * Directory-backed SAF tree gateway supporting multiple simulated SAF URIs/providers
 * (Local storage, Syncthing, Nextcloud, Google Drive DocumentsProvider) with explicit
 * persisted permission state for deterministic offline and WorkManager verification.
 */
class DirectoryBackedSafTreeGateway(
    private val baseDir: File,
) : SafTreeGateway {
    private val grantedTreeUris = mutableSetOf<String>()

    fun grantPersistablePermission(treeUri: String) {
        grantedTreeUris.add(treeUri)
    }

    fun revokePersistablePermission(treeUri: String) {
        grantedTreeUris.remove(treeUri)
    }

    override fun hasWritePermission(treeUri: String): Boolean = treeUri in grantedTreeUris

    override fun openArchiveOutputStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
    ): SafArchiveWriteSession {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED)
        }
        val folder = folderForUri(treeUri).apply { mkdirs() }
        val file = File(folder, fileName)
        val countingOut = CountingOutputStream(FileOutputStream(file))
        return SafArchiveWriteSession(
            outputStream = countingOut,
            onComplete = {
                file.setLastModified(epochMs)
                SafArchiveEntry(
                    name = file.name,
                    uriString = file.toURI().toString(),
                    sizeBytes = file.length(),
                    lastModifiedEpochMs = epochMs,
                )
            },
        )
    }

    override fun openArchiveInputStream(
        treeUri: String,
        fileUriOrName: String,
    ): InputStream {
        val file = resolveArchiveFile(treeUri, fileUriOrName)
        if (!file.exists()) {
            throw IOException(SafStorageErrorMessages.BACKUP_FILE_NOT_FOUND)
        }
        return FileInputStream(file)
    }

    override fun listArchives(treeUri: String): List<SafArchiveEntry> {
        val folder = folderForUri(treeUri)
        if (!folder.exists()) return emptyList()
        return folder
            .listFiles()
            ?.filter { it.isFile && it.name.endsWith(AndroidDocumentFileTreeGateway.PSMSBAK_EXTENSION) }
            ?.map { file ->
                SafArchiveEntry(
                    name = file.name,
                    uriString = file.toURI().toString(),
                    sizeBytes = file.length(),
                    lastModifiedEpochMs = file.lastModified(),
                )
            }?.sortedWith(
                compareByDescending<SafArchiveEntry> { it.lastModifiedEpochMs }
                    .thenByDescending { it.name },
            ).orEmpty()
    }

    override fun deleteArchive(
        treeUri: String,
        fileUriOrName: String,
    ): Boolean {
        val file = resolveArchiveFile(treeUri, fileUriOrName)
        return file.exists() && file.delete()
    }

    override fun blobExists(
        treeUri: String,
        sha256Hex: String,
    ): Boolean {
        val file = blobFile(treeUri, sha256Hex)
        return file.exists() && file.isFile
    }

    override fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException(SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED)
        }
        val dir = blobsDir(treeUri).apply { mkdirs() }
        val finalFile = File(dir, SidecarBlobCipher.blobFileName(sha256Hex))
        val tempFile = File(dir, "${finalFile.name}.${UUID.randomUUID()}.tmp")
        val countingOut = CountingOutputStream(FileOutputStream(tempFile))
        try {
            countingOut.use { out ->
                writer(out)
                out.flush()
            }
            if (finalFile.exists()) {
                finalFile.delete()
            }
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            return countingOut.bytesWritten
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    override fun openBlobInputStream(
        treeUri: String,
        sha256Hex: String,
    ): InputStream {
        val file = blobFile(treeUri, sha256Hex)
        if (!file.exists()) {
            throw IOException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
        }
        return FileInputStream(file)
    }

    override fun listBlobs(treeUri: String): Set<String> {
        val dir = blobsDir(treeUri)
        if (!dir.exists()) return emptySet()
        return dir
            .listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.mapNotNull { file -> parseBlobShaFromName(file.name) }
            ?.toSet()
            .orEmpty()
    }

    override fun deleteBlob(
        treeUri: String,
        sha256Hex: String,
    ): Boolean {
        val file = blobFile(treeUri, sha256Hex)
        return file.exists() && file.delete()
    }

    override fun openBlobIndex(treeUri: String): SafBlobIndex =
        DirectorySafBlobIndex(
            blobsDir = blobsDir(treeUri),
            checkWritePermission = { hasWritePermission(treeUri) },
        )

    fun folderForUri(treeUri: String): File {
        val bucket = Integer.toHexString(treeUri.hashCode())
        return File(baseDir, "saf_tree_$bucket")
    }

    private fun blobsDir(treeUri: String): File = File(folderForUri(treeUri), SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)

    private fun blobFile(
        treeUri: String,
        sha256Hex: String,
    ): File = File(blobsDir(treeUri), SidecarBlobCipher.blobFileName(sha256Hex))

    private fun resolveArchiveFile(
        treeUri: String,
        fileUriOrName: String,
    ): File =
        if (fileUriOrName.startsWith("file:")) {
            File(java.net.URI.create(fileUriOrName))
        } else {
            File(folderForUri(treeUri), fileUriOrName)
        }
}

data class SafWriteAndVerifyResult(
    val writtenEntry: SafArchiveEntry,
    val verifiedPayloadSha256: String,
    val rotatedOutCount: Int,
    val retainedArchiveCount: Int,
    val prunedBlobCount: Int = 0,
    val confirmedReferencedBlobShas: Set<String>? = null,
    val streamingSummary: CompletedBackupSummary? = null,
)

data class SafArchiveVerificationResult(
    val verifiedEntry: SafArchiveEntry,
    val verifiedPayloadSha256: String,
    val plaintextByteCount: Long,
    val archiveCreatedAtEpochMs: Long,
    val verifiedBlobCount: Int = 0,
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
            if (!blobIndex.contains(sha)) {
                throw FileNotFoundException(SafStorageErrorMessages.ATTACHMENT_NOT_FOUND)
            }
            val originBackupId =
                try {
                    UUID.fromString(blobRef.originBackupId)
                } catch (e: IllegalArgumentException) {
                    throw GeneralSecurityException("Malformed sidecar blob originBackupId UUID", e)
                }
            blobIndex.openInputStream(sha).use { blobStream ->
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
        retainedOlderArchiveLimit: Int = Int.MAX_VALUE,
    ): RetainedArchiveBlobScan {
        val existingOnDisk = blobIndex?.listBlobs() ?: gateway.listBlobs(treeUri)
        if (existingOnDisk.isEmpty()) {
            return RetainedArchiveBlobScan()
        }

        val knownRefs = LinkedHashMap<String, SidecarBlobReference>()
        val referencedShasByArchiveUri = LinkedHashMap<String, Set<String>>()
        val unauthenticatedArchiveUris = LinkedHashSet<String>()

        for ((index, archive) in gateway.listArchives(treeUri).withIndex()) {
            if (index >= retainedOlderArchiveLimit && knownRefs.size >= existingOnDisk.size) {
                break
            }
            try {
                val extracted = extractManifestBlobsFromArchive(treeUri, archive, passphrase, recoveryKey)
                referencedShasByArchiveUri[archive.uriString] = extracted.referencedBlobShas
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

    private fun recordKnownBlobRefs(
        existingOnDisk: Set<String>,
        extractedRefs: Map<String, SidecarBlobReference>,
        target: MutableMap<String, SidecarBlobReference>,
    ) {
        for ((sha, ref) in extractedRefs) {
            if (sha in existingOnDisk && sha !in target) {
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

        val rotatedCount = rotateStaleArchives(treeUri, keepLastN)
        val retainedArchives = gateway.listArchives(treeUri)
        val (prunedBlobCount, confirmedReferencedShas) =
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
            confirmedReferencedBlobShas = confirmedReferencedShas,
            streamingSummary = summary,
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

    private fun rotateStaleArchives(
        treeUri: String,
        keepLastN: Int,
    ): Int {
        val allArchives = gateway.listArchives(treeUri)
        if (allArchives.size <= keepLastN) return 0
        var rotatedCount = 0
        for (stale in allArchives.drop(keepLastN)) {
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
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        blobIndex: SafBlobIndex? = null,
        preScannedArchiveBlobs: RetainedArchiveBlobScan? = null,
        newArchiveReferencedBlobShas: Set<String>? = null,
    ): Pair<Int, Set<String>?> {
        val existingBlobs = blobIndex?.listBlobs() ?: gateway.listBlobs(treeUri)
        if (existingBlobs.isEmpty()) {
            return 0 to null
        }
        if (newArchiveReferencedBlobShas != null &&
            existingBlobs.all { it in newArchiveReferencedBlobShas }
        ) {
            return 0 to null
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
            ) ?: return 0 to null

        var prunedCount = 0
        for (blobSha in existingBlobs) {
            if (blobSha !in referencedBlobs) {
                val deleted = blobIndex?.deleteBlob(blobSha) ?: gateway.deleteBlob(treeUri, blobSha)
                if (deleted) {
                    prunedCount++
                }
            }
        }
        return prunedCount to referencedBlobs
    }

    @Suppress("LongParameterList", "TooGenericExceptionCaught")
    private fun collectRetainedReferencedBlobs(
        treeUri: String,
        retainedArchives: List<SafArchiveEntry>,
        finalizedArchiveUri: String,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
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
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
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
            extractManifestBlobsFromArchive(treeUri, archive, passphrase, recoveryKey).referencedBlobShas
        } catch (_: Exception) {
            null
        }
    }

    private fun extractManifestBlobsFromArchive(
        treeUri: String,
        archive: SafArchiveEntry,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): ExtractedManifestBlobs =
        gateway.openArchiveInputStream(treeUri, archive.uriString).use { raw ->
            val pushback = PushbackInputStream(raw, 8)
            val prefix = ByteArray(8)
            val read = pushback.read(prefix)
            if (read > 0) pushback.unread(prefix, 0, read)

            when {
                read == 8 && PsmsbakArchiveCodec.hasStreamingMagic(prefix) ->
                    extractStreamingManifestBlobsPreferSlot2(treeUri, archive.uriString, pushback, passphrase, recoveryKey)
                read == 8 && PsmsbakArchiveCodec.hasLegacyMagic(prefix) -> {
                    // Legacy PSMSBAK1 archives carry no sidecar blobs; verify readability before continuing.
                    val bytes = pushback.readBytesBounded(MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES)
                    PsmsbakArchiveCodec.decryptAndVerify(
                        archiveBytes = bytes,
                        credential = CoreBackupUnlockCredential.Passphrase(passphrase),
                    )
                    ExtractedManifestBlobs(emptySet(), emptyMap())
                }
                else -> throw GeneralSecurityException("Unrecognized retained archive header: ${archive.name}")
            }
        }

    private fun extractStreamingManifestBlobsPreferSlot2(
        treeUri: String,
        archiveUri: String,
        pushback: PushbackInputStream,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): ExtractedManifestBlobs =
        try {
            // Prefer Slot 2 (HKDF-SHA256) to avoid 64 MiB Argon2id derivations on retained archives.
            streamingEngine.readAuthenticatedStream(
                encryptedInputStream = pushback,
                credential = StreamingUnlockCredential.PrintableRecoveryKey(recoveryKey),
            ) { decrypted, _ ->
                BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
            }
        } catch (_: GeneralSecurityException) {
            // Fall back to Slot 1 (Argon2id) only if Slot 2 unwrapping fails (e.g. rotated recovery key).
            val passphraseCopy = passphrase.copyOf()
            try {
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
}

internal fun parseBlobShaFromName(fileName: String?): String? {
    if (fileName == null || !fileName.endsWith(SidecarBlobCipher.BLOB_EXTENSION)) return null
    val stem = fileName.removeSuffix(SidecarBlobCipher.BLOB_EXTENSION).lowercase(Locale.ROOT)
    return if (stem.length == 64 && stem.all { it in '0'..'9' || it in 'a'..'f' }) stem else null
}
