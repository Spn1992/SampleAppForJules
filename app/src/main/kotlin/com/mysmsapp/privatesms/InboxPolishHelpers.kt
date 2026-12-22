@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.feature.inbox.InboxUnreadBadgeCalculator
import com.mysmsapp.privatesms.feature.inbox.PREF_UNANSWERED_NUDGES_ENABLED
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeEvaluator
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeResult
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeSuppression
import com.mysmsapp.privatesms.feature.inbox.normalizeCustomGroupName
import com.mysmsapp.privatesms.feature.inbox.parseUnansweredNudgesPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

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
 * Maps custom group name rows from `group_custom_name:` (authoritative) and `custom_group_name:`
 * (legacy alias) into a thread-key lookup map, trimming whitespace, dropping invalid names, and
 * ensuring `group_custom_name:<threadKey>` overrides `custom_group_name:<threadKey>`.
 */
internal fun mapCustomGroupNamesByThreadKey(
    primaryRows: List<AppMetadataEntity>,
    legacyRows: List<AppMetadataEntity>,
): Map<String, String> {
    if (primaryRows.isEmpty() && legacyRows.isEmpty()) return emptyMap()
    return buildMap(legacyRows.size + primaryRows.size) {
        putCustomGroupNames(rows = legacyRows, prefix = LEGACY_CUSTOM_GROUP_NAME_PREFIX)
        putCustomGroupNames(rows = primaryRows, prefix = GROUP_CUSTOM_NAME_PREFIX)
    }
}

private fun MutableMap<String, String>.putCustomGroupNames(
    rows: List<AppMetadataEntity>,
    prefix: String,
) {
    for (entity in rows) {
        val key = entity.metadataKey.trim()
        if (!key.startsWith(prefix)) continue
        val normalizedName = normalizeCustomGroupName(entity.metadataValue) ?: continue
        val threadKey = key.removePrefix(prefix).trim()
        if (threadKey.isNotEmpty()) {
            put(threadKey, normalizedName)
        }
    }
}

/**
 * Reads all custom group chat names stored in `app_metadata` using indexed primary-key prefix
 * queries. Supports both `group_custom_name:<threadKey>` (authoritative key written by
 * `feature/inbox`'s `saveCustomGroupName`) and `custom_group_name:<threadKey>` alias.
 */
internal suspend fun loadCustomGroupNamesByThreadKey(database: PrivateSmsDatabase): Map<String, String> =
    runCatching {
        val dao = database.appMetadataDao()
        val primaryRows = dao.getByKeyPrefix(GROUP_CUSTOM_NAME_PREFIX)
        val legacyRows = dao.getByKeyPrefix(LEGACY_CUSTOM_GROUP_NAME_PREFIX)
        mapCustomGroupNamesByThreadKey(primaryRows = primaryRows, legacyRows = legacyRows)
    }.onFailure { throwable ->
        if (throwable is CancellationException) throw throwable
    }.getOrDefault(emptyMap())

internal fun observeCustomGroupNamesByThreadKey(
    database: PrivateSmsDatabase,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<Map<String, String>> {
    val dao = database.appMetadataDao()
    return combine(
        dao.observeByKeyPrefixIndexed(GROUP_CUSTOM_NAME_PREFIX),
        dao.observeByKeyPrefixIndexed(LEGACY_CUSTOM_GROUP_NAME_PREFIX),
    ) { primaryRows, legacyRows ->
        mapCustomGroupNamesByThreadKey(primaryRows = primaryRows, legacyRows = legacyRows)
    }.distinctUntilChanged()
        .flowOn(ioDispatcher)
}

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
