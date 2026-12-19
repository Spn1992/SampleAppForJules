@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.feature.inbox.InboxUnreadBadgeCalculator
import com.mysmsapp.privatesms.feature.inbox.PREF_UNANSWERED_NUDGES_ENABLED
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeEvaluator
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeResult
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeSuppression
import com.mysmsapp.privatesms.feature.inbox.normalizeCustomGroupName
import com.mysmsapp.privatesms.feature.inbox.parseUnansweredNudgesPreference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

private const val APP_METADATA_TABLE = "app_metadata"
private const val GROUP_CUSTOM_NAME_PREFIX = "group_custom_name:"
private const val LEGACY_CUSTOM_GROUP_NAME_PREFIX = "custom_group_name:"
private const val UNANSWERED_NUDGE_STATE_PREFIX = "unanswered_nudge_state:"

internal data class InboxTabUnreadCounts(
    val byTab: Map<InboxFilterTab, Int> = emptyMap(),
    val byCustomFolderLowercase: Map<String, Int> = emptyMap(),
) {
    fun countForTab(tab: InboxFilterTab): Int = byTab[tab] ?: 0

    fun countForCustomFolder(folderName: String): Int = byCustomFolderLowercase[folderName.trim().lowercase()] ?: 0
}

internal data class LatestThreadMessageMeta(
    val latestMessageId: String,
    val isOutbound: Boolean,
)

/**
 * Computes unread conversation counts across all [InboxFilterTab]s and custom folders via
 * `feature/inbox`'s [InboxUnreadBadgeCalculator], honoring message-level stars from
 * [starredMessageIndex].
 */
internal fun computeInboxTabUnreadCounts(
    threads: List<InboxThreadSummary>,
    starredMessageIndex: StarredMessageThreadIndex = StarredMessageThreadIndex.Empty,
): InboxTabUnreadCounts {
    if (threads.isEmpty()) return InboxTabUnreadCounts()
    val hasStarredIndex = starredMessageIndex != StarredMessageThreadIndex.Empty
    val counts =
        InboxUnreadBadgeCalculator.computeUnreadCountsSinglePass(
            threads = threads,
            isThreadStarred =
                if (hasStarredIndex) {
                    { thread -> threadHasStarredContent(thread, starredMessageIndex) }
                } else {
                    { thread -> thread.isStarred }
                },
            normalizeFolderKey = { folder -> folder.lowercase() },
        )
    return InboxTabUnreadCounts(
        byTab = counts.byTab,
        byCustomFolderLowercase = counts.byCustomFolder,
    )
}

/**
 * Reads all custom group chat names stored in `app_metadata` in a single query.
 * Supports both `group_custom_name:<threadKey>` (authoritative key written by
 * `feature/inbox`'s `saveCustomGroupName`) and `custom_group_name:<threadKey>` alias.
 */
internal fun loadCustomGroupNamesByThreadKey(database: PrivateSmsDatabase): Map<String, String> =
    runCatching {
        val db = database.openHelper.readableDatabase
        val primary = LinkedHashMap<String, String>()
        val fallback = LinkedHashMap<String, String>()
        db
            .query(
                "SELECT metadata_key, metadata_value FROM $APP_METADATA_TABLE " +
                    "WHERE metadata_key LIKE '$GROUP_CUSTOM_NAME_PREFIX%' " +
                    "OR metadata_key LIKE '$LEGACY_CUSTOM_GROUP_NAME_PREFIX%'",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)?.trim().orEmpty()
                    val normalizedName = normalizeCustomGroupName(cursor.getString(1)) ?: continue
                    when {
                        key.startsWith(GROUP_CUSTOM_NAME_PREFIX) -> {
                            val threadKey = key.removePrefix(GROUP_CUSTOM_NAME_PREFIX).trim()
                            if (threadKey.isNotEmpty()) primary[threadKey] = normalizedName
                        }
                        key.startsWith(LEGACY_CUSTOM_GROUP_NAME_PREFIX) -> {
                            val threadKey = key.removePrefix(LEGACY_CUSTOM_GROUP_NAME_PREFIX).trim()
                            if (threadKey.isNotEmpty()) fallback[threadKey] = normalizedName
                        }
                    }
                }
            }
        buildMap {
            putAll(fallback)
            putAll(primary)
        }
    }.getOrDefault(emptyMap())

