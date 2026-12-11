package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreBackupUnlockCredential
import com.mysmsapp.privatesms.core.security.HybridStreamingEncryptionResult
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential
import com.mysmsapp.privatesms.feature.backup.CompletedBackupSummary
import com.mysmsapp.privatesms.feature.backup.SafDocumentBackupStore
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.security.DigestOutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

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

interface SafTreeGateway {
    fun hasWritePermission(treeUri: String): Boolean

    fun openArchiveOutputStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
    ): SafArchiveWriteSession

    fun openArchiveInputStream(treeUri: String, fileUriOrName: String): InputStream

    fun writeArchive(treeUri: String, fileName: String, bytes: ByteArray, epochMs: Long): SafArchiveEntry {
        val session = openArchiveOutputStream(treeUri, fileName, epochMs)
        session.outputStream.use { out ->
            out.write(bytes)
            out.flush()
        }
        return session.complete()
    }

    fun readArchive(treeUri: String, fileUriOrName: String): ByteArray =
        openArchiveInputStream(treeUri, fileUriOrName).use { it.readBytes() }

    fun listArchives(treeUri: String): List<SafArchiveEntry>
    fun deleteArchive(treeUri: String, fileUriOrName: String): Boolean

    // Sidecar blobs/ subfolder operations
    fun blobExists(treeUri: String, sha256Hex: String): Boolean
    fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long
    fun openBlobInputStream(treeUri: String, sha256Hex: String): InputStream
    fun listBlobs(treeUri: String): Set<String>
    fun deleteBlob(treeUri: String, sha256Hex: String): Boolean
}

