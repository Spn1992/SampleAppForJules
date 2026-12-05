package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mysmsapp.privatesms.core.common.Clock
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.SecureFileDeleter
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Dedicated [FileProvider] subclass for scoped single-file PDU URI grants to the OS radio/telephony process.
 */
class MmsFileProvider : FileProvider()

data class StagedPduFile(
    val transferId: String,
    val file: File,
    val contentUri: Uri
)

/**
 * Stages outbound `SendReq` and inbound `RetrieveConf` PDU files in private cache
 * (`cacheDir/mms_pdu_staging`), grants narrow single-file `FileProvider` URIs to the radio
 * packages (`com.android.mms.service`, `com.android.phone`), revokes grants + securely wipes
 * files upon `PendingIntent` completion, and sweeps stale orphaned files via `WorkManager`.
 */
class MmsStagingFileManager(
    private val context: Context,
    private val clock: Clock = Clock.SYSTEM,
    private val logger: PrivacySafeLogger = PrivacySafeLogger(),
    private val uriResolver: (Context, String, File) -> Uri = { ctx, authority, file ->
        FileProvider.getUriForFile(ctx, authority, file)
    }
) {
    val stagingDirectory: File
        get() = File(context.cacheDir, STAGING_SUBDIR).apply {
            if (!exists()) {
                mkdirs()
            }
        }

    fun authority(): String = "${context.packageName}$AUTHORITY_SUFFIX"

    fun stageOutboundPdu(transferId: String, pduBytes: ByteArray): StagedPduFile {
        require(pduBytes.isNotEmpty()) { "Outbound PDU payload must not be empty" }
        val sanitizedId = sanitizeTransferId(transferId)
        val file = File(stagingDirectory, "send_$sanitizedId.pdu")
        file.outputStream().use { out ->
            out.write(pduBytes)
            out.fd.sync()
        }
        val uri = uriResolver(context, authority(), file)
        grantRadioPackagesPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        logger.d(TAG, "staged_outbound_pdu", mapOf("sizeBytes" to pduBytes.size))
        return StagedPduFile(transferId = sanitizedId, file = file, contentUri = uri)
    }

    fun createInboundDownloadTarget(transferId: String): StagedPduFile {
        val sanitizedId = sanitizeTransferId(transferId)
        val file = File(stagingDirectory, "download_$sanitizedId.pdu")
        if (file.exists()) {
            SecureFileDeleter.wipeAndDelete(file)
        }
        file.createNewFile()
        val uri = uriResolver(context, authority(), file)
        grantRadioPackagesPermission(
            uri,
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        logger.d(TAG, "staged_inbound_target")
        return StagedPduFile(transferId = sanitizedId, file = file, contentUri = uri)
    }

    fun resolveStagedFile(transferId: String, isInboundDownload: Boolean): File {
        val sanitizedId = sanitizeTransferId(transferId)
        val prefix = if (isInboundDownload) "download_" else "send_"
        return File(stagingDirectory, "$prefix$sanitizedId.pdu")
    }

    /**
     * Immediately revokes temporary URI permissions and securely deletes the staged PDU file
     * when the `PendingIntent` callback fires (Requirement 5).
     */
    fun cleanupTransferFile(transferId: String, isInboundDownload: Boolean, contentUri: Uri? = null): Boolean {
        val targetFile = resolveStagedFile(transferId, isInboundDownload)
        val uriToRevoke = contentUri ?: if (targetFile.exists()) {
            runCatching { uriResolver(context, authority(), targetFile) }.getOrNull()
        } else {
            null
        }
        if (uriToRevoke != null) {
            runCatching {
                context.revokeUriPermission(
                    uriToRevoke,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
        }
        val deleted = SecureFileDeleter.wipeAndDelete(targetFile)
        logger.d(TAG, "cleaned_staged_pdu", mapOf("deleted" to deleted))
        return deleted
    }

    /**
     * Sweeps stale staged PDU files older than [maxAgeMillis] (default 30 minutes) left behind
     * by process death or unreturned radio callbacks.
     */
    fun sweepStaleFiles(maxAgeMillis: Long = DEFAULT_STALE_TTL_MILLIS): Int {
        val dir = File(context.cacheDir, STAGING_SUBDIR)
        if (!dir.exists()) return 0
        val cutoff = clock.nowMillis() - maxAgeMillis
        var deletedCount = 0
        dir.listFiles()?.forEach { candidate ->
            if (candidate.isFile && candidate.name.endsWith(".pdu") && candidate.lastModified() <= cutoff) {
                runCatching {
                    val uri = uriResolver(context, authority(), candidate)
                    context.revokeUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                }
                if (SecureFileDeleter.wipeAndDelete(candidate)) {
                    deletedCount++
                }
            }
        }
        logger.i(TAG, "swept_stale_pdus", mapOf("staleDeletedCount" to deletedCount))
        return deletedCount
    }

    private fun grantRadioPackagesPermission(uri: Uri, modeFlags: Int) {
        RADIO_SYSTEM_PACKAGES.forEach { pkg ->
            runCatching {
                context.grantUriPermission(pkg, uri, modeFlags)
            }
        }
    }

    private fun sanitizeTransferId(raw: String): String {
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9_-]"), "").take(64)
        require(cleaned.isNotEmpty()) { "Invalid transferId" }
        return cleaned
    }

    companion object {
        private const val TAG = "MmsStagingFileMgr"
        const val STAGING_SUBDIR = "mms_pdu_staging"
        const val AUTHORITY_SUFFIX = ".mmsprovider"
        const val DEFAULT_STALE_TTL_MILLIS: Long = 30L * 60L * 1000L // 30 minutes

        private val RADIO_SYSTEM_PACKAGES = listOf(
            "com.android.mms.service",
            "com.android.phone"
        )
    }
}

/**
 * Periodic `WorkManager` worker that sweeps stale temporary PDU files from private cache (Requirement 5).
 * Runs completely offline without any network constraint or foreground service.
 */
class StalePduCleanupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val maxAgeMillis = inputData.getLong(
            KEY_MAX_AGE_MILLIS,
            MmsStagingFileManager.DEFAULT_STALE_TTL_MILLIS
        )
        val manager = MmsStagingFileManager(applicationContext)
        manager.sweepStaleFiles(maxAgeMillis)
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "mysmsapp_stale_mms_pdu_cleanup"
        const val KEY_MAX_AGE_MILLIS = "max_age_millis"

        fun schedulePeriodicSweep(context: Context) {
            val request = PeriodicWorkRequestBuilder<StalePduCleanupWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
