@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms

import android.database.Cursor
import androidx.compose.runtime.Immutable
import androidx.core.database.getIntOrNull
import androidx.core.database.getStringOrNull
import androidx.sqlite.db.SupportSQLiteDatabase
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.Locale

private const val STARRED_MESSAGE_META_TABLE = "message_meta"
private const val STARRED_MESSAGE_FTS_TABLE = "message_search_fts"
private const val STARRED_MESSAGE_IN_CLAUSE_CHUNK_SIZE = 200
internal const val STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS = 300

/**
 * Individually starred `PROVIDER_BACKED` SMS or MMS message displayed inside `InboxFilterTab.STARRED`.
 *
 * Resolved strictly from `StarredMessageDao` IDs joined with `message_meta` + `message_search_fts`
 * without scanning non-starred threads or surfacing `VAULT_OWNED` / `TRASH_OWNED` items.
 */
@Immutable
data class InboxStarredMessageItem(
    val messageId: String,
    val threadId: Long,
    val senderAddress: String,
    val senderDisplayName: String = "",
    val bodySnippet: String = "",
    val timestampEpochMs: Long,
    val formattedTimestamp: String = "",
    val isUnread: Boolean = false,
    val isMms: Boolean = false,
    val attachmentCount: Int = 0,
    val mmsPhotoCount: Int = 0,
    val subscriptionId: Int? = null,
    val simSlot: Int? = null,
    val simBadgeLabel: String? = null,
) {
    val resolvedSenderLabel: String
        get() = senderDisplayName.trim().ifEmpty { senderAddress.trim() }
}

internal data class StarredMessageFilterCriteria(
    val selectedSimSubscriptionId: Int? = null,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val unreadOnly: Boolean = false,
    val draftsOnly: Boolean = false,
    val pendingUnstarredMessageIds: Set<String> = emptySet(),
    val blockedSenderFilter: InboxBlockedSenderFilter = InboxBlockedSenderFilter.EMPTY,
)

/**
 * Loads only the `PROVIDER_BACKED` messages whose canonical IDs (`sms:<id>` / `mms:<id>`) are
 * present in [starredMessageIds], ordered reverse-chronologically by message timestamp.
 */
internal suspend fun loadStarredMessageItemsDirect(
    database: PrivateSmsDatabase,
    starredMessageIds: Collection<String>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): List<InboxStarredMessageItem> {
    if (starredMessageIds.isEmpty()) return emptyList()
    return withContext(ioDispatcher) {
        val smsIds = ArrayList<Long>()
        val mmsIds = ArrayList<Long>()
        for (rawId in starredMessageIds) {
            val parsed = parseCanonicalProviderMessageId(rawId) ?: continue
            when (parsed.first) {
                MessageProtocol.SMS -> smsIds += parsed.second
                MessageProtocol.MMS -> mmsIds += parsed.second
            }
        }
        if (smsIds.isEmpty() && mmsIds.isEmpty()) {
            return@withContext emptyList()
        }

        val itemsById = LinkedHashMap<String, InboxStarredMessageItem>()
        val db = database.openHelper.readableDatabase
        runCatching {
            queryProtocolStarredMessages(db, MessageProtocol.SMS, smsIds, itemsById)
            queryProtocolStarredMessages(db, MessageProtocol.MMS, mmsIds, itemsById)
        }.fold(
            onSuccess = {
                itemsById.values.sortedWith(
                    compareByDescending<InboxStarredMessageItem> { it.timestampEpochMs }
                        .thenByDescending { it.messageId },
                )
            },
            onFailure = { emptyList() },
        )
    }
}

