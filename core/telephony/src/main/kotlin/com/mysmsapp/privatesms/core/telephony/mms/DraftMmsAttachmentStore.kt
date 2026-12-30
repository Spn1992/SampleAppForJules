package com.mysmsapp.privatesms.core.telephony.mms

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.VisibleForTesting
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.security.AttachmentCryptoException
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Best-effort helper to take persistable read grants for picked or shared attachment URIs.
 * Providers that do not issue persistable grants (such as Android Photo Picker on some devices)
 * throw [SecurityException], which is safely ignored.
 */
fun takeBestEffortPersistableReadGrants(
    contentResolver: ContentResolver,
    uris: Iterable<Uri>,
) {
    for (uri in uris) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }
}

/**
 * Encrypts and stages MMS draft attachment payloads in app-private files storage
 * (`filesDir/draft_mms_attachments/draft_<uuid>.tink`) via [TinkStreamingAttachmentCrypto] so
 * persisted conversation and compose drafts survive process death and device reboots even when
 * external picker URI grants expire.
 *
 * Security & privacy invariants:
 * - Never writes original filenames, phone numbers, or media types to disk filenames or logs.
 * - Enforces a 25 MiB per-attachment cap and a total draft staging quota to protect device storage.
 * - Registers with [DatabaseDataErasureNotifier] to wipe all staged draft files immediately on full
 *   data erasure.
 */
