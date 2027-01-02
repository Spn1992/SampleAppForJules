package com.mysmsapp.privatesms.feature.backup.worker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.StatFs
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Snapshot of estimated counts, attachment bytes, total encrypted archive size, and local storage headroom
 * computed from metadata without loading full message tables or reading/hashing binary MMS blobs.
 */
data class BackupPreEstimate(
    val smsCount: Int = 0,
    val mmsCount: Int = 0,
    val mmsAttachmentCount: Int = 0,
    val estimatedAttachmentBytes: Long = 0L,
    val estimatedTotalArchiveBytes: Long = 0L,
    val availableStorageBytes: Long? = null,
    val isLowStorageWarning: Boolean = false,
    val isScopeFiltered: Boolean = false,
)

/**
 * Lightweight conversation entry displayed in the multi-select backup conversation picker.
 */
data class BackupConversationSummary(
    val threadId: Long,
    val displayLabel: String,
    val address: String,
    val messageCount: Int,
    val latestTimestampEpochMs: Long,
)

/**
 * Supplies available local storage bytes for low-space warning comparison.
 */
fun interface StorageSpaceProvider {
    fun availableBytes(): Long?
}

/**
 * Offline, bounded-memory pre-backup estimator and conversation metadata lister.
 */
interface BackupPreEstimator {
    suspend fun estimateBackup(
        selection: BackupContentSelection,
        nowEpochMs: Long,
    ): BackupPreEstimate

    suspend fun listConversations(includeVaultAndTrash: Boolean = true): List<BackupConversationSummary> = emptyList()
}

/**
 * Production [BackupPreEstimator] that scans metadata projections from `TelephonyProvider` and
 * paginated rows from SQLCipher [PrivateSmsDatabase] without loading message bodies or binary blobs.
 */