private fun queryProtocolStarredMessages(
    db: SupportSQLiteDatabase,
    protocol: MessageProtocol,
    providerIds: List<Long>,
    outItemsById: MutableMap<String, InboxStarredMessageItem>,
) {
    if (providerIds.isEmpty()) return
    val idPrefix = if (protocol == MessageProtocol.MMS) "mms:" else "sms:"
    for (chunk in providerIds.distinct().chunked(STARRED_MESSAGE_IN_CLAUSE_CHUNK_SIZE)) {
        val placeholders = chunk.joinToString(",") { "?" }
        val sql =
            "SELECT m.thread_id, m.address, m.provider_message_id, m.timestamp_millis, " +
                "m.is_read, m.display_title, m.preview_summary, m.attachment_count, " +
                "m.mms_photo_count, m.subscription_id, m.sim_slot, " +
                "SUBSTR(LTRIM(fts.searchable_body, ' ' || char(9) || char(10) || char(13)), " +
                "1, $STARRED_MESSAGE_BODY_SNIPPET_MAX_CHARS) " +
                "FROM $STARRED_MESSAGE_META_TABLE AS m " +
                "LEFT JOIN $STARRED_MESSAGE_FTS_TABLE AS fts ON fts.rowid = m.message_meta_id " +
                "WHERE m.storage_state = ? AND m.protocol = ? AND m.provider_message_id IN ($placeholders)"
        val args =
            Array<Any>(2 + chunk.size) { index ->
                when (index) {
                    0 -> MessageStorageState.PROVIDER_BACKED.name
                    1 -> protocol.name
                    else -> chunk[index - 2]
                }
            }
        db.query(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                val item = readStarredMessageRow(cursor, protocol, idPrefix) ?: continue
                val existing = outItemsById[item.messageId]
                outItemsById[item.messageId] =
                    existing?.takeIf { it.timestampEpochMs >= item.timestampEpochMs } ?: item
            }
        }
    }
}

internal sealed interface StarredMessagesBatchLoadResult {
    data class Ready(
        val text: String,
        val containsOtp: Boolean,
        val copiedCount: Int,
    ) : StarredMessagesBatchLoadResult

    data object Unavailable : StarredMessagesBatchLoadResult

    data object ReadError : StarredMessagesBatchLoadResult
}

/**
 * Resolves chronological text, OTP sensitivity, and non-blank message count for [selectedItems]
 * using [fullBodiesById] when present and falling back to each item's `bodySnippet`.
 *
 * Evaluates OTP detection per individual message body (and on the combined batch) so adjacent text
 * from separate messages cannot mask an OTP code.
 */
internal fun buildStarredMessagesBatchPayload(
    selectedItems: List<InboxStarredMessageItem>,
    fullBodiesById: Map<String, String> = emptyMap(),
): StarredMessagesBatchLoadResult {
    if (selectedItems.isEmpty()) return StarredMessagesBatchLoadResult.Unavailable
    val resolvedBodies =
        selectedItems
            .sortedWith(
                compareBy<InboxStarredMessageItem> { it.timestampEpochMs }
                    .thenBy { it.messageId },
            ).mapNotNull { item ->
                val resolved =
                    fullBodiesById[item.messageId]
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: item.bodySnippet.trim()
                resolved.takeIf { it.isNotEmpty() }
            }
    if (resolvedBodies.isEmpty()) return StarredMessagesBatchLoadResult.Unavailable
    val combinedText = resolvedBodies.joinToString(separator = "\n\n")
    val containsOtp =
        resolvedBodies.any { OtpCodeExtractor.isOtpMessage(it) } ||
            OtpCodeExtractor.isOtpMessage(combinedText)
    return StarredMessagesBatchLoadResult.Ready(
        text = combinedText,
        containsOtp = containsOtp,
        copiedCount = resolvedBodies.size,
    )
}

/**
 * Formats selected starred messages chronologically (`timestampEpochMs`, then `messageId`) using
 * [fullBodiesById] when present and falling back to each item's `bodySnippet`, joining multiple
 * non-blank messages with blank lines (`\n\n`).
 */
