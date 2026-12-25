package com.mysmsapp.privatesms

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ProviderBackedAddressIdProjection
import com.mysmsapp.privatesms.core.database.ProviderBackedThreadIdProjection
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal const val MAX_BATCHED_OBSERVER_URIS = 32
private const val THREAD_ID_QUERY_CHUNK_SIZE = 500

private val SINGLE_ROW_TELEPHONY_BOX_SEGMENTS =
    setOf(
        "inbox",
        "sent",
        "outbox",
        "draft",
        "drafts",
        "failed",
        "queued",
    )

internal fun buildCanonicalProviderMessageUri(
    protocol: MessageProtocol,
    providerId: Long,
): String? {
    if (providerId <= 0L) return null
    return when (protocol) {
        MessageProtocol.SMS -> "content://sms/$providerId"
        MessageProtocol.MMS -> "content://mms/$providerId"
    }
}

internal fun isSingleRowTelephonyUri(rawUri: String?): Boolean {
    if (rawUri.isNullOrBlank()) return false
    val uri = runCatching { rawUri.toUri() }.getOrNull() ?: return false
    if (uri.scheme != "content") return false
    if (uri.authority != "sms" && uri.authority != "mms") return false
    val segments = uri.pathSegments ?: return false
    val idSegment =
        when (segments.size) {
            1 -> segments[0]
            2 -> if (segments[0] in SINGLE_ROW_TELEPHONY_BOX_SEGMENTS) segments[1] else return false
            else -> return false
        }
    return (idSegment.toLongOrNull() ?: 0L) > 0L
}

internal sealed interface ObserverReconcileBatch {
    data object Empty : ObserverReconcileBatch

    data class TargetedUris(
        val uris: List<String>,
    ) : ObserverReconcileBatch

    data object FullCollection : ObserverReconcileBatch
}

/**
 * Coalesces bursts of single-row SMS/MMS [ContentObserver] URIs into a bounded set so multiple
 * distinct messages arriving within the debounce window reconcile via targeted single-row queries
 * instead of escalating immediately to a full collection scan.
 */
internal class TelephonyObserverUriBatcher(
    private val maxBatchedUris: Int = MAX_BATCHED_OBSERVER_URIS,
) {
    private val lock = Any()
    private val pendingUris = LinkedHashSet<String>()
    private var escalateToFullCollection: Boolean = false

    fun record(uriString: String?) {
        synchronized(lock) {
            if (escalateToFullCollection) return
            if (!isSingleRowTelephonyUri(uriString)) {
                escalateToFullCollection = true
                pendingUris.clear()
                return
            }
            pendingUris += uriString!!
            if (pendingUris.size > maxBatchedUris) {
                escalateToFullCollection = true
                pendingUris.clear()
            }
        }
    }

    fun drain(): ObserverReconcileBatch =
        synchronized(lock) {
            val result =
                when {
                    escalateToFullCollection -> ObserverReconcileBatch.FullCollection
                    pendingUris.isNotEmpty() -> ObserverReconcileBatch.TargetedUris(pendingUris.toList())
                    else -> ObserverReconcileBatch.Empty
                }
            escalateToFullCollection = false
            pendingUris.clear()
            result
        }

    fun clear() {
        synchronized(lock) {
            escalateToFullCollection = false
            pendingUris.clear()
        }
    }
}

internal const val DEFAULT_FORCE_RECONCILE_INTERVAL_MS = 15L * 60L * 1000L

internal data class TelephonyTableFingerprint(
    val latestId: Long,
    val latestDate: Long,
)

internal data class TelephonyProviderFingerprint(
    val sms: TelephonyTableFingerprint,
    val mms: TelephonyTableFingerprint,
)

internal fun readTelephonyProviderFingerprint(contentResolver: ContentResolver): TelephonyProviderFingerprint? =
    runCatching {
        val sms =
            queryTableFingerprint(
                contentResolver = contentResolver,
                uri = Telephony.Sms.CONTENT_URI,
                idColumn = Telephony.Sms._ID,
                dateColumn = Telephony.Sms.DATE,
            ) ?: return@runCatching null
        val mms =
            queryTableFingerprint(
                contentResolver = contentResolver,
                uri = Telephony.Mms.CONTENT_URI,
                idColumn = Telephony.Mms._ID,
                dateColumn = Telephony.Mms.DATE,
            ) ?: return@runCatching null
        TelephonyProviderFingerprint(sms = sms, mms = mms)
    }.getOrNull()

private fun queryTableFingerprint(
    contentResolver: ContentResolver,
    uri: Uri,
    idColumn: String,
    dateColumn: String,
): TelephonyTableFingerprint? {
    val projection = arrayOf(idColumn, dateColumn)
    val cursor =
        queryLatestRowCursor(
            contentResolver = contentResolver,
            uri = uri,
            projection = projection,
            idColumn = idColumn,
        ) ?: return null
    cursor.use {
        if (it.moveToFirst()) {
            return TelephonyTableFingerprint(
                latestId = it.getLong(0),
                latestDate = it.getLong(1),
            )
        }
        return TelephonyTableFingerprint(latestId = 0L, latestDate = 0L)
    }
}

