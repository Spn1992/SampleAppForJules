package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.PsmsbakArchiveCodec
import java.io.File
import java.io.IOException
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
    fun writeArchive(treeUri: String, fileName: String, bytes: ByteArray, epochMs: Long): SafArchiveEntry
    fun readArchive(treeUri: String, fileUriOrName: String): ByteArray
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

    override fun writeArchive(
        treeUri: String,
        fileName: String,
        bytes: ByteArray,
        epochMs: Long,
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

        context.contentResolver.openOutputStream(created.uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IOException("Failed to open SAF output stream")

        return SafArchiveEntry(
            name = created.name ?: fileName,
            uriString = created.uri.toString(),
            sizeBytes = bytes.size.toLong(),
            lastModifiedEpochMs = created.lastModified().takeIf { it > 0L } ?: epochMs,
        )
    }

    override fun readArchive(treeUri: String, fileUriOrName: String): ByteArray {
        val targetUri = if (fileUriOrName.contains("://")) {
            Uri.parse(fileUriOrName)
        } else {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
                ?: throw IOException("Unable to resolve SAF tree root")
            root.findFile(fileUriOrName)?.uri
                ?: throw IOException("Archive not found in SAF folder: $fileUriOrName")
        }
        return context.contentResolver.openInputStream(targetUri)?.use { it.readBytes() }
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

    override fun writeArchive(
        treeUri: String,
        fileName: String,
        bytes: ByteArray,
        epochMs: Long,
    ): SafArchiveEntry {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException("Missing persisted SAF write permission")
        }
        val folder = folderForUri(treeUri).apply { mkdirs() }
        val file = File(folder, fileName)
        file.writeBytes(bytes)
        file.setLastModified(epochMs)
        return SafArchiveEntry(
            name = file.name,
            uriString = file.toURI().toString(),
            sizeBytes = file.length(),
            lastModifiedEpochMs = epochMs,
        )
    }

    override fun readArchive(treeUri: String, fileUriOrName: String): ByteArray {
        val file = if (fileUriOrName.startsWith("file:")) {
            File(java.net.URI.create(fileUriOrName))
        } else {
            File(folderForUri(treeUri), fileUriOrName)
        }
        if (!file.exists()) {
            throw IOException("Archive does not exist: ${file.name}")
        }
        return file.readBytes()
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
        val file = if (fileUriOrName.startsWith("file:")) {
            File(java.net.URI.create(fileUriOrName))
        } else {
            File(folderForUri(treeUri), fileUriOrName)
        }
        return file.exists() && file.delete()
    }

    private fun folderForUri(treeUri: String): File {
        val bucket = Integer.toHexString(treeUri.hashCode())
        return File(baseDir, "saf_tree_$bucket")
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

    fun readBackup(treeUri: String, fileUriOrName: String): ByteArray =
        gateway.readArchive(treeUri, fileUriOrName)

    /**
     * Writes an encrypted `.psmsbak` v2 archive to the SAF destination, re-reads it from storage,
     * verifies magic header, v2 cryptographic structure, ciphertext bounds, and full-file SHA-256
     * digest (without requiring any decryption key on disk), and rotates stale archives only after
     * verification passes.
     */
    fun writeVerifyStructureAndRotate(
        treeUri: String,
        archiveBytes: ByteArray,
        keepLastN: Int,
        nowEpochMs: Long,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException("Persisted SAF folder permission is missing or revoked")
        }

        val expectedArchiveSha256 = PsmsbakArchiveCodec.sha256Hex(archiveBytes)
        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"
        val written = gateway.writeArchive(treeUri, fileName, archiveBytes, nowEpochMs)

        // Post-write unattended verification: re-read from SAF, verify header structure, ciphertext
        // bounds, and file-level SHA-256 digest without needing any decryption key on disk.
        val readBackBytes = gateway.readArchive(treeUri, written.uriString)
        val structural = try {
            PsmsbakArchiveCodec.verifyArchiveStructureAndDigest(
                archiveBytes = readBackBytes,
                expectedArchiveSha256Hex = expectedArchiveSha256,
            )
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
            verifiedPayloadSha256 = structural.header.payloadSha256Hex,
            rotatedOutCount = rotatedCount,
            retainedArchiveCount = retainedCount,
        )
    }

    fun writeVerifyAndRotate(
        treeUri: String,
        archiveBytes: ByteArray,
        verificationCredential: BackupUnlockCredential,
        keepLastN: Int,
        nowEpochMs: Long,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException("Persisted SAF folder permission is missing or revoked")
        }

        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"
        val written = gateway.writeArchive(treeUri, fileName, archiveBytes, nowEpochMs)

        // Post-write verification: re-read from SAF destination, decrypt with Tink AEAD, and verify SHA-256.
        val readBackBytes = gateway.readArchive(treeUri, written.uriString)
        val verified = try {
            PsmsbakArchiveCodec.decryptAndVerify(readBackBytes, verificationCredential)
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
            verifiedPayloadSha256 = verified.header.payloadSha256Hex,
            rotatedOutCount = rotatedCount,
            retainedArchiveCount = retainedCount,
        )
    }
}
