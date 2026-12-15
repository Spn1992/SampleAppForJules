package com.mysmsapp.privatesms.core.telephony.mms.staging

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecoderLimits
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handle to a temporary single-file PDU staged in app-private cache (`cacheDir/mms_pdu_staging`).
 */
data class StagedPduSlot(
    val slotId: String,
    val contentUri: Uri,
    val byteLength: Long,
)

/**
 * Manages ephemeral outbound and inbound MMS PDU files in app-private cache
 * and vends single-file `content://` URIs through [MmsPduFileProvider].
 *
 * Security invariants:
 * - Zero phone numbers, sender IDs, or transaction IDs appear in filenames (`pdu_<32-hex>.mms`).
 * - Canonical path confinement prevents directory traversal outside `cacheDir/mms_pdu_staging`.
 * - Files are removed immediately upon `PendingIntent` completion, with orphaned files swept by [MmsStagedFilePruneWorker].
 */
@Singleton
class MmsPduStagingStore(
    private val context: Context,
    private val uriResolver: (Context, File) -> Uri,
    private val clockEpochMs: () -> Long,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        uriResolver = { ctx, file ->
            FileProvider.getUriForFile(ctx, MmsPduFileProvider.authorityFor(ctx), file)
        },
        clockEpochMs = System::currentTimeMillis,
    )

    fun stagingDirectory(): File {
        val dir = File(context.cacheDir, STAGING_SUBDIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Unable to create MMS PDU staging cache directory")
        }
        return dir
    }

    /**
     * Writes an encoded outbound PDU (`Send.req`, `NotifyResp.ind`, or `Acknowledge.ind`)
     * to a fresh single-file cache slot and returns its temporary `FileProvider` [Uri].
     */
    fun stageOutboundPdu(pduBytes: ByteArray): StagedPduSlot {
        require(pduBytes.isNotEmpty()) { "Outbound PDU bytes cannot be empty" }
        val slotId = generateSlotId()
        val targetFile = resolveConfinedFile(slotId)
        try {
            FileOutputStream(targetFile).use { stream ->
                stream.write(pduBytes)
                stream.fd.sync()
            }
            val uri = uriResolver(context, targetFile)
            return StagedPduSlot(
                slotId = slotId,
                contentUri = uri,
                byteLength = pduBytes.size.toLong(),
            )
        } catch (t: Throwable) {
            targetFile.delete()
            throw t
        }
    }

    /**
     * Allocates an empty destination file in app-private cache for `SmsManager.downloadMultimediaMessage`
     * and returns its writable single-file `FileProvider` [Uri].
     */
    fun createInboundDownloadSlot(): StagedPduSlot {
        val slotId = generateSlotId()
        val targetFile = resolveConfinedFile(slotId)
        try {
            FileOutputStream(targetFile).use { stream ->
                stream.fd.sync()
            }
            val uri = uriResolver(context, targetFile)
            return StagedPduSlot(
                slotId = slotId,
                contentUri = uri,
                byteLength = 0L,
            )
        } catch (t: Throwable) {
            targetFile.delete()
            throw t
        }
    }

    /**
     * Reads a downloaded inbound PDU from [slotId] up to [maxBytes], rejecting oversized carrier responses
     * before allocating heap memory.
     */
    fun readStagedPduBytes(
        slotId: String,
        maxBytes: Int = MmsDecoderLimits.DEFAULT_MAX_PDU_BYTES,
    ): ByteArray {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val file = resolveConfinedFile(slotId)
        if (!file.exists() || !file.isFile) {
            throw IOException("Staged MMS PDU file does not exist")
        }
        val length = file.length()
        if (length > maxBytes.toLong()) {
            throw IOException("Staged MMS PDU exceeds maximum allowed size")
        }
        return FileInputStream(file).use { input ->
            val buffer = ByteArray(length.toInt())
            var offset = 0
            while (offset < buffer.size) {
                val read = input.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
            }
            if (offset == buffer.size) buffer else buffer.copyOf(offset)
        }
    }

    /**
     * Immediately removes the staged PDU file for [slotId] after a `PendingIntent` callback completes.
     */
    fun deleteSlot(slotId: String): Boolean {
        if (!SLOT_ID_REGEX.matches(slotId)) return false
        val file = runCatching { resolveConfinedFile(slotId) }.getOrNull() ?: return false
        return file.exists() && file.delete()
    }

    fun exists(slotId: String): Boolean {
        if (!SLOT_ID_REGEX.matches(slotId)) return false
        val file = runCatching { resolveConfinedFile(slotId) }.getOrNull() ?: return false
        return file.exists()
    }

    /**
     * Sweeps orphaned `.mms` files in `cacheDir/mms_pdu_staging` older than [maxAgeMillis].
     * Returns the count of deleted files.
     */
    fun pruneOrphanedFiles(
        maxAgeMillis: Long = DEFAULT_ORPHAN_MAX_AGE_MS,
        nowEpochMs: Long = clockEpochMs(),
    ): Int {
        require(maxAgeMillis >= 0L) { "maxAgeMillis must be non-negative" }
        val root = File(context.cacheDir, STAGING_SUBDIR)
        if (!root.exists() || !root.isDirectory) return 0
        val canonicalRoot = root.canonicalFile
        val children = root.listFiles() ?: return 0
        var deletedCount = 0
        for (child in children) {
            val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
            if (canonicalChild.parentFile != canonicalRoot || !canonicalChild.isFile) {
                continue
            }
            val ageMs = nowEpochMs - canonicalChild.lastModified()
            if (ageMs >= maxAgeMillis && canonicalChild.delete()) {
                deletedCount++
            }
        }
        return deletedCount
    }

    internal fun resolveConfinedFile(slotId: String): File {
        require(SLOT_ID_REGEX.matches(slotId)) { "Invalid MMS staging slot identifier" }
        val root = stagingDirectory().canonicalFile
        val candidate = File(root, "$FILE_PREFIX$slotId$FILE_SUFFIX").canonicalFile
        if (candidate.parentFile != root) {
            throw SecurityException("Path traversal rejected in MMS PDU staging store")
        }
        return candidate
    }

    private fun generateSlotId(): String =
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .lowercase(Locale.ROOT)

    companion object {
        const val STAGING_SUBDIR: String = "mms_pdu_staging"
        const val FILE_PREFIX: String = "pdu_"
        const val FILE_SUFFIX: String = ".mms"
        const val DEFAULT_ORPHAN_MAX_AGE_MS: Long = 30L * 60L * 1_000L // 30 minutes
        private val SLOT_ID_REGEX = Regex("^[a-f0-9]{32}$")
    }
}