internal fun formatStarredMessagesBatchText(
    selectedItems: List<InboxStarredMessageItem>,
    fullBodiesById: Map<String, String> = emptyMap(),
): String =
    when (val result = buildStarredMessagesBatchPayload(selectedItems, fullBodiesById)) {
        is StarredMessagesBatchLoadResult.Ready -> result.text
        StarredMessagesBatchLoadResult.Unavailable,
        StarredMessagesBatchLoadResult.ReadError,
        -> ""
    }

/**
 * Loads full untruncated `PROVIDER_BACKED` message text for [selectedItems] from SQLCipher
 * (`message_meta` + `message_search_fts`), returning a typed [StarredMessagesBatchLoadResult] that
 * distinguishes ready payloads (including per-message OTP detection and resolved message count),
 * unavailable/blank batches, and SQLCipher storage read failures.
 *
 * Rows that are `VAULT_OWNED`, `TRASH_OWNED`, or no longer `PROVIDER_BACKED` are strictly excluded
 * so private Vault or Recycle Bin content never leaks into batch copy or forward payloads.
 */
internal suspend fun loadStarredMessagesBatchResult(
    database: PrivateSmsDatabase,
    selectedItems: List<InboxStarredMessageItem>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): StarredMessagesBatchLoadResult {
    if (selectedItems.isEmpty()) return StarredMessagesBatchLoadResult.Unavailable
    return withContext(ioDispatcher) {
        val smsIds = ArrayList<Long>()
        val mmsIds = ArrayList<Long>()
        for (item in selectedItems) {
            val parsed = parseCanonicalProviderMessageId(item.messageId) ?: continue
            when (parsed.first) {
                MessageProtocol.SMS -> smsIds += parsed.second
                MessageProtocol.MMS -> mmsIds += parsed.second
            }
        }
        if (smsIds.isEmpty() && mmsIds.isEmpty()) {
            return@withContext StarredMessagesBatchLoadResult.Unavailable
        }

        val fullBodiesById = LinkedHashMap<String, String>()
        runCatching {
            val db = database.openHelper.readableDatabase
            queryProtocolStarredMessageFullBodies(db, MessageProtocol.SMS, smsIds, fullBodiesById)
            queryProtocolStarredMessageFullBodies(db, MessageProtocol.MMS, mmsIds, fullBodiesById)
        }.fold(
            onSuccess = {
                val providerBackedItems = selectedItems.filter { it.messageId in fullBodiesById }
                buildStarredMessagesBatchPayload(
                    selectedItems = providerBackedItems,
                    fullBodiesById = fullBodiesById,
                )
            },
            onFailure = { throwable ->
                if (throwable is CancellationException) throw throwable
                StarredMessagesBatchLoadResult.ReadError
            },
        )
    }
}

/**
 * Loads full untruncated `PROVIDER_BACKED` message text for [selectedItems] from SQLCipher
 * (`message_meta` + `message_search_fts`), falling back to `bodySnippet` only for matched
 * `PROVIDER_BACKED` rows whose full body is blank, and joins multiple messages chronologically
 * with blank lines (`\n\n`).
 *
 * Rows that are `VAULT_OWNED`, `TRASH_OWNED`, or no longer `PROVIDER_BACKED` are strictly excluded
 * so private Vault or Recycle Bin content never leaks into batch copy or forward payloads.
 */
internal suspend fun loadStarredMessagesBatchText(
    database: PrivateSmsDatabase,
    selectedItems: List<InboxStarredMessageItem>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): String =
    when (
        val result =
            loadStarredMessagesBatchResult(
                database = database,
                selectedItems = selectedItems,
                ioDispatcher = ioDispatcher,
            )
    ) {
        is StarredMessagesBatchLoadResult.Ready -> result.text
        StarredMessagesBatchLoadResult.Unavailable,
        StarredMessagesBatchLoadResult.ReadError,
        -> ""
    }