@Singleton
class DeviceBackupPreEstimator(
    @ApplicationContext private val context: Context,
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    private val storageSpaceProvider: StorageSpaceProvider = DefaultLocalStorageSpaceProvider(context),
    private val requireReadSmsPermissionCheck: Boolean = true,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
) : BackupPreEstimator {
    override suspend fun estimateBackup(
        selection: BackupContentSelection,
        nowEpochMs: Long,
    ): BackupPreEstimate =
        withContext(dispatcherProvider.io) {
            val scopeFilter = selection.resolveScopeFilter(nowEpochMs)
            val canReadSms = !requireReadSmsPermissionCheck || hasReadSmsPermission()
            val includeVaultMetadata = canIncludeVaultMetadata()
            val (counts, availableBytes) =
                collectEstimateSourcesConcurrently(
                    scopeFilter = scopeFilter,
                    includeMmsAttachments = selection.includeMmsAttachments,
                    canReadSms = canReadSms,
                    includeVaultMetadata = includeVaultMetadata,
                )
            val totalBytes = computeEstimatedArchiveBytes(counts, selection)
            val thresholdBytes = computeLowStorageThresholdBytes(totalBytes)
            BackupPreEstimate(
                smsCount = counts.smsCount,
                mmsCount = counts.mmsCount,
                mmsAttachmentCount = counts.mmsAttachmentCount,
                estimatedAttachmentBytes = counts.attachmentBytes,
                estimatedTotalArchiveBytes = totalBytes,
                availableStorageBytes = availableBytes,
                isLowStorageWarning = availableBytes != null && availableBytes < thresholdBytes,
                isScopeFiltered = scopeFilter.hasDateOrThreadScope,
            )
        }

    override suspend fun listConversations(includeVaultAndTrash: Boolean): List<BackupConversationSummary> =
        withContext(dispatcherProvider.io) {
            val canReadSms = !requireReadSmsPermissionCheck || hasReadSmsPermission()
            val includeVaultMetadata = includeVaultAndTrash && canIncludeVaultMetadata()
            val byThread = collectConversationsConcurrently(canReadSms, includeVaultAndTrash, includeVaultMetadata)
            byThread.values
                .map { it.toImmutable() }
                .sortedByDescending { it.latestTimestampEpochMs }
        }

    private suspend fun collectConversationsConcurrently(
        canReadSms: Boolean,
        includeVaultAndTrash: Boolean,
        includeVaultMetadata: Boolean,
    ): Map<Long, MutableConversationSummary> =
        coroutineScope {
            val suppressionDeferred = CompletableDeferred<TelephonySuppressionFilter>()
            val smsDeferred =
                if (canReadSms) {
                    async(dispatcherProvider.io) {
                        LinkedHashMap<Long, MutableConversationSummary>().also { map ->
                            collectTelephonySmsConversations(context.contentResolver, map) { suppressionDeferred.await() }
                        }
                    }
                } else {
                    null
                }
            val mmsDeferred =
                if (canReadSms) {
                    async(dispatcherProvider.io) {
                        LinkedHashMap<Long, MutableConversationSummary>().also { map ->
                            collectTelephonyMmsConversations(context.contentResolver, map) { suppressionDeferred.await() }
                        }
                    }
                } else {
                    null
                }
            val vaultTrashDeferred =
                if (canReadSms || includeVaultAndTrash) {
                    async(dispatcherProvider.io) {
                        val db = loadDatabaseAndCompleteSuppression(canReadSms, suppressionDeferred)
                        if (includeVaultAndTrash) {
                            LinkedHashMap<Long, MutableConversationSummary>().also { map ->
                                collectVaultTrashConversations(db, includeVaultMetadata, map)
                            }
                        } else {
                            null
                        }
                    }
                } else {
                    suppressionDeferred.complete(TelephonySuppressionFilter.EMPTY)
                    null
                }
            mergeConversationMaps(smsDeferred?.await(), mmsDeferred?.await(), vaultTrashDeferred?.await())
        }

    private suspend fun collectEstimateSourcesConcurrently(
        scopeFilter: BackupScopeFilter,
        includeMmsAttachments: Boolean,
        canReadSms: Boolean,
        includeVaultMetadata: Boolean,
    ): Pair<MutableEstimateAccumulator, Long?> =
        coroutineScope {
            val suppressionDeferred = CompletableDeferred<TelephonySuppressionFilter>()
            val auditDaoDeferred =
                if (canReadSms && scopeFilter.hasClutterExclusions) {
                    CompletableDeferred<ClassificationAuditDao?>()
                } else {
                    null
                }
            val smsDeferred =
                if (canReadSms) {
                    async(dispatcherProvider.io) {
                        MutableEstimateAccumulator().also { acc ->
                            accumulateTelephonySmsEstimate(
                                contentResolver = context.contentResolver,
                                scopeFilter = scopeFilter,
                                acc = acc,
                                awaitSuppressionFilter = { suppressionDeferred.await() },
                                awaitClassificationAuditDao = auditDaoDeferred?.let { deferred -> { deferred.await() } },
                            )
                        }
                    }
                } else {
                    null
                }
            val mmsDeferred =
                if (canReadSms) {
                    async(dispatcherProvider.io) {
                        MutableEstimateAccumulator().also { acc ->
                            accumulateTelephonyMmsEstimate(
                                context.contentResolver,
                                scopeFilter,
                                includeMmsAttachments,
                                acc,
                            ) { suppressionDeferred.await() }
                        }
                    }
                } else {
                    null
                }
            val vaultTrashDeferred =
                async(dispatcherProvider.io) {
                    val db = loadDatabaseAndCompleteSuppression(canReadSms, suppressionDeferred, auditDaoDeferred)
                    MutableEstimateAccumulator().also { acc ->
                        accumulateVaultTrashEstimate(db, scopeFilter, includeMmsAttachments, includeVaultMetadata, acc)
                    }
                }
            val storageDeferred =
                async(dispatcherProvider.io) {
                    currentCoroutineContext().ensureActive()
                    storageSpaceProvider.availableBytes()
                }
            val counts = mergeEstimateAccumulators(smsDeferred?.await(), mmsDeferred?.await(), vaultTrashDeferred.await())
            counts to storageDeferred.await()
        }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun loadDatabaseAndCompleteSuppression(
        canReadSms: Boolean,
        suppressionDeferred: CompletableDeferred<TelephonySuppressionFilter>,
        auditDaoDeferred: CompletableDeferred<ClassificationAuditDao?>? = null,
    ): PrivateSmsDatabase =
        try {
            val db = databaseProvider.get()
            val filter =
                if (canReadSms) {
                    TelephonySuppressionFilter.loadFromDatabase(db)
                } else {
                    TelephonySuppressionFilter.EMPTY
                }
            suppressionDeferred.complete(filter)
            auditDaoDeferred?.complete(db.classificationAuditDao())
            db
        } catch (ce: CancellationException) {
            suppressionDeferred.cancel(ce)
            auditDaoDeferred?.cancel(ce)
            throw ce
        } catch (t: Throwable) {
            suppressionDeferred.complete(TelephonySuppressionFilter.FAIL_CLOSED)
            auditDaoDeferred?.complete(null)
            throw t
        }

    private fun canIncludeVaultMetadata(): Boolean {
        val auth = vaultAuthSessionManager ?: return true
        auth.checkVaultAutoLockOnTimeout()
        if (!auth.isAuthStateHydrated.value || auth.hasPinStorageReadError.value) {
            return false
        }
        return !auth.isPinConfigured.value || auth.isUnlocked.value
    }

    private fun hasReadSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS,
        ) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val BASE_ARCHIVE_HEADER_BYTES: Long = 8L * 1024L
        const val ESTIMATED_BYTES_PER_SMS: Long = 384L
        const val ESTIMATED_BYTES_PER_MMS: Long = 1024L
        const val ESTIMATED_SIDECAR_HEADER_BYTES: Long = 512L
        const val OPTIONAL_DATASET_ESTIMATE_BYTES: Long = 32L * 1024L
        const val ATTACHMENT_ENCRYPTION_OVERHEAD_NUMERATOR: Long = 102L
        const val ATTACHMENT_ENCRYPTION_OVERHEAD_DENOMINATOR: Long = 100L
        const val MIN_LOW_STORAGE_SAFETY_MARGIN_BYTES: Long = 10L * 1024L * 1024L
        const val LOW_STORAGE_SAFETY_MARGIN_PERCENT: Long = 15L

        internal fun computeEstimatedArchiveBytes(
            counts: MutableEstimateAccumulator,
            selection: BackupContentSelection,
        ): Long {
            val messageMetadataBytes =
                BASE_ARCHIVE_HEADER_BYTES +
                    counts.smsCount.toLong() * ESTIMATED_BYTES_PER_SMS +
                    counts.mmsCount.toLong() * ESTIMATED_BYTES_PER_MMS
            val optionalDatasetBytes =
                optionalDatasetCount(counts, selection).toLong() * OPTIONAL_DATASET_ESTIMATE_BYTES
            val encryptedAttachmentBytes =
                if (selection.includeMmsAttachments && counts.attachmentBytes > 0L) {
                    (counts.attachmentBytes * ATTACHMENT_ENCRYPTION_OVERHEAD_NUMERATOR) /
                        ATTACHMENT_ENCRYPTION_OVERHEAD_DENOMINATOR +
                        counts.mmsAttachmentCount.toLong() * ESTIMATED_SIDECAR_HEADER_BYTES
                } else {
                    0L
                }
            return messageMetadataBytes + optionalDatasetBytes + encryptedAttachmentBytes
        }

        fun computeLowStorageThresholdBytes(estimatedArchiveBytes: Long): Long {
            val proportionalMargin = (estimatedArchiveBytes * LOW_STORAGE_SAFETY_MARGIN_PERCENT) / 100L
            val safetyMargin = maxOf(MIN_LOW_STORAGE_SAFETY_MARGIN_BYTES, proportionalMargin)
            return estimatedArchiveBytes + safetyMargin
        }

        private fun optionalDatasetCount(
            counts: MutableEstimateAccumulator,
            selection: BackupContentSelection,
        ): Int {
            val hasMatchingMessages = counts.smsCount > 0 || counts.mmsCount > 0
            val excludeEmptyScopedDatasets = selection.includedThreadIds.isNotEmpty() && !hasMatchingMessages
            var count = 0
            if (selection.includeRules) count++
            if (selection.includeReminders && !excludeEmptyScopedDatasets) count++
            if (selection.includeFinance && !excludeEmptyScopedDatasets) count++
            if (selection.includeSettings) count++
            return count
        }
    }
}

internal class DefaultLocalStorageSpaceProvider(
    private val context: Context,
) : StorageSpaceProvider {
    override fun availableBytes(): Long? =
        try {
            val path = context.filesDir?.absolutePath ?: return null
            StatFs(path).availableBytes.takeIf { it >= 0L }
        } catch (_: IllegalArgumentException) {
            null
        }
}
