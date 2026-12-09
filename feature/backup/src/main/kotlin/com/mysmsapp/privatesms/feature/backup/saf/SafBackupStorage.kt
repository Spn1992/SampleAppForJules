package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import com.mysmsapp.privatesms.core.security.StreamingEncryptionResult
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class SafArchiveEntry(
    val name: String,
    val uriString: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

interface SafTreeGateway {
    fun hasWritePermission(treeUri: String): Boolean

    fun writeArchiveStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
        writer: (OutputStream) -> Unit,
    ): SafArchiveEntry

    fun openArchiveInputStream(treeUri: String, fileUriOrName: String): InputStream

    fun listArchives(treeUri: String): List<SafArchiveEntry>

    fun deleteArchive(treeUri: String, fileUriOrName: String): Boolean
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

    override fun writeArchiveStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
        writer: (OutputStream) -> Unit,
    ): SafArchiveEntry {
        val uri = Uri.parse(treeUri)
        if (!hasWritePermission(treeUri)) {
            throw SecurityException("Missing persisted read/write SAF permission for selected folder")
        }
        val root = DocumentFile.fromTreeUri(context, uri)
            ?: throw IOException("Unable to resolve SAF tree root")

        root.findFile(fileName)?.delete()
        val created = root.createFile(PSMSBAK_MIME_TYPE, fileName)
            ?: throw IOException("DocumentsProvider refused to create $fileName")

        var bytesWritten = 0L
        context.contentResolver.openOutputStream(created.uri, "wt")?.use { rawOut ->
            val countingOut = CountingOutputStream(BufferedOutputStream(rawOut, STREAM_BUFFER_BYTES))
            writer(countingOut)
            countingOut.flush()
            bytesWritten = countingOut.bytesWritten
        } ?: throw IOException("Failed to open SAF output stream")

        return SafArchiveEntry(
            name = created.name ?: fileName,
            uriString = created.uri.toString(),
            sizeBytes = bytesWritten,
            lastModifiedEpochMs = created.lastModified().takeIf { it > 0L } ?: epochMs,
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
        val raw = context.contentResolver.openInputStream(targetUri)
            ?: throw IOException("Failed to open SAF input stream")
        return BufferedInputStream(raw, STREAM_BUFFER_BYTES)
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

    companion object {
        const val PSMSBAK_EXTENSION = ".psmsbak"
        const val PSMSBAK_MIME_TYPE = "application/octet-stream"
        private const val STREAM_BUFFER_BYTES = 65_536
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

    override fun writeArchiveStream(
        treeUri: String,
        fileName: String,
        epochMs: Long,
        writer: (OutputStream) -> Unit,
    ): SafArchiveEntry {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException("Missing persisted SAF write permission")
        }
        val folder = folderForUri(treeUri).apply { mkdirs() }
        val file = File(folder, fileName)
        FileOutputStream(file).use { fos ->
            val buffered = BufferedOutputStream(fos, STREAM_BUFFER_BYTES)
            writer(buffered)
            buffered.flush()
            fos.fd.sync()
        }
        file.setLastModified(epochMs)
        return SafArchiveEntry(
            name = file.name,
            uriString = file.toURI().toString(),
            sizeBytes = file.length(),
            lastModifiedEpochMs = epochMs,
        )
    }

    override fun openArchiveInputStream(treeUri: String, fileUriOrName: String): InputStream {
        val file = resolveFile(treeUri, fileUriOrName)
        if (!file.exists()) {
            throw IOException("Archive does not exist: ${file.name}")
        }
        return BufferedInputStream(FileInputStream(file), STREAM_BUFFER_BYTES)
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
        val file = resolveFile(treeUri, fileUriOrName)
        return file.exists() && file.delete()
    }

    private fun resolveFile(treeUri: String, fileUriOrName: String): File {
        return if (fileUriOrName.startsWith("file:")) {
            File(java.net.URI.create(fileUriOrName))
        } else {
            File(folderForUri(treeUri), fileUriOrName)
        }
    }

    private fun folderForUri(treeUri: String): File {
        val bucket = Integer.toHexString(treeUri.hashCode())
        return File(baseDir, "saf_tree_$bucket")
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 65_536
    }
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
        bytesWritten += len
    }
}

data class SafWriteAndVerifyResult(
    val writtenEntry: SafArchiveEntry,
    val verifiedPayloadSha256: String,
    val rotatedOutCount: Int,
    val retainedArchiveCount: Int,
)

class SafBackupStorage(
    private val gateway: SafTreeGateway,
    private val logger: PrivacySafeLogger,
) {
    private val timestampFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        .withZone(ZoneOffset.UTC)

    fun hasActivePermission(treeUri: String): Boolean = gateway.hasWritePermission(treeUri)

    fun listBackups(treeUri: String): List<SafArchiveEntry> = gateway.listArchives(treeUri)

    fun openBackupStream(treeUri: String, fileUriOrName: String): InputStream =
        gateway.openArchiveInputStream(treeUri, fileUriOrName)

    fun readBackup(treeUri: String, fileUriOrName: String): ByteArray =
        openBackupStream(treeUri, fileUriOrName).use { it.readBytes() }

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
        streamEncryptor: (OutputStream) -> StreamingEncryptionResult,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException("Persisted SAF folder permission is missing or revoked")
        }

        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"

        val archiveDigest = MessageDigest.getInstance("SHA-256")
        lateinit var encryptionResult: StreamingEncryptionResult
        val written = gateway.writeArchiveStream(treeUri, fileName, nowEpochMs) { outputStream ->
            val digestOut = DigestOutputStream(outputStream, archiveDigest)
            encryptionResult = streamEncryptor(digestOut)
            digestOut.flush()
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

    /**
     * Streams encrypted archive bytes directly into the SAF destination, re-opens the written
     * stream to verify Tink `StreamingAead` authentication and plaintext `SHA-256` equality,
     * and rotates older `.psmsbak` archives only after verification succeeds.
     */
    fun writeStreamVerifyAndRotate(
        treeUri: String,
        verificationCredential: BackupUnlockCredential,
        keepLastN: Int,
        nowEpochMs: Long,
        streamEncryptor: (OutputStream) -> StreamingEncryptionResult,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException("Persisted SAF folder permission is missing or revoked")
        }

        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"

        lateinit var encryptionResult: StreamingEncryptionResult
        val written = gateway.writeArchiveStream(treeUri, fileName, nowEpochMs) { outputStream ->
            encryptionResult = streamEncryptor(outputStream)
        }

        // Post-write verification: re-open from SAF destination, stream-decrypt with Tink AEAD,
        // and verify constant-time SHA-256 and plaintext byte count equality.
        val verified = try {
            gateway.openArchiveInputStream(treeUri, written.uriString).use { readBackStream ->
                PsmsbakArchiveCodec.verifyArchiveStream(
                    inputStream = readBackStream,
                    credential = verificationCredential,
                    expectedPlaintextSha256Hex = encryptionResult.plaintextSha256Hex,
                    expectedPlaintextByteCount = encryptionResult.plaintextByteCount,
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
            verifiedPayloadSha256 = verified.plaintextSha256Hex,
            rotatedOutCount = rotatedCount,
            retainedArchiveCount = retainedCount,
        )
    }
}