internal fun observeCustomGroupNamesByThreadKey(
    database: PrivateSmsDatabase,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<Map<String, String>> =
    database.invalidationTracker
        .createFlow(APP_METADATA_TABLE, emitInitialState = true)
        .conflate()
        .map { loadCustomGroupNamesByThreadKey(database) }
        .distinctUntilChanged()
        .flowOn(ioDispatcher)

internal fun applyCustomGroupNames(
    threads: List<InboxThreadSummary>,
    customGroupNamesByKey: Map<String, String>,
): List<InboxThreadSummary> {
    if (threads.isEmpty() || customGroupNamesByKey.isEmpty()) return threads
    return threads.map { thread ->
        val customTitle = resolveThreadMetadataValue(thread, customGroupNamesByKey)
        if (customTitle != null && customTitle != thread.displayTitle) {
            thread.copy(displayTitle = customTitle)
        } else {
            thread
        }
    }
}

internal fun observeUnansweredNudgesEnabled(
    database: PrivateSmsDatabase,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<Boolean> =
    database
        .appMetadataDao()
        .observeByKey(PREF_UNANSWERED_NUDGES_ENABLED)
        .map { entity -> parseUnansweredNudgesPreference(entity?.metadataValue) }
        .distinctUntilChanged()
        .flowOn(ioDispatcher)

internal fun observeUnansweredNudgeSuppressionsByThreadKey(
    database: PrivateSmsDatabase,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<Map<String, UnansweredNudgeSuppression>> =
    database
        .appMetadataDao()
        .observeByKeyPrefix("$UNANSWERED_NUDGE_STATE_PREFIX%")
        .map { entities ->
            if (entities.isEmpty()) {
                emptyMap()
            } else {
                buildMap(entities.size) {
                    for (entity in entities) {
                        val key = entity.metadataKey.trim()
                        if (!key.startsWith(UNANSWERED_NUDGE_STATE_PREFIX)) continue
                        val threadKey = key.removePrefix(UNANSWERED_NUDGE_STATE_PREFIX).trim()
                        val parsed = UnansweredNudgeSuppression.parse(entity.metadataValue) ?: continue
                        if (threadKey.isNotEmpty()) {
                            put(threadKey, parsed)
                        }
                    }
                }
            }
        }.distinctUntilChanged()
        .flowOn(ioDispatcher)

internal fun loadUnansweredNudgeSuppressionsByThreadKey(database: PrivateSmsDatabase): Map<String, UnansweredNudgeSuppression> =
    runCatching {
        val db = database.openHelper.readableDatabase
        buildMap {
            db
                .query(
                    "SELECT metadata_key, metadata_value FROM $APP_METADATA_TABLE " +
                        "WHERE metadata_key LIKE '$UNANSWERED_NUDGE_STATE_PREFIX%'",
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val key = cursor.getString(0)?.trim().orEmpty()
                        if (!key.startsWith(UNANSWERED_NUDGE_STATE_PREFIX)) continue
                        val threadKey = key.removePrefix(UNANSWERED_NUDGE_STATE_PREFIX).trim()
                        val parsed = UnansweredNudgeSuppression.parse(cursor.getString(1)) ?: continue
                        if (threadKey.isNotEmpty()) {
                            put(threadKey, parsed)
                        }
                    }
                }
        }
    }.getOrDefault(emptyMap())

internal fun isThreadCandidateForUnansweredNudge(
    thread: InboxThreadSummary,
    nowMillis: Long,
): Boolean {
    val eligibleCategory = thread.category == SmsCategory.PERSONAL || thread.category == SmsCategory.GENERAL
    if (!eligibleCategory || thread.isArchived || thread.isMuted) return false
    if (thread.isOtp || thread.hasAutoPayNotice || thread.hasDraft) return false
    val ageMillis = nowMillis - thread.timestampEpochMs
    return thread.timestampEpochMs > 0L &&
        ageMillis in UnansweredNudgeEvaluator.MIN_OVERDUE_MILLIS..UnansweredNudgeEvaluator.MAX_OVERDUE_MILLIS
}

internal fun evaluateInboxUnansweredNudgesFromSummaries(
    threads: List<InboxThreadSummary>,
    nudgesEnabled: Boolean,
    nowMillis: Long,
    suppressionsByThreadKey: Map<String, UnansweredNudgeSuppression> = emptyMap(),
): Map<String, UnansweredNudgeResult> {
    if (!nudgesEnabled || threads.isEmpty()) return emptyMap()
    val results = LinkedHashMap<String, UnansweredNudgeResult>()
    for (thread in threads) {
        if (!isThreadCandidateForUnansweredNudge(thread, nowMillis)) continue
        val suppression = resolveThreadMetadataValue(thread, suppressionsByThreadKey)
        val nudge =
            UnansweredNudgeEvaluator.evaluateForThreadSummary(
                summary = thread,
                nowMillis = nowMillis,
                nudgesEnabled = true,
                suppression = suppression,
            )
        if (nudge != null) {
            results[thread.threadKey] = nudge
        }
    }
    return results
}

internal suspend fun evaluateInboxUnansweredNudges(
    threads: List<InboxThreadSummary>,
    nudgesEnabled: Boolean,
    nowMillis: Long,
    suppressionsByThreadKey: Map<String, UnansweredNudgeSuppression> = emptyMap(),
    loadLatestMessage: suspend (InboxThreadSummary) -> LatestThreadMessageMeta?,
): Map<String, UnansweredNudgeResult> {
    if (!nudgesEnabled || threads.isEmpty()) return emptyMap()
    val candidates = threads.filter { isThreadCandidateForUnansweredNudge(it, nowMillis) }
    if (candidates.isEmpty()) return emptyMap()
    val results = LinkedHashMap<String, UnansweredNudgeResult>()
    for (thread in candidates) {
        val latest = runCatchingNonCancellation { loadLatestMessage(thread) }.getOrNull() ?: continue
        val suppression = resolveThreadMetadataValue(thread, suppressionsByThreadKey)
        val nudge =
            UnansweredNudgeEvaluator.evaluateForThreadSummary(
                summary = thread,
                latestMessageId = latest.latestMessageId,
                isLatestMessageOutbound = latest.isOutbound,
                nowMillis = nowMillis,
                nudgesEnabled = true,
                suppression = suppression,
            )
        if (nudge != null) {
            results[thread.threadKey] = nudge
        }
    }
    return results
}

internal suspend fun loadLatestThreadMessageMeta(
    thread: InboxThreadSummary,
    repository: TelephonyThreadRepository,
): LatestThreadMessageMeta? {
    val page =
        repository.loadMessagesPageForThread(
            threadId = thread.threadId,
            fallbackAddress = thread.senderAddress,
            pageSize = 1,
        )
    val latest = page.records.lastOrNull() ?: return null
    return LatestThreadMessageMeta(
        latestMessageId = latest.stableMessageId,
        isOutbound = latest.isOutbound,
    )
}

private fun <T> resolveThreadMetadataValue(
    thread: InboxThreadSummary,
    valuesByKey: Map<String, T>,
): T? {
    valuesByKey[thread.threadKey]?.let { return it }
    val canonicalKey =
        PerThreadNotificationChannelManager.canonicalThreadKey(
            threadId = thread.threadId.takeIf { it > 0L },
            sender = thread.senderAddress,
        )
    if (canonicalKey != null) {
        valuesByKey[canonicalKey]?.let { return it }
    }
    if (thread.threadId > 0L) {
        valuesByKey["thread:${thread.threadId}"]?.let { return it }
    }
    return null
}