private fun queryProtocolStarredMessageFullBodies(
    db: SupportSQLiteDatabase,
    protocol: MessageProtocol,
    providerIds: List<Long>,
    outBodiesById: MutableMap<String, String>,
) {
    if (providerIds.isEmpty()) return
    val idPrefix = if (protocol == MessageProtocol.MMS) "mms:" else "sms:"
    for (chunk in providerIds.distinct().chunked(STARRED_MESSAGE_IN_CLAUSE_CHUNK_SIZE)) {
        val placeholders = chunk.joinToString(",") { "?" }
        val sql =
            "SELECT m.provider_message_id, m.preview_summary, fts.searchable_body " +
                "FROM $STARRED_MESSAGE_META_TABLE AS m " +
                "LEFT JOIN $STARRED_MESSAGE_FTS_TABLE AS fts ON fts.rowid = m.message_meta_id " +
                "WHERE m.storage_state = ? AND m.protocol = ? AND m.provider_message_id IN ($placeholders)"
        val args =
            Array<Any>(2 + chunk.size) { index ->
                when (index) {
                    0 -> MessageStorageState.PROVIDER_BACKED.name
                    1 -> protocol.name
                    else -> chunk[index - 2]
                }
            }
        db.query(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                readStarredMessageFullBodyRow(cursor, idPrefix, outBodiesById)
            }
        }
    }
}

private fun readStarredMessageFullBodyRow(
    cursor: Cursor,
    idPrefix: String,
    outBodiesById: MutableMap<String, String>,
) {
    val providerId = cursor.getLong(0)
    if (providerId <= 0L) return
    val messageId = "$idPrefix$providerId"
    val previewSummary = cursor.getString(1).orEmpty().trim()
    val searchableBody = cursor.getStringOrNull(2).orEmpty().trim()
    val resolvedBody = searchableBody.ifEmpty { previewSummary }
    val existing = outBodiesById[messageId]
    if (existing == null || (existing.isEmpty() && resolvedBody.isNotEmpty())) {
        outBodiesById[messageId] = resolvedBody
    }
}

private fun readStarredMessageRow(
    cursor: Cursor,
    protocol: MessageProtocol,
    idPrefix: String,
): InboxStarredMessageItem? {
    val providerId = cursor.getLong(2)
    if (providerId <= 0L) return null
    val previewSummary = cursor.getString(6).orEmpty().trim()
    val searchableBody = cursor.getStringOrNull(11).orEmpty().trim()
    return InboxStarredMessageItem(
        messageId = "$idPrefix$providerId",
        threadId = cursor.getLong(0),
        senderAddress = cursor.getString(1).orEmpty(),
        senderDisplayName = cursor.getString(5).orEmpty(),
        bodySnippet = searchableBody.ifEmpty { previewSummary },
        timestampEpochMs = cursor.getLong(3),
        isUnread = cursor.getInt(4) == 0,
        isMms = protocol == MessageProtocol.MMS,
        attachmentCount = cursor.getInt(7),
        mmsPhotoCount = cursor.getInt(8),
        subscriptionId = cursor.getIntOrNull(9),
        simSlot = cursor.getIntOrNull(10),
    )
}

