package com.mysmsapp.privatesms.feature.backup.saf

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.CompletedBackupSummary
import com.mysmsapp.privatesms.feature.backup.SafDocumentBackupStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class SafArchiveEntry(
    val name: String,
    val uriString: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
)

data class SafArchiveHandle(
    val entry: SafArchiveEntry,
    val store: BackupArtifactStore,
)

interface SafTreeGateway {
    fun hasWritePermission(treeUri: String): Boolean
    fun createArchiveStore(treeUri: String, fileName: String, epochMs: Long): SafArchiveHandle
    fun openArchiveStore(treeUri: String, fileUriOrName: String): BackupArtifactStore
    fun getArchiveSize(treeUri: String, fileUriOrName: String): Long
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

    override fun createArchiveStore(
        treeUri: String,
        fileName: String,
        epochMs: Long,
    ): SafArchiveHandle {
        val uri = Uri.parse(treeUri)
        if (!hasWritePermission(treeUri)) {
            throw SecurityException("Missing persisted read/write SAF permission for selected folder")
        }
        val root = DocumentFile.fromTreeUri(context, uri)
            ?: throw IOException("Unable to resolve SAF tree root")

        root.findFile(fileName)?.delete()
        val created = root.createFile(PSMSBAK_MIME_TYPE, fileName)
            ?: throw IOException("DocumentsProvider refused to create $fileName")

        val store = SafDocumentBackupStore(
            outputOpener = { context.contentResolver.openOutputStream(created.uri, "wt") },
            inputOpener = { context.contentResolver.openInputStream(created.uri) },
        )
        return SafArchiveHandle(
            entry = SafArchiveEntry(
                name = created.name ?: fileName,
                uriString = created.uri.toString(),
                sizeBytes = created.length(),
                lastModifiedEpochMs = created.lastModified().takeIf { it > 0L } ?: epochMs,
            ),
            store = store,
        )
    }

    override fun openArchiveStore(treeUri: String, fileUriOrName: String): BackupArtifactStore {
        val targetUri = resolveTargetUri(treeUri, fileUriOrName)
        return SafDocumentBackupStore(
            outputOpener = { context.contentResolver.openOutputStream(targetUri, "wt") },
            inputOpener = { context.contentResolver.openInputStream(targetUri) },
        )
    }

    override fun getArchiveSize(treeUri: String, fileUriOrName: String): Long {
        val targetUri = resolveTargetUri(treeUri, fileUriOrName)
        return DocumentFile.fromSingleUri(context, targetUri)?.length() ?: 0L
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

    private fun resolveTargetUri(treeUri: String, fileUriOrName: String): Uri {
        return if (fileUriOrName.contains("://")) {
            Uri.parse(fileUriOrName)
        } else {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
                ?: throw IOException("Unable to resolve SAF tree root")
            root.findFile(fileUriOrName)?.uri
                ?: throw IOException("Archive not found in SAF folder: $fileUriOrName")
        }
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

    override fun createArchiveStore(
        treeUri: String,
        fileName: String,
        epochMs: Long,
    ): SafArchiveHandle {
        if (!hasWritePermission(treeUri)) {
            throw SecurityException("Missing persisted SAF write permission")
        }
        val folder = folderForUri(treeUri).apply { mkdirs() }
        val file = File(folder, fileName)
        val store = TimestampedLocalSafStore(file = file, lastModifiedEpochMs = epochMs)
        return SafArchiveHandle(
            entry = SafArchiveEntry(
                name = file.name,
                uriString = file.toURI().toString(),
                sizeBytes = 0L,
                lastModifiedEpochMs = epochMs,
            ),
            store = store,
        )
    }

    override fun openArchiveStore(treeUri: String, fileUriOrName: String): BackupArtifactStore {
        val file = resolveFile(treeUri, fileUriOrName)
        return object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream {
                file.parentFile?.mkdirs()
                return FileOutputStream(file)
            }

            override fun openInputStream(): InputStream {
                if (!file.exists()) {
                    throw IOException("Archive does not exist: ${file.name}")
                }
                return FileInputStream(file)
            }
        }
    }

    override fun getArchiveSize(treeUri: String, fileUriOrName: String): Long {
        val file = resolveFile(treeUri, fileUriOrName)
        return if (file.exists()) file.length() else 0L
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

    private class TimestampedLocalSafStore(
        private val file: File,
        private val lastModifiedEpochMs: Long,
    ) : BackupArtifactStore {
        override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

        override fun openOutputStream(): OutputStream {
            file.parentFile?.mkdirs()
            val fos = FileOutputStream(file)
            return object : FilterOutputStream(fos) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len)
                }

                override fun close() {
                    super.close()
                    file.setLastModified(lastModifiedEpochMs)
                }
            }
        }

        override fun openInputStream(): InputStream {
            if (!file.exists()) {
                throw IOException("Archive does not exist: ${file.name}")
            }
            return FileInputStream(file)
        }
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

    fun openBackupStore(treeUri: String, fileUriOrName: String): BackupArtifactStore =
        gateway.openArchiveStore(treeUri, fileUriOrName)

    fun writeVerifyAndRotate(
        treeUri: String,
        keepLastN: Int,
        nowEpochMs: Long,
        writeAndVerify: (BackupArtifactStore) -> CompletedBackupSummary,
    ): SafWriteAndVerifyResult {
        require(keepLastN >= 1) { "keepLastN must be at least 1" }
        if (!gateway.hasWritePermission(treeUri)) {
            logger.error("saf_backup_permission_missing")
            throw SecurityException("Persisted SAF folder permission is missing or revoked")
        }

        val formattedTime = timestampFormatter.format(Instant.ofEpochMilli(nowEpochMs))
        val fileName = "sms-backup-$formattedTime-$nowEpochMs.psmsbak"
        val handle = gateway.createArchiveStore(treeUri, fileName, nowEpochMs)

        // Stream encrypted PSMSBK01 archive and verify via streaming AEAD decrypt + SHA-256.
        val summary = try {
            writeAndVerify(handle.store)
        } catch (e: Exception) {
            gateway.deleteArchive(treeUri, handle.entry.uriString)
            logger.error("saf_backup_verification_failed")
            throw e
        }

        val actualSize = gateway.getArchiveSize(treeUri, handle.entry.uriString)
        val written = handle.entry.copy(sizeBytes = actualSize)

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
            verifiedPayloadSha256 = summary.plaintextSha256Hex,
            rotatedOutCount = rotatedCount,
            retainedArchiveCount = retainedCount,
        )
    }
}
