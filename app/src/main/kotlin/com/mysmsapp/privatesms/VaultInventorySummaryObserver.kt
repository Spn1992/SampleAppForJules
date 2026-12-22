package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Lightweight aggregate counts used by the Inbox home banner (`DefaultSmsRoleBanner`) without
 * materializing full `MessageMetaEntity` rows or grouping/sorting on `Dispatchers.Main`.
 */
internal data class VaultBannerSummaryCounts(
    val vaultMessageCount: Int = 0,
    val recycleBinMessageCount: Int = 0,
    val vaultConversationCount: Int = 0,
    val vaultMmsPhotoCount: Int = 0,
    val nonVaultRecycleBinMessageCount: Int = recycleBinMessageCount,
) {
    fun toVaultTrashInventory(isVaultBiometricLocked: Boolean): VaultTrashInventory =
        toVaultTrashInventory(
            vaultSessionMode =
                if (isVaultBiometricLocked) {
                    VaultSessionMode.LOCKED
                } else {
                    VaultSessionMode.UNLOCKED_REAL
                },
        )

    fun toVaultTrashInventory(vaultSessionMode: VaultSessionMode): VaultTrashInventory {
        val isRealUnlocked = vaultSessionMode == VaultSessionMode.UNLOCKED_REAL
        return VaultTrashInventory(
            vaultConversationCount = if (isRealUnlocked) vaultConversationCount else 0,
            vaultMessageCount = if (isRealUnlocked) vaultMessageCount else 0,
            vaultMmsPhotoCount = if (isRealUnlocked) vaultMmsPhotoCount else 0,
            isVaultBiometricLocked = !isRealUnlocked,
            recycleBinMessageCount = if (isRealUnlocked) recycleBinMessageCount else nonVaultRecycleBinMessageCount,
            recycleBinMmsCount = 0,
            recycleBinLeadItemTitle = null,
            hiddenThreads = emptyList(),
        )
    }
}

private const val MESSAGE_META_TABLE = "message_meta"
private const val STARRED_IN_CLAUSE_CHUNK_SIZE = 200

private val VAULT_BANNER_SUMMARY_SQL =
    """
    SELECT
        COALESCE(SUM(CASE WHEN storage_state = '${MessageStorageState.VAULT_OWNED.name}' THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN storage_state = '${MessageStorageState.TRASH_OWNED.name}' THEN 1 ELSE 0 END), 0),
        COUNT(DISTINCT CASE WHEN storage_state = '${MessageStorageState.VAULT_OWNED.name}' THEN thread_id END),
        COALESCE(SUM(CASE WHEN storage_state = '${MessageStorageState.VAULT_OWNED.name}' THEN mms_photo_count ELSE 0 END), 0),
        COALESCE(
            SUM(
                CASE
                    WHEN storage_state = '${MessageStorageState.TRASH_OWNED.name}'
                        AND (origin_before_trash IS NULL OR origin_before_trash != '${MessageStorageState.VAULT_OWNED.name}')
                    THEN 1
                    ELSE 0
                END
            ),
            0
        )
    FROM $MESSAGE_META_TABLE
    WHERE storage_state IN ('${MessageStorageState.VAULT_OWNED.name}', '${MessageStorageState.TRASH_OWNED.name}')
    """.trimIndent()

internal fun queryVaultBannerSummaryCounts(database: PrivateSmsDatabase): VaultBannerSummaryCounts =
    runCatching {
        val db = database.openHelper.readableDatabase
        db.query(VAULT_BANNER_SUMMARY_SQL).use { cursor ->
            if (cursor.moveToFirst()) {
                VaultBannerSummaryCounts(
                    vaultMessageCount = cursor.getInt(0),
                    recycleBinMessageCount = cursor.getInt(1),
                    vaultConversationCount = cursor.getInt(2),
                    vaultMmsPhotoCount = cursor.getInt(3),
                    nonVaultRecycleBinMessageCount = cursor.getInt(4),
                )
            } else {
                VaultBannerSummaryCounts()
            }
        }
    }.getOrDefault(VaultBannerSummaryCounts())

/**
 * Observes lightweight vault/recycle-bin banner counts off the main thread.
 *
 * Uses Room's invalidation tracker on `message_meta` with `conflate()` + `distinctUntilChanged()`
 * so routine `PROVIDER_BACKED` writes execute a single indexed aggregate query on [ioDispatcher]
 * and drop unchanged emissions before they reach Compose on `Dispatchers.Main`.
 */