/**
 * Observes individually starred `PROVIDER_BACKED` messages in reverse-chronological order.
 * Immediately emits an empty list without observing `message_meta` when no messages are starred.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeStarredMessageItems(
    database: PrivateSmsDatabase,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<List<InboxStarredMessageItem>> =
    database
        .starredMessageDao()
        .observeStarredMessageIds()
        .distinctUntilChanged()
        .flatMapLatest { starredIds ->
            if (starredIds.isEmpty()) {
                flowOf(emptyList())
            } else {
                database.invalidationTracker
                    .createFlow(STARRED_MESSAGE_META_TABLE, emitInitialState = true)
                    .conflate()
                    .map {
                        loadStarredMessageItemsDirect(
                            database = database,
                            starredMessageIds = starredIds,
                            ioDispatcher = ioDispatcher,
                        )
                    }.distinctUntilChanged()
            }
        }.distinctUntilChanged()
        .flowOn(ioDispatcher)

@Immutable
internal data class StarredThreadLookup(
    val threadsById: Map<Long, InboxThreadSummary>,
    val threadsByAddress: Map<String, InboxThreadSummary>,
) {
    companion object {
        val EMPTY = StarredThreadLookup(emptyMap(), emptyMap())
    }
}

internal fun buildStarredThreadLookup(threads: List<InboxThreadSummary>): StarredThreadLookup {
    if (threads.isEmpty()) return StarredThreadLookup.EMPTY
    val threadsById = HashMap<Long, InboxThreadSummary>(threads.size)
    val threadsByAddress = HashMap<String, InboxThreadSummary>(threads.size)
    for (thread in threads) {
        if (thread.threadId > 0L) {
            threadsById[thread.threadId] = thread
        }
        val normalizedAddress = thread.senderAddress.trim().lowercase(Locale.ROOT)
        if (normalizedAddress.isNotEmpty()) {
            threadsByAddress[normalizedAddress] = thread
        }
    }
    return StarredThreadLookup(
        threadsById = threadsById,
        threadsByAddress = threadsByAddress,
    )
}

internal fun findParentThreadForStarredMessage(
    item: InboxStarredMessageItem,
    threadsById: Map<Long, InboxThreadSummary>,
    threadsByAddress: Map<String, InboxThreadSummary>,
): InboxThreadSummary? {
    if (item.threadId > 0L) {
        threadsById[item.threadId]?.let { return it }
    }
    val normalizedAddress = item.senderAddress.trim().lowercase(Locale.ROOT)
    return if (normalizedAddress.isNotEmpty()) {
        threadsByAddress[normalizedAddress]
    } else {
        null
    }
}

internal fun starredMessageMatchesSimFilter(
    item: InboxStarredMessageItem,
    selectedSimSubscriptionId: Int?,
    availableSims: List<ActiveSimSlot>,
    parentThread: InboxThreadSummary? = null,
): Boolean {
    if (selectedSimSubscriptionId == null) return true
    val selectedSim = availableSims.firstOrNull { it.subscriptionId == selectedSimSubscriptionId } ?: return false
    val itemSubId = item.subscriptionId
    if (itemSubId != null && itemSubId > 0) {
        return itemSubId == selectedSim.subscriptionId
    }
    val itemSlot = item.simSlot
    if (itemSlot != null && itemSlot > 0) {
        return itemSlot == selectedSim.slotNumber
    }
    val badgeLabel = item.simBadgeLabel?.trim().orEmpty()
    if (badgeLabel.isNotEmpty()) {
        if (badgeLabel.equals(selectedSim.chipLabel, ignoreCase = true)) return true
        val parsedSlot = SimColorResolver.parseSimSlotNumber(badgeLabel)
        if (parsedSlot != null) return parsedSlot == selectedSim.slotNumber
    }
    return parentThread != null &&
        threadMatchesSimFilter(
            thread = parentThread,
            selectedSimSubscriptionId = selectedSimSubscriptionId,
            availableSims = availableSims,
        )
}

internal fun resolveStarredMessageSimBadgeLabel(
    item: InboxStarredMessageItem,
    availableSims: List<ActiveSimSlot>,
    parentThread: InboxThreadSummary?,
): String? {
    item.simBadgeLabel
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { return it }
    if (availableSims.size > 1) {
        item.subscriptionId
            ?.takeIf { it > 0 }
            ?.let { subId -> availableSims.firstOrNull { it.subscriptionId == subId }?.chipLabel }
            ?.let { return it }
        item.simSlot
            ?.takeIf { it > 0 }
            ?.let { slot -> availableSims.firstOrNull { it.slotNumber == slot }?.chipLabel }
            ?.let { return it }
    }
    return parentThread?.simBadgeLabel?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun filterVisibleStarredMessages(
    starredMessages: List<InboxStarredMessageItem>,
    threads: List<InboxThreadSummary> = emptyList(),
    criteria: StarredMessageFilterCriteria,
    threadLookup: StarredThreadLookup? = null,
): List<InboxStarredMessageItem> {
    if (starredMessages.isEmpty()) return emptyList()
    val resolvedLookup = threadLookup ?: buildStarredThreadLookup(threads)
    return starredMessages
        .asSequence()
        .filter { item -> item.messageId !in criteria.pendingUnstarredMessageIds }
        .filterNot { item -> criteria.blockedSenderFilter.isBlockedSingleSender(item.senderAddress) }
        .filter { item ->
            val parentThread =
                findParentThreadForStarredMessage(
                    item = item,
                    threadsById = resolvedLookup.threadsById,
                    threadsByAddress = resolvedLookup.threadsByAddress,
                )
            val isArchived = parentThread?.isArchived == true
            val simMatches =
                starredMessageMatchesSimFilter(
                    item = item,
                    selectedSimSubscriptionId = criteria.selectedSimSubscriptionId,
                    availableSims = criteria.availableSims,
                    parentThread = parentThread,
                )
            val unreadMatches = !criteria.unreadOnly || item.isUnread
            val draftMatches = !criteria.draftsOnly || parentThread?.hasDraft == true
            !isArchived && simMatches && unreadMatches && draftMatches
        }.sortedWith(
            compareByDescending<InboxStarredMessageItem> { it.timestampEpochMs }
                .thenByDescending { it.messageId },
        ).toList()
}

/**
 * Selects conversation-level starred threads to render in the Starred tab alongside individual
 * starred messages.
 *
 * - Threads starred at the conversation level (`thread.isStarred == true`) are preserved whenever
 *   they have no individually starred message currently visible in [visibleStarredMessages].
 * - Threads that are NOT starred at the conversation level (`thread.isStarred == false`) are kept
 *   only when [allStarredMessages] has no resolved entries for that thread (preserving legacy
 *   `starredMessageIndex`-only callers before message-level hydration).
 */