class AndroidDocumentFileTreeGateway(
    private val context: Context,
) : SafTreeGateway {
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
            throw SecurityException("Missing persisted read/write SAF permission for selected folder")
        }
        val root = DocumentFile.fromTreeUri(context, uri)
            ?: throw IOException("Unable to resolve SAF tree root")

        root.findFile(fileName)?.delete()
        val created = root.createFile(PSMSBAK_MIME_TYPE, fileName)
            ?: throw IOException("DocumentsProvider refused to create $fileName")

        val rawOut = context.contentResolver.openOutputStream(created.uri, "wt")
            ?: throw IOException("Failed to open SAF output stream")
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

    override fun openArchiveInputStream(treeUri: String, fileUriOrName: String): InputStream {
        val targetUri = if (fileUriOrName.contains("://")) {
            Uri.parse(fileUriOrName)
        } else {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
                ?: throw IOException("Unable to resolve SAF tree root")
            root.findFile(fileUriOrName)?.uri
                ?: throw IOException("Archive not found in SAF folder: $fileUriOrName")
        }
        return context.contentResolver.openInputStream(targetUri)
            ?: throw IOException("Failed to open SAF input stream")
    }

    override fun listArchives(treeUri: String): List<SafArchiveEntry> {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return emptyList()
        return root.listFiles()
            .filter { it.isFile && (it.name?.endsWith(PSMSBAK_EXTENSION) == true) }
            .map { file ->
                SafArchiveEntry(
                    name = file.name.orEmpty(),
                    uriString = file.uri.toString(),
                    sizeBytes = file.length(),
                    lastModifiedEpochMs = file.lastModified(),
                )
            }
            .sortedWith(
                compareByDescending<SafArchiveEntry> { it.lastModifiedEpochMs }
                    .thenByDescending { it.name },
            )
    }

    override fun deleteArchive(treeUri: String, fileUriOrName: String): Boolean {
        val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return false
        val target = root.listFiles().firstOrNull {
            it.uri.toString() == fileUriOrName || it.name == fileUriOrName
        } ?: return false
        return target.delete()
    }

    override fun blobExists(treeUri: String, sha256Hex: String): Boolean {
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
            throw SecurityException("Missing persisted read/write SAF permission for selected folder")
        }
        val blobsDir = findBlobsDir(treeUri, createIfMissing = true)
            ?: throw IOException("Unable to resolve or create SAF blobs/ directory")
        val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
        blobsDir.findFile(fileName)?.delete()
        val created = blobsDir.createFile(PSMSBAK_MIME_TYPE, fileName)
            ?: throw IOException("DocumentsProvider refused to create blob $fileName")

        val rawOut = context.contentResolver.openOutputStream(created.uri, "wt")
            ?: throw IOException("Failed to open SAF blob output stream")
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

    override fun openBlobInputStream(treeUri: String, sha256Hex: String): InputStream {
        val blobsDir = findBlobsDir(treeUri, createIfMissing = false)
            ?: throw IOException("SAF blobs/ directory does not exist")
        val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
        val blobFile = blobsDir.findFile(fileName)
            ?: throw IOException("Sidecar blob not found in SAF blobs/: $fileName")
        return context.contentResolver.openInputStream(blobFile.uri)
            ?: throw IOException("Failed to open SAF blob input stream for $fileName")
    }

    override fun listBlobs(treeUri: String): Set<String> {
        val blobsDir = findBlobsDir(treeUri, createIfMissing = false) ?: return emptySet()
        return blobsDir.listFiles()
            .asSequence()
            .filter { it.isFile }
            .mapNotNull { file -> parseBlobShaFromName(file.name) }
            .toSet()
    }

    override fun deleteBlob(treeUri: String, sha256Hex: String): Boolean {
        val blobsDir = findBlobsDir(treeUri, createIfMissing = false) ?: return false
        val fileName = SidecarBlobCipher.blobFileName(sha256Hex)
        return blobsDir.findFile(fileName)?.delete() == true
    }

    private fun findBlobsDir(treeUri: String, createIfMissing: Boolean): DocumentFile? {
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
            throw SecurityException("Missing persisted SAF write permission")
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

    override fun openArchiveInputStream(treeUri: String, fileUriOrName: String): InputStream {
        val file = resolveArchiveFile(treeUri, fileUriOrName)
        if (!file.exists()) {
            throw IOException("Archive does not exist: ${file.name}")
        }
        return FileInputStream(file)
    }

    override fun listArchives(treeUri: String): List<SafArchiveEntry> {
        val folder = folderForUri(treeUri)
        if (!folder.exists()) return emptyList()
        return folder.listFiles()
            ?.filter { it.isFile && it.name.endsWith(AndroidDocumentFileTreeGateway.PSMSBAK_EXTENSION) }
            ?.map { file ->
                SafArchiveEntry(
                    name = file.name,
                    uriString = file.toURI().toString(),
                    sizeBytes = file.length(),
                    lastModifiedEpochMs = file.lastModified(),
                )
            }
            ?.sortedWith(
                compareByDescending<SafArchiveEntry> { it.lastModifiedEpochMs }
                    .thenByDescending { it.name },
            )
            .orEmpty()
    }

    override fun deleteArchive(treeUri: String, fileUriOrName: String): Boolean {
        val file = resolveArchiveFile(treeUri, fileUriOrName)
        return file.exists() && file.delete()
    }

    override fun blobExists(treeUri: String, sha256Hex: String): Boolean {
        val file = blobFile(treeUri, sha256Hex)
        return file.exists() && file.isFile
    }

    override fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException("Missing persisted SAF write permission")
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

    override fun openBlobInputStream(treeUri: String, sha256Hex: String): InputStream {
        val file = blobFile(treeUri, sha256Hex)
        if (!file.exists()) {
            throw IOException("Sidecar blob does not exist: ${file.name}")
        }
        return FileInputStream(file)
    }

    override fun listBlobs(treeUri: String): Set<String> {
        val dir = blobsDir(treeUri)
        if (!dir.exists()) return emptySet()
        return dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.mapNotNull { file -> parseBlobShaFromName(file.name) }
            ?.toSet()
            .orEmpty()
    }

    override fun deleteBlob(treeUri: String, sha256Hex: String): Boolean {
        val file = blobFile(treeUri, sha256Hex)
        return file.exists() && file.delete()
    }

    fun folderForUri(treeUri: String): File {
        val bucket = Integer.toHexString(treeUri.hashCode())
        return File(baseDir, "saf_tree_$bucket")
    }

    private fun blobsDir(treeUri: String): File =
        File(folderForUri(treeUri), SidecarBlobCipher.BLOBS_SUBFOLDER_NAME)

    private fun blobFile(treeUri: String, sha256Hex: String): File =
        File(blobsDir(treeUri), SidecarBlobCipher.blobFileName(sha256Hex))

    private fun resolveArchiveFile(treeUri: String, fileUriOrName: String): File =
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

class SafBackupStorage(
    val gateway: SafTreeGateway,
    private val logger: PrivacySafeLogger,
    private val streamingEngine: StreamingBackupEngine = StreamingBackupEngine(),
) {
    private val timestampFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        .withZone(ZoneOffset.UTC)

    fun hasActivePermission(treeUri: String): Boolean = gateway.hasWritePermission(treeUri)

    fun listBackups(treeUri: String): List<SafArchiveEntry> = gateway.listArchives(treeUri)

    fun readBackup(treeUri: String, fileUriOrName: String): ByteArray =
        gateway.readArchive(treeUri, fileUriOrName)

    fun openBackupStream(treeUri: String, fileUriOrName: String): InputStream =
        gateway.openArchiveInputStream(treeUri, fileUriOrName)

    /**
     * Streams an encrypted `.psmsbak` v2 hybrid archive directly into the SAF destination while
     * computing its full-file SHA-256 digest in bounded memory, re-opens the written stream to
     * verify magic header, v2 cryptographic structure, ciphertext bounds, and full-file SHA-256
     * digest (without requiring any decryption key on disk), and rotates older `.psmsbak` archives
     * only after verification succeeds.
     */
    fun writeStreamVerifyStructureAndRotate(
        treeUri: String,
        keepLastN: Int,
        nowEpochMs: Long,
        streamEncryptor: (OutputStream) -> HybridStreamingEncryptionResult,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException("Persisted SAF folder permission is missing or revoked")
        }

        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"

        val archiveDigest = MessageDigest.getInstance("SHA-256")
        lateinit var encryptionResult: HybridStreamingEncryptionResult
        val session = gateway.openArchiveOutputStream(treeUri, fileName, nowEpochMs)
        val written = try {
            session.outputStream.use { outputStream ->
                val digestOut = DigestOutputStream(outputStream, archiveDigest)
                encryptionResult = streamEncryptor(digestOut)
                digestOut.flush()
            }
            session.complete()
        } catch (e: Exception) {
            gateway.deleteArchive(treeUri, fileName)
            throw e
        }
        val expectedArchiveSha256 = archiveDigest.digest().joinToString("") { "%02x".format(it) }

        // Post-write unattended verification: re-open from SAF, stream-verify header structure,
        // ciphertext bounds, and file-level SHA-256 digest without needing any decryption key on disk.
        try {
            gateway.openArchiveInputStream(treeUri, written.uriString).use { readBackStream ->
                PsmsbakArchiveCodec.verifyArchiveStreamStructureAndDigest(
                    inputStream = readBackStream,
                    expectedArchiveSha256Hex = expectedArchiveSha256,
                )
            }
        } catch (e: Exception) {
            gateway.deleteArchive(treeUri, written.uriString)
            logger.error("saf_backup_verification_failed")
            throw e
        }

        // Rotate older .psmsbak archives only after the new archive has been verified.
        val allArchives = gateway.listArchives(treeUri)
        var rotatedCount = 0
        if (allArchives.size > keepLastN) {
            val staleArchives = allArchives.drop(keepLastN)
            for (stale in staleArchives) {
                if (gateway.deleteArchive(treeUri, stale.uriString)) {
                    rotatedCount++
                }
            }
        }

        val retainedCount = gateway.listArchives(treeUri).size
        logger.info(
            event = "saf_backup_verified_and_rotated",
            attributes = mapOf(
                "sizeBytes" to written.sizeBytes.toString(),
                "rotatedCount" to rotatedCount.toString(),
                "archiveCount" to retainedCount.toString(),
            ),
        )

        return SafWriteAndVerifyResult(
            writtenEntry = written,
            verifiedPayloadSha256 = encryptionResult.plaintextSha256Hex,
            rotatedOutCount = rotatedCount,
            retainedArchiveCount = retainedCount,
        )
    }

    fun blobExists(treeUri: String, sha256Hex: String): Boolean =
        gateway.blobExists(treeUri, sha256Hex)

    fun writeBlobStream(
        treeUri: String,
        sha256Hex: String,
        writer: (OutputStream) -> Unit,
    ): Long = gateway.writeBlobStream(treeUri, sha256Hex, writer)

    fun openBlobStream(treeUri: String, sha256Hex: String): InputStream =
        gateway.openBlobInputStream(treeUri, sha256Hex)

    fun listBlobs(treeUri: String): Set<String> = gateway.listBlobs(treeUri)

    /**
     * Scans retained `PSMSBK01` manifests (newest-first) to recover per-blob encryption keys and
     * `originBackupId`s for sidecar blobs that already exist on disk, allowing incremental backups
     * to skip re-encrypting unchanged MMS attachments.
     */
    fun loadExistingBlobReferences(
        treeUri: String,
        credential: StreamingUnlockCredential,
    ): Map<String, SidecarBlobReference> {
        val existingOnDisk = gateway.listBlobs(treeUri)
        if (existingOnDisk.isEmpty()) return emptyMap()

        val knownRefs = LinkedHashMap<String, SidecarBlobReference>()
        for (archive in gateway.listArchives(treeUri)) {
            if (knownRefs.size >= existingOnDisk.size) break
            try {
                gateway.openArchiveInputStream(treeUri, archive.uriString).use { raw ->
                    val pushback = PushbackInputStream(raw, 8)
                    val prefix = ByteArray(8)
                    val read = pushback.read(prefix)
                    if (read > 0) pushback.unread(prefix, 0, read)
                    if (read == 8 && PsmsbakArchiveCodec.hasStreamingMagic(prefix)) {
                        val extracted = streamingEngine.readAuthenticatedStream(
                            encryptedInputStream = pushback,
                            credential = credential,
                        ) { decryptedStream, _ ->
                            BackupArchiveNdjsonCodec.extractManifestBlobs(decryptedStream)
                        }
                        for ((sha, ref) in extracted.blobReferencesBySha) {
                            if (sha in existingOnDisk && sha !in knownRefs) {
                                knownRefs[sha] = ref
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Skip unreadable/older snapshots while seeding incremental key cache.
            }
        }
        return knownRefs
    }

    /**
     * Streams a new `PSMSBK01` encrypted archive to SAF, runs mandatory post-write decrypt +
     * SHA-256 verification via [StreamingBackupEngine], rotates `.psmsbak` archives beyond
     * [keepLastN], and executes safe mark-and-sweep garbage collection on `blobs/`.
     *
     * Safe pruning invariant: never deletes a sidecar blob unless ALL retained `.psmsbak` manifests
     * are authenticated and confirm zero remaining references.
     */
    fun writeStreamVerifyAndRotate(
        treeUri: String,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
        argon2Config: Argon2idConfig = Argon2idConfig(),
        backupId: UUID = UUID.randomUUID(),
        keepLastN: Int,
        nowEpochMs: Long,
        writePlaintextNdjson: (OutputStream) -> Unit,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException("Persisted SAF folder permission is missing or revoked")
        }

        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"
        var writtenEntry: SafArchiveEntry? = null

        val store = SafDocumentBackupStore(
            outputOpener = {
                val session = gateway.openArchiveOutputStream(treeUri, fileName, nowEpochMs)
                object : FilterOutputStream(session.outputStream) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        out.write(b, off, len)
                    }

                    override fun close() {
                        super.close()
                        writtenEntry = session.complete()
                    }
                }
            },
            inputOpener = {
                val target = writtenEntry?.uriString ?: fileName
                gateway.openArchiveInputStream(treeUri, target)
            },
        )

        val summary = try {
            streamingEngine.createAndVerifyBackup(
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

        val finalizedEntry = writtenEntry
            ?: gateway.listArchives(treeUri).firstOrNull { it.name == fileName }
            ?: throw IOException("Written SAF archive entry could not be resolved: $fileName")

        // Rotate older .psmsbak archives only after the new archive has been verified.
        val allArchives = gateway.listArchives(treeUri)
        var rotatedCount = 0
        if (allArchives.size > keepLastN) {
            val staleArchives = allArchives.drop(keepLastN)
            for (stale in staleArchives) {
                if (gateway.deleteArchive(treeUri, stale.uriString)) {
                    rotatedCount++
                }
            }
        }

        val retainedArchives = gateway.listArchives(treeUri)
        val (prunedBlobCount, confirmedReferencedShas) = markAndSweepSidecarBlobs(
            treeUri = treeUri,
            retainedArchives = retainedArchives,
            passphrase = passphrase,
            recoveryKey = recoveryKey,
        )

        logger.info(
            event = "saf_backup_verified_and_rotated",
            attributes = mapOf(
                "sizeBytes" to finalizedEntry.sizeBytes.toString(),
                "rotatedCount" to rotatedCount.toString(),
                "archiveCount" to retainedArchives.size.toString(),
                "prunedBlobCount" to prunedBlobCount.toString(),
            ),
        )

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

    /**
     * Mark-and-sweep garbage collection for `blobs/<sha256>.psmsblob`.
     *
     * Marks every blob SHA-256 referenced by ANY retained `.psmsbak` archive. If ANY retained
     * archive fails authentication or parsing, aborts sweep and deletes zero blobs.
     */
    private fun markAndSweepSidecarBlobs(
        treeUri: String,
        retainedArchives: List<SafArchiveEntry>,
        passphrase: CharArray,
        recoveryKey: RecoveryKey,
    ): Pair<Int, Set<String>?> {
        val existingBlobs = gateway.listBlobs(treeUri)
        val referencedBlobs = LinkedHashSet<String>()

        for (archive in retainedArchives) {
            try {
                gateway.openArchiveInputStream(treeUri, archive.uriString).use { raw ->
                    val pushback = PushbackInputStream(raw, 8)
                    val prefix = ByteArray(8)
                    val read = pushback.read(prefix)
                    if (read > 0) pushback.unread(prefix, 0, read)

                    when {
                        read == 8 && PsmsbakArchiveCodec.hasStreamingMagic(prefix) -> {
                            val extracted = try {
                                streamingEngine.readAuthenticatedStream(
                                    encryptedInputStream = pushback,
                                    credential = StreamingUnlockCredential.Passphrase(passphrase),
                                ) { decrypted, _ ->
                                    BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
                                }
                            } catch (_: GeneralSecurityException) {
                                // Fallback to recovery key slot if passphrase was rotated.
                                gateway.openArchiveInputStream(treeUri, archive.uriString).use { retryRaw ->
                                    streamingEngine.readAuthenticatedStream(
                                        encryptedInputStream = retryRaw,
                                        credential = StreamingUnlockCredential.PrintableRecoveryKey(recoveryKey),
                                    ) { decrypted, _ ->
                                        BackupArchiveNdjsonCodec.extractManifestBlobs(decrypted)
                                    }
                                }
                            }
                            referencedBlobs.addAll(extracted.referencedBlobShas)
                        }
                        read == 8 && PsmsbakArchiveCodec.hasLegacyMagic(prefix) -> {
                            // Legacy PSMSBAK1 archives carry no sidecar blobs; verify readability before continuing.
                            val bytes = pushback.readBytes()
                            PsmsbakArchiveCodec.decryptAndVerify(
                                archiveBytes = bytes,
                                credential = CoreBackupUnlockCredential.Passphrase(passphrase),
                            )
                        }
                        else -> {
                            throw GeneralSecurityException("Unrecognized retained archive header: ${archive.name}")
                        }
                    }
                }
            } catch (_: Exception) {
                // Safe pruning guardrail: abort sweep if ANY retained manifest cannot confirm its references.
                logger.warn("saf_blob_gc_aborted_unverified_retained_archive")
                return 0 to null
            }
        }

        var prunedCount = 0
        for (blobSha in existingBlobs) {
            if (blobSha !in referencedBlobs) {
                if (gateway.deleteBlob(treeUri, blobSha)) {
                    prunedCount++
                }
            }
        }
        return prunedCount to referencedBlobs
    }
}

internal fun parseBlobShaFromName(fileName: String?): String? {
    if (fileName == null || !fileName.endsWith(SidecarBlobCipher.BLOB_EXTENSION)) return null
    val stem = fileName.removeSuffix(SidecarBlobCipher.BLOB_EXTENSION).lowercase(Locale.ROOT)
    return if (stem.length == 64 && stem.all { it in '0'..'9' || it in 'a'..'f' }) stem else null
}

private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
    var bytesWritten: Long = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        bytesWritten++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        bytesWritten += len.toLong()
    }
}