@Singleton
@Suppress("TooManyFunctions")
class DraftMmsAttachmentStore internal constructor(
    private val appFilesDir: File,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val maxSingleAttachmentBytes: Long = DEFAULT_MAX_SINGLE_ATTACHMENT_BYTES,
    private val maxTotalStagingBytes: Long = DEFAULT_MAX_TOTAL_STAGING_BYTES,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
    ) : this(
        appFilesDir = context.filesDir,
        attachmentCrypto = attachmentCrypto,
    )

    init {
        val weakSelf = WeakReference(this)
        DatabaseDataErasureNotifier.registerListener {
            weakSelf.get()?.clearAllStagedAttachments()
        }
    }

    fun stageFromLoader(
        uri: Uri,
        attachmentUriLoader: MmsAttachmentUriLoader,
    ): DraftMmsAttachment? {
        val rawUri = uri.toString()
        if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(rawUri)) {
            return inspectStagedToken(rawUri)
        }
        val input = runCatching { attachmentUriLoader.readAttachmentInput(uri) }.getOrNull() ?: return null
        return stageAttachmentInput(input)
    }

    suspend fun transformAndRestagePhoto(
        sourceUri: String,
        request: DraftMmsPhotoEditRequest,
        attachmentUriLoader: MmsAttachmentUriLoader? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): DraftMmsAttachment? =
        DraftMmsPhotoEditor.transformAndRestagePhoto(
            sourceUri = sourceUri,
            request = request,
            draftMmsAttachmentStore = this,
            attachmentUriLoader = attachmentUriLoader,
            ioDispatcher = ioDispatcher,
            computeDispatcher = computeDispatcher,
        )

    fun stageAttachmentInput(input: MmsAttachmentInput): DraftMmsAttachment? {
        val byteSize = input.bytes.size.toLong()
        if (byteSize > maxSingleAttachmentBytes) return null
        if (totalStagedBytes() + byteSize > maxTotalStagingBytes) return null

        val attachmentUuid = UUID.randomUUID().toString().lowercase(Locale.ROOT)
        val associatedData = buildAssociatedData(attachmentUuid)
        val encrypted =
            try {
                attachmentCrypto.encryptAndVerifyAttachment(
                    plaintextSource = ByteArrayInputStream(input.bytes),
                    associatedData = associatedData,
                    attachmentFileStem = "$FILE_STEM_PREFIX$attachmentUuid",
                    subdirectory = DRAFT_MMS_ATTACHMENTS_DIR_NAME,
                )
            } catch (_: AttachmentCryptoException) {
                return null
            } catch (_: IOException) {
                return null
            }

        val resolvedContentType = input.contentType.ifBlank { DEFAULT_CONTENT_TYPE }
        val resolvedDisplayName = input.filename.ifBlank { DEFAULT_ATTACHMENT_NAME }
        val token =
            StagedDraftAttachmentToken(
                attachmentUuid = attachmentUuid,
                contentType = resolvedContentType,
                displayName = resolvedDisplayName,
                plaintextByteSize = encrypted.plaintextByteSize,
                plaintextSha256 = encrypted.plaintextSha256,
                ciphertextSha256 = encrypted.ciphertextSha256,
            )
        return DraftMmsAttachment(
            uri = token.toTokenUri(),
            contentType = resolvedContentType,
            displayName = resolvedDisplayName,
            sizeBytes = encrypted.plaintextByteSize,
        )
    }

    fun inspectStagedToken(rawUri: String): DraftMmsAttachment? {
        val token = StagedDraftAttachmentToken.parse(rawUri) ?: return null
        val file = resolveStagedFile(appFilesDir, token.attachmentUuid)
        if (!file.isFile) return null
        return DraftMmsAttachment(
            uri = rawUri,
            contentType = token.contentType,
            displayName = token.displayName,
            sizeBytes = token.plaintextByteSize,
        )
    }

    fun isStagedTokenReadable(rawUri: String): Boolean {
        val inspected = inspectStagedToken(rawUri) ?: return false
        if (inspected.sizeBytes > maxSingleAttachmentBytes) return false
        val attachmentUuid = StagedDraftAttachmentToken.extractAttachmentId(rawUri) ?: return false
        val file = resolveStagedFile(appFilesDir, attachmentUuid)
        return file.isFile && file.canRead() && file.length() > 0L
    }

    fun readStagedAttachmentInput(rawUri: String): MmsAttachmentInput? {
        val token = StagedDraftAttachmentToken.parse(rawUri) ?: return null
        if (token.plaintextByteSize > maxSingleAttachmentBytes) return null
        val metadata =
            EncryptedAttachmentMetadata(
                relativeFilePath = buildRelativeFilePath(token.attachmentUuid),
                plaintextSha256 = token.plaintextSha256,
                ciphertextSha256 = token.ciphertextSha256,
                plaintextByteSize = token.plaintextByteSize,
                associatedData = buildAssociatedData(token.attachmentUuid),
            )
        val baos =
            ByteArrayOutputStream(
                token.plaintextByteSize.toInt().coerceIn(0, MAX_PREALLOC_BYTES),
            )
        return try {
            attachmentCrypto.decryptAndVerifyAttachment(
                metadata = metadata,
                destination = baos,
            )
            MmsAttachmentInput(
                contentType = token.contentType,
                bytes = baos.toByteArray(),
                filename = token.displayName,
            )
        } catch (_: AttachmentCryptoException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    /**
     * Decrypts and verifies a staged `privatesms-draft://` attachment in memory and returns a
     * markable [ByteArrayInputStream] over the verified plaintext bytes without writing plaintext
     * to disk. Returns `null` if [rawUri] is not a valid staged token or verification fails.
     */
    fun openInputStream(rawUri: String): InputStream? =
        readStagedAttachmentInput(rawUri)?.let { input ->
            ByteArrayInputStream(input.bytes)
        }

    fun deleteStagedAttachment(rawUri: String): Boolean {
        val attachmentUuid = StagedDraftAttachmentToken.extractAttachmentId(rawUri) ?: return false
        return runCatching {
            attachmentCrypto.deleteCiphertextAttachment(buildRelativeFilePath(attachmentUuid))
        }.getOrDefault(false)
    }

    fun deleteStagedAttachments(attachments: Iterable<DraftMmsAttachment>) {
        attachments.forEach { attachment ->
            deleteStagedAttachment(attachment.uri)
        }
    }

    fun clearAllStagedAttachments(): Boolean =
        runCatching {
            attachmentCrypto.clearSubdirectory(DRAFT_MMS_ATTACHMENTS_DIR_NAME)
        }.getOrDefault(false)

    fun pruneOrphanedFiles(
        activeAttachmentUris: Set<String>,
        maxAgeMillis: Long = DEFAULT_ORPHAN_MAX_AGE_MS,
        nowEpochMs: Long = clockEpochMs(),
    ): Int =
        pruneOrphanedFilesInDirectory(
            appFilesDir = appFilesDir,
            activeAttachmentUris = activeAttachmentUris,
            maxAgeMillis = maxAgeMillis,
            nowEpochMs = nowEpochMs,
        )

    fun hasStagedFiles(): Boolean {
        val dir = File(appFilesDir, DRAFT_MMS_ATTACHMENTS_DIR_NAME)
        if (!dir.exists() || !dir.isDirectory) return false
        return dir.listFiles()?.any { child -> child.isFile } == true
    }

    fun totalStagedBytes(): Long {
        val dir = File(appFilesDir, DRAFT_MMS_ATTACHMENTS_DIR_NAME)
        if (!dir.exists() || !dir.isDirectory) return 0L
        return dir.listFiles()?.sumOf { child -> if (child.isFile) child.length().coerceAtLeast(0L) else 0L } ?: 0L
    }

    companion object {
        const val DRAFT_MMS_ATTACHMENTS_DIR_NAME = "draft_mms_attachments"
        const val DEFAULT_MAX_SINGLE_ATTACHMENT_BYTES: Long = 25L * 1024L * 1024L
        const val DEFAULT_MAX_TOTAL_STAGING_BYTES: Long = 100L * 1024L * 1024L
        const val DEFAULT_ORPHAN_MAX_AGE_MS: Long = MmsPduStagingStore.DEFAULT_ORPHAN_MAX_AGE_MS
        private const val FILE_STEM_PREFIX = "draft_"
        private const val TINK_FILE_SUFFIX = ".tink"
        private const val TEMP_TINK_SUFFIX = ".tink.tmp"
        private const val DEFAULT_ATTACHMENT_NAME = "attachment"
        private const val DEFAULT_CONTENT_TYPE = "application/octet-stream"
        private const val MAX_PREALLOC_BYTES = 1024 * 1024

        private fun resolveStagedFile(
            appFilesDir: File,
            attachmentUuid: String,
        ): File = File(File(appFilesDir, DRAFT_MMS_ATTACHMENTS_DIR_NAME), "$FILE_STEM_PREFIX$attachmentUuid$TINK_FILE_SUFFIX")

        fun buildRelativeFilePath(attachmentUuid: String): String =
            "$DRAFT_MMS_ATTACHMENTS_DIR_NAME/$FILE_STEM_PREFIX${attachmentUuid.lowercase(Locale.ROOT)}$TINK_FILE_SUFFIX"

        fun buildAssociatedData(attachmentUuid: String): String = "privatesms:draft-mms:${attachmentUuid.lowercase(Locale.ROOT)}"

        fun pruneOrphanedFilesInDirectory(
            appFilesDir: File,
            activeAttachmentUris: Set<String>,
            maxAgeMillis: Long = DEFAULT_ORPHAN_MAX_AGE_MS,
            nowEpochMs: Long = System.currentTimeMillis(),
        ): Int {
            val dir = File(appFilesDir, DRAFT_MMS_ATTACHMENTS_DIR_NAME)
            if (!dir.exists() || !dir.isDirectory) return 0
            val activeUuids =
                activeAttachmentUris
                    .mapNotNullTo(HashSet()) { StagedDraftAttachmentToken.extractAttachmentId(it) }
            val safeMaxAgeMs = maxAgeMillis.coerceAtLeast(0L)
            var pruned = 0
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val isDraftCiphertext = file.name.endsWith(TINK_FILE_SUFFIX) || file.name.endsWith(TEMP_TINK_SUFFIX)
                if (!isDraftCiphertext) return@forEach
                val fileUuid = extractUuidFromFileName(file.name)
                if (fileUuid != null && fileUuid in activeUuids) return@forEach
                val ageMs = nowEpochMs - file.lastModified()
                if (ageMs >= safeMaxAgeMs && file.delete()) {
                    pruned += 1
                }
            }
            return pruned
        }

        @VisibleForTesting
        fun createForTest(
            appFilesDir: File,
            clockEpochMs: () -> Long = { System.currentTimeMillis() },
            maxSingleAttachmentBytes: Long = DEFAULT_MAX_SINGLE_ATTACHMENT_BYTES,
            maxTotalStagingBytes: Long = DEFAULT_MAX_TOTAL_STAGING_BYTES,
        ): DraftMmsAttachmentStore =
            DraftMmsAttachmentStore(
                appFilesDir = appFilesDir,
                attachmentCrypto = TinkStreamingAttachmentCrypto(appFilesDir, EphemeralAesGcmKeyWrapper()),
                clockEpochMs = clockEpochMs,
                maxSingleAttachmentBytes = maxSingleAttachmentBytes,
                maxTotalStagingBytes = maxTotalStagingBytes,
            )

        private fun extractUuidFromFileName(fileName: String): String? {
            if (!fileName.startsWith(FILE_STEM_PREFIX) || !fileName.endsWith(TINK_FILE_SUFFIX)) return null
            return fileName
                .removePrefix(FILE_STEM_PREFIX)
                .removeSuffix(TINK_FILE_SUFFIX)
                .lowercase(Locale.ROOT)
                .takeIf { it.isNotEmpty() }
        }
    }
}