internal fun selectFallbackStarredThreads(
    visibleThreads: List<InboxThreadSummary>,
    allStarredMessages: List<InboxStarredMessageItem>,
    visibleStarredMessages: List<InboxStarredMessageItem>,
): List<InboxThreadSummary> {
    if (visibleThreads.isEmpty()) return emptyList()
    val visibleMsgThreadIds = visibleStarredMessages.mapNotNull { it.threadId.takeIf { id -> id > 0L } }.toSet()
    val visibleMsgAddresses =
        visibleStarredMessages
            .mapNotNull {
                it.senderAddress
                    .trim()
                    .lowercase(Locale.ROOT)
                    .takeIf { addr -> addr.isNotEmpty() }
            }.toSet()
    val allMsgThreadIds = allStarredMessages.mapNotNull { it.threadId.takeIf { id -> id > 0L } }.toSet()
    val allMsgAddresses =
        allStarredMessages
            .mapNotNull {
                it.senderAddress
                    .trim()
                    .lowercase(Locale.ROOT)
                    .takeIf { addr -> addr.isNotEmpty() }
            }.toSet()

    return visibleThreads.filter { thread ->
        val normalizedAddress = thread.senderAddress.trim().lowercase(Locale.ROOT)
        val hasVisibleStarredMessage =
            (thread.threadId > 0L && thread.threadId in visibleMsgThreadIds) ||
                (normalizedAddress.isNotEmpty() && normalizedAddress in visibleMsgAddresses)
        if (hasVisibleStarredMessage) {
            false
        } else if (thread.isStarred) {
            true
        } else {
            val resolvedInStarredMessages =
                (thread.threadId > 0L && thread.threadId in allMsgThreadIds) ||
                    (normalizedAddress.isNotEmpty() && normalizedAddress in allMsgAddresses)
            !resolvedInStarredMessages
        }
    }
}