private fun queryLatestRowCursor(
    contentResolver: ContentResolver,
    uri: Uri,
    projection: Array<String>,
    idColumn: String,
): Cursor? {
    val queryArgs =
        Bundle().apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(idColumn))
            putInt(
                ContentResolver.QUERY_ARG_SORT_DIRECTION,
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING,
            )
        }
    val bundleCursor =
        try {
            contentResolver.query(uri, projection, queryArgs, null)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }
    if (bundleCursor != null) {
        return bundleCursor
    }
    return contentResolver.query(
        uri,
        projection,
        null,
        null,
        "$idColumn DESC LIMIT 1",
    )
}

/**
 * Coordinates throttled full Telephony reconciliation on Activity resume, skipping redundant full
 * collection scans when the lightweight provider head fingerprint has not changed since the last
 * sync, while enforcing a periodic forced-reconcile staleness interval so background deletions of
 * non-latest rows are still reconciled.
 */
internal class ResumeSyncCoordinator(
    private val minIntervalMs: Long,
    private val forceReconcileIntervalMs: Long = DEFAULT_FORCE_RECONCILE_INTERVAL_MS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val lastProviderReconcileEpochMs = AtomicLong(0L)
    private val lastFullReconcileEpochMs = AtomicLong(0L)
    private val lastReconciledFingerprint = AtomicReference<TelephonyProviderFingerprint?>(null)

    fun tryClaimResumeSyncWindow(
        nowMs: Long,
        roleRestored: Boolean,
    ): Boolean {
        if (roleRestored) {
            lastProviderReconcileEpochMs.set(nowMs)
            return true
        }
        val previousMs = lastProviderReconcileEpochMs.get()
        val cooldownElapsed = previousMs == 0L || nowMs - previousMs >= minIntervalMs
        if (!cooldownElapsed) return false
        return lastProviderReconcileEpochMs.compareAndSet(previousMs, nowMs)
    }

    suspend fun reconcileOnResumeIfNeeded(
        roleRestored: Boolean,
        readFingerprint: () -> TelephonyProviderFingerprint?,
        reconcileFull: suspend () -> Unit,
        nowMs: Long = clockMillis(),
    ): Boolean {
        val previousFingerprint = lastReconciledFingerprint.get()
        val lastFullMs = lastFullReconcileEpochMs.get()
        val forceReconcileDue =
            forceReconcileIntervalMs > 0L &&
                lastFullMs > 0L &&
                nowMs - lastFullMs >= forceReconcileIntervalMs
        val currentFingerprint =
            if (roleRestored || previousFingerprint == null || forceReconcileDue) {
                null
            } else {
                readFingerprint()
            }
        val unchanged =
            !roleRestored &&
                !forceReconcileDue &&
                currentFingerprint != null &&
                previousFingerprint != null &&
                currentFingerprint == previousFingerprint
        if (unchanged) {
            return false
        }
        val result = runCatching { reconcileFull() }
        if (result.isSuccess) {
            lastFullReconcileEpochMs.accumulateAndGet(nowMs, ::maxOf)
            val postSyncFingerprint = readFingerprint() ?: currentFingerprint
            if (postSyncFingerprint != null) {
                lastReconciledFingerprint.set(postSyncFingerprint)
            }
        }
        return true
    }

    fun recordExternalSync(
        nowMs: Long,
        fingerprint: TelephonyProviderFingerprint?,
    ) {
        lastProviderReconcileEpochMs.accumulateAndGet(nowMs, ::maxOf)
        lastFullReconcileEpochMs.accumulateAndGet(nowMs, ::maxOf)
        if (fingerprint != null) {
            lastReconciledFingerprint.set(fingerprint)
        } else {
            lastReconciledFingerprint.set(null)
        }
    }

    fun recordExternalSyncWithoutFingerprint(nowMs: Long) {
        lastProviderReconcileEpochMs.accumulateAndGet(nowMs, ::maxOf)
        lastReconciledFingerprint.set(null)
    }
}

internal suspend fun resolveConversationMetaIdsBounded(
    boundedMessageQueryDao: BoundedMessageQueryDao,
    senderAddress: String,
    threadId: Long,
    reconcileFull: suspend () -> Unit,
): List<Long> {
    val normalized = senderAddress.trim()
    if (threadId <= 0L && normalized.isEmpty()) return emptyList()
    val initial = queryConversationMetaIds(boundedMessageQueryDao, normalized, threadId)
    if (initial.isNotEmpty()) return initial
    runCatching { reconcileFull() }
    return queryConversationMetaIds(boundedMessageQueryDao, normalized, threadId)
}