internal fun observeVaultBannerInventorySummary(
    database: PrivateSmsDatabase,
    isVaultBiometricLockedFlow: Flow<Boolean>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<VaultTrashInventory> =
    observeVaultBannerInventorySummary(
        database = database,
        vaultSessionModeFlow =
            isVaultBiometricLockedFlow.map { isLocked ->
                if (isLocked) VaultSessionMode.LOCKED else VaultSessionMode.UNLOCKED_REAL
            },
        ioDispatcher = ioDispatcher,
    )

@JvmName("observeVaultBannerInventorySummaryForSessionMode")
internal fun observeVaultBannerInventorySummary(
    database: PrivateSmsDatabase,
    vaultSessionModeFlow: Flow<VaultSessionMode>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<VaultTrashInventory> {
    val summaryCountsFlow =
        database.invalidationTracker
            .createFlow(MESSAGE_META_TABLE, emitInitialState = true)
            .conflate()
            .map { queryVaultBannerSummaryCounts(database) }
            .distinctUntilChanged()

    return combine(
        summaryCountsFlow,
        vaultSessionModeFlow.distinctUntilChanged(),
    ) { counts, sessionMode ->
        counts.toVaultTrashInventory(vaultSessionMode = sessionMode)
    }.distinctUntilChanged()
        .flowOn(ioDispatcher)
}

/**
 * Looks up `PROVIDER_BACKED` threads containing any of [starredMessageIds] using the composite
 * `(protocol, provider_message_id)` index on `message_meta`, avoiding full table scans across all
 * provider-backed messages.
 */
internal suspend fun loadStarredMessageThreadIndexDirect(
    database: PrivateSmsDatabase,
    starredMessageIds: Set<String>,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): StarredMessageThreadIndex {
    if (starredMessageIds.isEmpty()) return StarredMessageThreadIndex.Empty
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
            return@withContext StarredMessageThreadIndex.Empty
        }

        val threadIds = LinkedHashSet<Long>()
        val fallbackAddresses = LinkedHashSet<String>()
        val db = database.openHelper.readableDatabase
        runCatching {
            queryProtocolStarredThreads(db, MessageProtocol.SMS, smsIds, threadIds, fallbackAddresses)
            queryProtocolStarredThreads(db, MessageProtocol.MMS, mmsIds, threadIds, fallbackAddresses)
        }.fold(
            onSuccess = {
                StarredMessageThreadIndex(
                    threadIds = threadIds,
                    fallbackAddresses = fallbackAddresses,
                )
            },
            onFailure = { StarredMessageThreadIndex.Empty },
        )
    }
}

private fun queryProtocolStarredThreads(
    db: androidx.sqlite.db.SupportSQLiteDatabase,
    protocol: MessageProtocol,
    providerIds: List<Long>,
    threadIds: MutableSet<Long>,
    fallbackAddresses: MutableSet<String>,
) {
    if (providerIds.isEmpty()) return
    for (chunk in providerIds.chunked(STARRED_IN_CLAUSE_CHUNK_SIZE)) {
        val placeholders = chunk.joinToString(",") { "?" }
        val sql =
            "SELECT DISTINCT thread_id, address FROM $MESSAGE_META_TABLE " +
                "WHERE storage_state = ? AND protocol = ? AND provider_message_id IN ($placeholders)"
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
                recordStarredRow(
                    threadId = cursor.getLong(0),
                    address = cursor.getString(1).orEmpty(),
                    threadIds = threadIds,
                    fallbackAddresses = fallbackAddresses,
                )
            }
        }
    }
}

private fun recordStarredRow(
    threadId: Long,
    address: String,
    threadIds: MutableSet<Long>,
    fallbackAddresses: MutableSet<String>,
) {
    if (threadId > 0L) {
        threadIds += threadId
    } else {
        val normalized = address.trim().lowercase()
        if (normalized.isNotEmpty()) {
            fallbackAddresses += normalized
        }
    }
}

/**
 * Observes [StarredMessageThreadIndex] without coupling to full hidden-message inventory loading.
 * When no messages are starred, immediately emits [StarredMessageThreadIndex.Empty] without
 * observing `message_meta` invalidations.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeStarredMessageThreadIndex(
    database: PrivateSmsDatabase,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<StarredMessageThreadIndex> =
    database
        .starredMessageDao()
        .observeStarredMessageIds()
        .map { it.toSet() }
        .distinctUntilChanged()
        .flatMapLatest { starredIds ->
            if (starredIds.isEmpty()) {
                flowOf(StarredMessageThreadIndex.Empty)
            } else {
                database.invalidationTracker
                    .createFlow(MESSAGE_META_TABLE, emitInitialState = true)
                    .conflate()
                    .map {
                        loadStarredMessageThreadIndexDirect(
                            database = database,
                            starredMessageIds = starredIds,
                            ioDispatcher = ioDispatcher,
                        )
                    }.distinctUntilChanged()
            }
        }.distinctUntilChanged()
        .flowOn(ioDispatcher)