private suspend fun queryConversationMetaIds(
    boundedMessageQueryDao: BoundedMessageQueryDao,
    normalizedAddress: String,
    threadId: Long,
): List<Long> =
    if (threadId > 0L) {
        boundedMessageQueryDao
            .getProviderBackedIdsByThreadIds(listOf(threadId))
            .asSequence()
            .filter { it.threadId == threadId }
            .map { it.messageMetaId }
            .distinct()
            .toList()
    } else {
        boundedMessageQueryDao
            .getProviderBackedIdsByAddresses(listOf(normalizedAddress))
            .asSequence()
            .filter { it.address.equals(normalizedAddress, ignoreCase = true) }
            .map { it.messageMetaId }
            .distinct()
            .toList()
    }

internal suspend fun resolveThreadsMetaIdsBounded(
    boundedMessageQueryDao: BoundedMessageQueryDao,
    threads: List<InboxThreadSummary>,
    reconcileFull: suspend () -> Unit,
): List<Long> {
    if (threads.isEmpty()) return emptyList()
    val targetThreadIds = threads.mapNotNull { it.threadId.takeIf { id -> id > 0L } }.distinct()
    val fallbackAddresses =
        threads
            .filter { it.threadId <= 0L }
            .map { it.senderAddress.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
    if (targetThreadIds.isEmpty() && fallbackAddresses.isEmpty()) return emptyList()

    val initial = queryThreadsMetaIdProjections(boundedMessageQueryDao, targetThreadIds, fallbackAddresses)
    val missing = findMissingThreadTargets(initial, targetThreadIds, fallbackAddresses)
    if (!missing.hasMissing) {
        return initial.distinctMetaIds()
    }
    runCatching { reconcileFull() }
    val delta =
        queryThreadsMetaIdProjections(
            boundedMessageQueryDao = boundedMessageQueryDao,
            targetThreadIds = missing.threadIds,
            fallbackAddresses = missing.fallbackAddresses,
        )
    return initial.distinctMetaIds(delta)
}

private data class ThreadMetaIdQueryResult(
    val threadRows: List<ProviderBackedThreadIdProjection>,
    val addressRows: List<ProviderBackedAddressIdProjection>,
) {
    fun distinctMetaIds(other: ThreadMetaIdQueryResult? = null): List<Long> {
        val totalCapacity =
            threadRows.size +
                addressRows.size +
                (other?.let { it.threadRows.size + it.addressRows.size } ?: 0)
        val ids = LinkedHashSet<Long>(totalCapacity)
        threadRows.forEach { ids += it.messageMetaId }
        addressRows.forEach { ids += it.messageMetaId }
        other?.threadRows?.forEach { ids += it.messageMetaId }
        other?.addressRows?.forEach { ids += it.messageMetaId }
        return ids.toList()
    }
}

private data class MissingThreadTargets(
    val threadIds: List<Long>,
    val fallbackAddresses: List<String>,
) {
    val hasMissing: Boolean
        get() = threadIds.isNotEmpty() || fallbackAddresses.isNotEmpty()
}

private suspend fun queryThreadsMetaIdProjections(
    boundedMessageQueryDao: BoundedMessageQueryDao,
    targetThreadIds: List<Long>,
    fallbackAddresses: List<String>,
): ThreadMetaIdQueryResult {
    val threadRows = ArrayList<ProviderBackedThreadIdProjection>()
    for (chunk in targetThreadIds.chunked(THREAD_ID_QUERY_CHUNK_SIZE)) {
        threadRows += boundedMessageQueryDao.getProviderBackedIdsByThreadIds(chunk)
    }
    val addressRows = ArrayList<ProviderBackedAddressIdProjection>()
    for (chunk in fallbackAddresses.chunked(THREAD_ID_QUERY_CHUNK_SIZE)) {
        addressRows += boundedMessageQueryDao.getProviderBackedIdsByAddresses(chunk)
    }
    return ThreadMetaIdQueryResult(
        threadRows = threadRows,
        addressRows = addressRows,
    )
}

private fun findMissingThreadTargets(
    result: ThreadMetaIdQueryResult,
    targetThreadIds: List<Long>,
    fallbackAddresses: List<String>,
): MissingThreadTargets {
    val matchedThreadIds = result.threadRows.mapTo(HashSet(result.threadRows.size)) { it.threadId }
    val missingThreadIds = targetThreadIds.filter { it !in matchedThreadIds }
    val matchedAddressesLower = result.addressRows.mapTo(HashSet(result.addressRows.size)) { it.address.lowercase() }
    val missingFallbackAddresses = fallbackAddresses.filter { it.lowercase() !in matchedAddressesLower }
    return MissingThreadTargets(
        threadIds = missingThreadIds,
        fallbackAddresses = missingFallbackAddresses,
    )
}
