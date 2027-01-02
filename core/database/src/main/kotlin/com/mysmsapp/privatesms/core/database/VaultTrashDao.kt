package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Dao
@Suppress("TooManyFunctions", "LargeClass")
interface VaultTrashDao : VaultedThreadLookupDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessageMeta(entity: MessageMetaEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessageMetas(entities: List<MessageMetaEntity>): List<Long>

    @Update
    suspend fun updateMessageMeta(entity: MessageMetaEntity)

    @Update
    suspend fun updateMessageMetas(entities: List<MessageMetaEntity>)

    @Query("SELECT * FROM message_meta WHERE message_meta_id = :messageMetaId LIMIT 1")
    suspend fun getMessageMetaById(messageMetaId: Long): MessageMetaEntity?

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND is_outbound IS NULL
          AND protocol = :protocol
          AND provider_message_id IS NOT NULL
        ORDER BY timestamp_millis DESC
        LIMIT :limit
        """,
    )
    suspend fun getProviderBackedMissingDirection(
        protocol: MessageProtocol,
        limit: Int = 500,
    ): List<MessageMetaEntity>

    @Query("SELECT * FROM message_meta WHERE message_meta_id IN (:ids)")
    suspend fun getMessageMetasByIdsChunk(ids: List<Long>): List<MessageMetaEntity>

    suspend fun getMessageMetasByIds(ids: List<Long>): List<MessageMetaEntity> = chunkedIdQuery(ids) { getMessageMetasByIdsChunk(it) }

    @Query(
        """
        SELECT * FROM message_meta
        WHERE protocol = :protocol AND provider_message_id = :providerMessageId
        LIMIT 1
        """,
    )
    suspend fun findByProviderMessage(
        protocol: MessageProtocol,
        providerMessageId: Long,
    ): MessageMetaEntity?

    @Query(
        """
        SELECT * FROM message_meta
        WHERE protocol = :protocol
          AND provider_message_id IN (:providerMessageIds)
        """,
    )
    suspend fun findByProviderMessagesChunk(
        protocol: MessageProtocol,
        providerMessageIds: List<Long>,
    ): List<MessageMetaEntity>

    suspend fun findByProviderMessages(
        protocol: MessageProtocol,
        providerMessageIds: List<Long>,
    ): List<MessageMetaEntity> =
        chunkedIdQuery(providerMessageIds) { chunk ->
            findByProviderMessagesChunk(protocol, chunk)
        }

    @Query(
        """
        SELECT DISTINCT provider_message_id FROM message_meta
        WHERE protocol = :protocol
          AND provider_message_id IN (:providerMessageIds)
        """,
    )
    suspend fun findExistingProviderMessageIdsChunk(
        protocol: MessageProtocol,
        providerMessageIds: List<Long>,
    ): List<Long>

    suspend fun findExistingProviderMessageIds(
        protocol: MessageProtocol,
        providerMessageIds: List<Long>,
    ): List<Long> =
        chunkedIdQuery(providerMessageIds) { chunk ->
            findExistingProviderMessageIdsChunk(protocol, chunk)
        }

    @Query("SELECT * FROM message_meta WHERE storage_state = :state ORDER BY timestamp_millis DESC")
    suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity>

    @Query("SELECT * FROM message_meta WHERE storage_state = :state ORDER BY timestamp_millis ASC, message_meta_id ASC")
    suspend fun getMessagesByStateAsc(state: MessageStorageState): List<MessageMetaEntity>

    @Query("SELECT message_meta_id FROM message_meta WHERE storage_state = :state ORDER BY message_meta_id ASC")
    suspend fun getMessageIdsByState(state: MessageStorageState): List<Long>

    @Query(
        """
        SELECT message_meta_id, timestamp_millis FROM message_meta
        WHERE storage_state = :state
          AND thread_id IN (:threadIds)
        ORDER BY timestamp_millis ASC, message_meta_id ASC
        """,
    )
    suspend fun getMessageIdTimestampsByStateAndThreadIdsChunk(
        state: MessageStorageState,
        threadIds: List<Long>,
    ): List<MessageIdTimestampProjection>

    suspend fun getMessageIdTimestampsByStateAndThreadIds(
        state: MessageStorageState,
        threadIds: List<Long>,
    ): List<MessageIdTimestampProjection> =
        chunkedIdQuery(threadIds) { chunk ->
            getMessageIdTimestampsByStateAndThreadIdsChunk(state, chunk)
        }

    @Query(
        """
        SELECT message_meta_id, protocol, provider_message_id
        FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND provider_message_id IS NOT NULL
          AND message_meta_id > :afterMessageMetaId
        ORDER BY message_meta_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getProviderBackedSyncKeysPage(
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PROJECTION_PAGE_SIZE,
    ): List<ProviderBackedSyncKeyProjection>

    @Query(
        """
        SELECT message_meta_id, thread_id, protocol, address, display_title
        FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND message_meta_id > :afterMessageMetaId
        ORDER BY message_meta_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getProviderBackedDisplayTitlesPage(
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PROJECTION_PAGE_SIZE,
    ): List<ProviderBackedDisplayTitleProjection>

    @Query("SELECT * FROM message_meta WHERE storage_state = :state ORDER BY timestamp_millis DESC")
    fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>>

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'TRASH_OWNED'
          AND (origin_before_trash IS NULL OR origin_before_trash != 'VAULT_OWNED')
        ORDER BY timestamp_millis DESC
        """,
    )
    fun observeNonVaultTrashedMessages(): Flow<List<MessageMetaEntity>>

    @Query(
        """
        SELECT message_meta_id FROM message_meta
        WHERE storage_state = 'TRASH_OWNED'
          AND (origin_before_trash IS NULL OR origin_before_trash != 'VAULT_OWNED')
        """,
    )
    suspend fun getNonVaultTrashedMessageIds(): List<Long>

    @Query(
        """
        SELECT display_title, protocol, effective_trash_timestamp FROM (
            SELECT display_title, protocol, trashed_at_millis AS effective_trash_timestamp
            FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND trashed_at_millis IS NOT NULL
              AND (origin_before_trash IS NULL OR origin_before_trash != 'VAULT_OWNED')
            ORDER BY trashed_at_millis DESC
            LIMIT 1
        )
        UNION ALL
        SELECT display_title, protocol, effective_trash_timestamp FROM (
            SELECT display_title, protocol, timestamp_millis AS effective_trash_timestamp
            FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND trashed_at_millis IS NULL
              AND (origin_before_trash IS NULL OR origin_before_trash != 'VAULT_OWNED')
            ORDER BY timestamp_millis DESC
            LIMIT 1
        )
        """,
    )
    fun observeLatestNonVaultTrashLeadCandidates(): Flow<List<TrashLeadCandidateProjection>>

    fun observeLatestNonVaultTrashLead(): Flow<TrashLeadItemProjection?> =
        observeLatestNonVaultTrashLeadCandidates()
            .map { candidates ->
                candidates.maxByOrNull { it.effectiveTrashTimestamp }?.toTrashLeadItem()
            }.distinctUntilChanged()

    @Query(
        """
        SELECT display_title, protocol, effective_trash_timestamp FROM (
            SELECT display_title, protocol, trashed_at_millis AS effective_trash_timestamp
            FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND trashed_at_millis IS NOT NULL
            ORDER BY trashed_at_millis DESC
            LIMIT 1
        )
        UNION ALL
        SELECT display_title, protocol, effective_trash_timestamp FROM (
            SELECT display_title, protocol, timestamp_millis AS effective_trash_timestamp
            FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND trashed_at_millis IS NULL
            ORDER BY timestamp_millis DESC
            LIMIT 1
        )
        """,
    )
    fun observeLatestTrashLeadCandidates(): Flow<List<TrashLeadCandidateProjection>>

    fun observeLatestTrashLead(): Flow<TrashLeadItemProjection?> =
        observeLatestTrashLeadCandidates()
            .map { candidates ->
                candidates.maxByOrNull { it.effectiveTrashTimestamp }?.toTrashLeadItem()
            }.distinctUntilChanged()

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'VAULT_OWNED'
            LIMIT 1
        ) OR EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND origin_before_trash = 'VAULT_OWNED'
            LIMIT 1
        )
        """,
    )
    suspend fun hasProtectedVaultItems(): Boolean

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN storage_state = 'VAULT_OWNED' THEN 1 ELSE 0 END), 0) AS vault_count,
            COALESCE(SUM(CASE WHEN storage_state = 'TRASH_OWNED' THEN 1 ELSE 0 END), 0) AS trash_count,
            COALESCE(
                SUM(CASE WHEN storage_state = 'TRASH_OWNED' AND origin_before_trash = 'VAULT_OWNED' THEN 1 ELSE 0 END),
                0
            ) AS vault_originated_trash_count
        FROM message_meta
        WHERE storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
        """,
    )
    suspend fun getHiddenMessageSummaryCounts(): HiddenMessageSummaryCounts

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN storage_state = 'VAULT_OWNED' THEN 1 ELSE 0 END), 0) AS vault_count,
            COALESCE(SUM(CASE WHEN storage_state = 'TRASH_OWNED' THEN 1 ELSE 0 END), 0) AS trash_count,
            COALESCE(
                SUM(CASE WHEN storage_state = 'TRASH_OWNED' AND origin_before_trash = 'VAULT_OWNED' THEN 1 ELSE 0 END),
                0
            ) AS vault_originated_trash_count
        FROM message_meta
        WHERE storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
        """,
    )
    fun observeHiddenMessageSummaryCounts(): Flow<HiddenMessageSummaryCounts>

    @Query(
        """
        SELECT
            COUNT(DISTINCT CASE WHEN storage_state = 'VAULT_OWNED' THEN thread_id END) AS vault_conversation_count,
            COALESCE(SUM(CASE WHEN storage_state = 'VAULT_OWNED' THEN 1 ELSE 0 END), 0) AS vault_message_count,
            COALESCE(SUM(CASE WHEN storage_state = 'VAULT_OWNED' THEN mms_photo_count ELSE 0 END), 0) AS vault_mms_photo_count,
            COALESCE(SUM(CASE WHEN storage_state = 'TRASH_OWNED' THEN 1 ELSE 0 END), 0) AS recycle_bin_message_count,
            COALESCE(
                SUM(CASE WHEN storage_state = 'TRASH_OWNED' AND protocol = 'MMS' THEN 1 ELSE 0 END),
                0
            ) AS recycle_bin_mms_count,
            COALESCE(
                SUM(CASE WHEN storage_state = 'TRASH_OWNED' AND origin_before_trash = 'VAULT_OWNED' THEN 1 ELSE 0 END),
                0
            ) AS vault_originated_trash_count,
            COALESCE(
                SUM(
                    CASE
                        WHEN storage_state = 'TRASH_OWNED'
                             AND origin_before_trash = 'VAULT_OWNED'
                             AND protocol = 'MMS'
                        THEN 1
                        ELSE 0
                    END
                ),
                0
            ) AS vault_originated_trash_mms_count
        FROM message_meta
        WHERE storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
        """,
    )
    fun observeVaultTrashInventoryMetrics(): Flow<VaultTrashInventoryMetrics>

    @Query("SELECT DISTINCT address FROM message_meta WHERE storage_state = 'VAULT_OWNED'")
    suspend fun getDistinctVaultedAddresses(): List<String>

    @Query("SELECT DISTINCT thread_id FROM message_meta WHERE storage_state = 'VAULT_OWNED'")
    suspend fun getDistinctVaultOwnedThreadIds(): List<Long>

    @Query(
        """
        SELECT DISTINCT thread_id, address
        FROM message_meta
        WHERE storage_state = 'TRASH_OWNED'
        """,
    )
    suspend fun getDistinctTrashedThreadAddresses(): List<TrashedThreadAddressProjection>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND thread_id = :threadId
            LIMIT 1
        )
        """,
    )
    suspend fun existsTrashedThreadById(threadId: Long): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND normalized_address = :normalizedAddress
            LIMIT 1
        )
        """,
    )
    suspend fun existsTrashedByNormalizedAddress(normalizedAddress: String): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND normalized_address IN (:normalizedAddresses)
            LIMIT 1
        )
        """,
    )
    suspend fun existsTrashedByNormalizedAddressesChunk(normalizedAddresses: List<String>): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND thread_id = :threadId
            UNION ALL
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND normalized_address = :normalizedAddress
        )
        """,
    )
    suspend fun existsTrashedByThreadIdOrNormalizedAddress(
        threadId: Long,
        normalizedAddress: String,
    ): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND thread_id = :threadId
            UNION ALL
            SELECT 1 FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
              AND normalized_address IN (:normalizedAddresses)
        )
        """,
    )
    suspend fun existsTrashedByThreadIdOrNormalizedAddressesChunk(
        threadId: Long,
        normalizedAddresses: List<String>,
    ): Boolean

    @Suppress("ReturnCount")
    suspend fun isThreadOrNormalizedAddressesTrashed(
        threadId: Long?,
        normalizedAddresses: Collection<String>,
    ): Boolean {
        val validThreadId = threadId?.takeIf { it > 0L }
        val distinctAddresses =
            normalizedAddresses
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        if (validThreadId == null && distinctAddresses.isEmpty()) return false
        if (distinctAddresses.isEmpty()) return existsTrashedThreadById(validThreadId!!)
        if (distinctAddresses.size == 1) {
            return if (validThreadId != null) {
                existsTrashedByThreadIdOrNormalizedAddress(validThreadId, distinctAddresses[0])
            } else {
                existsTrashedByNormalizedAddress(distinctAddresses[0])
            }
        }
        if (distinctAddresses.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return if (validThreadId != null) {
                existsTrashedByThreadIdOrNormalizedAddressesChunk(validThreadId, distinctAddresses)
            } else {
                existsTrashedByNormalizedAddressesChunk(distinctAddresses)
            }
        }
        if (validThreadId != null && existsTrashedThreadById(validThreadId)) {
            return true
        }
        return distinctAddresses.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).any { chunk ->
            existsTrashedByNormalizedAddressesChunk(chunk)
        }
    }

    @Query(
        """
        SELECT DISTINCT thread_id FROM message_meta
        WHERE thread_id IN (:threadIds)
          AND storage_state = :state
        """,
    )
    suspend fun findThreadIdsWithMessageStateChunk(
        threadIds: List<Long>,
        state: MessageStorageState,
    ): List<Long>

    suspend fun findThreadIdsWithMessageState(
        threadIds: Collection<Long>,
        state: MessageStorageState,
    ): Set<Long> {
        if (threadIds.isEmpty()) return emptySet()
        val distinctIds = threadIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return findThreadIdsWithMessageStateChunk(distinctIds, state).toSet()
        }
        val matched = LinkedHashSet<Long>()
        for (chunk in distinctIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            matched.addAll(findThreadIdsWithMessageStateChunk(chunk, state))
        }
        return matched
    }

    @Query(
        """
        SELECT
            message_meta_id,
            thread_id,
            protocol,
            storage_state,
            origin_before_trash,
            timestamp_millis,
            display_title,
            attachment_count,
            mms_photo_count,
            trashed_at_millis
        FROM (
            SELECT
                message_meta_id,
                thread_id,
                protocol,
                storage_state,
                origin_before_trash,
                timestamp_millis,
                display_title,
                attachment_count,
                mms_photo_count,
                trashed_at_millis
            FROM message_meta
            WHERE storage_state = 'VAULT_OWNED'
            ORDER BY timestamp_millis DESC
        )
        UNION ALL
        SELECT
            message_meta_id,
            thread_id,
            protocol,
            storage_state,
            origin_before_trash,
            timestamp_millis,
            display_title,
            attachment_count,
            mms_photo_count,
            trashed_at_millis
        FROM (
            SELECT
                message_meta_id,
                thread_id,
                protocol,
                storage_state,
                origin_before_trash,
                timestamp_millis,
                display_title,
                attachment_count,
                mms_photo_count,
                trashed_at_millis
            FROM message_meta
            WHERE storage_state = 'TRASH_OWNED'
            ORDER BY timestamp_millis DESC
        )
        """,
    )
    fun observeAllHiddenMessageInventoryProjections(): Flow<List<HiddenMessageInventoryProjection>>

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'VAULT_OWNED'
          AND message_meta_id > :afterMessageMetaId
        UNION ALL
        SELECT * FROM message_meta
        WHERE storage_state = 'TRASH_OWNED'
          AND message_meta_id > :afterMessageMetaId
        ORDER BY message_meta_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getHiddenMessageMetasPage(
        afterMessageMetaId: Long,
        limit: Int,
    ): List<MessageMetaEntity>

    @Query(
        """
        SELECT COUNT(*) FROM message_meta m
        INNER JOIN archived_sms_envelope e ON e.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'SMS'
          AND (:startEpochMs IS NULL OR m.timestamp_millis >= :startEpochMs)
          AND (:endEpochMs IS NULL OR m.timestamp_millis <= :endEpochMs)
        """,
    )
    suspend fun countHiddenSmsMessages(
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): Int

    @Query(
        """
        SELECT COUNT(*) FROM message_meta m
        INNER JOIN archived_mms_pdu p ON p.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'MMS'
          AND (
              :startEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) >= :startEpochMs
          )
          AND (
              :endEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) <= :endEpochMs
          )
        """,
    )
    suspend fun countHiddenMmsMessages(
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): Int

    @Query(
        """
        SELECT COUNT(*) FROM message_meta m
        INNER JOIN archived_sms_envelope e ON e.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'SMS'
          AND (m.thread_id IN (:threadIds) OR e.original_thread_id IN (:threadIds))
          AND (:startEpochMs IS NULL OR m.timestamp_millis >= :startEpochMs)
          AND (:endEpochMs IS NULL OR m.timestamp_millis <= :endEpochMs)
        """,
    )
    suspend fun countHiddenSmsMessagesForThreadsChunk(
        threadIds: List<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): Int

    @Query(
        """
        SELECT m.message_meta_id FROM message_meta m
        INNER JOIN archived_sms_envelope e ON e.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'SMS'
          AND (m.thread_id IN (:threadIds) OR e.original_thread_id IN (:threadIds))
          AND (:startEpochMs IS NULL OR m.timestamp_millis >= :startEpochMs)
          AND (:endEpochMs IS NULL OR m.timestamp_millis <= :endEpochMs)
        """,
    )
    suspend fun getHiddenSmsMessageMetaIdsForThreadsChunk(
        threadIds: List<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<Long>

    suspend fun countHiddenSmsMessagesForThreads(
        threadIds: Collection<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): Int {
        val distinctIds = threadIds.distinct()
        if (distinctIds.isEmpty()) return 0
        if (distinctIds.size <= DUAL_IN_CLAUSE_CHUNK_SIZE) {
            return countHiddenSmsMessagesForThreadsChunk(distinctIds, startEpochMs, endEpochMs)
        }
        val matchedIds = HashSet<Long>()
        for (chunk in distinctIds.chunked(DUAL_IN_CLAUSE_CHUNK_SIZE)) {
            matchedIds.addAll(getHiddenSmsMessageMetaIdsForThreadsChunk(chunk, startEpochMs, endEpochMs))
        }
        return matchedIds.size
    }

    @Query(
        """
        SELECT COUNT(*) FROM message_meta m
        INNER JOIN archived_mms_pdu p ON p.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'MMS'
          AND (m.thread_id IN (:threadIds) OR p.original_thread_id IN (:threadIds))
          AND (
              :startEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) >= :startEpochMs
          )
          AND (
              :endEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) <= :endEpochMs
          )
        """,
    )
    suspend fun countHiddenMmsMessagesForThreadsChunk(
        threadIds: List<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): Int

    @Query(
        """
        SELECT m.message_meta_id FROM message_meta m
        INNER JOIN archived_mms_pdu p ON p.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'MMS'
          AND (m.thread_id IN (:threadIds) OR p.original_thread_id IN (:threadIds))
          AND (
              :startEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) >= :startEpochMs
          )
          AND (
              :endEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) <= :endEpochMs
          )
        """,
    )
    suspend fun getHiddenMmsMessageMetaIdsForThreadsChunk(
        threadIds: List<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<Long>

    suspend fun countHiddenMmsMessagesForThreads(
        threadIds: Collection<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): Int {
        val distinctIds = threadIds.distinct()
        if (distinctIds.isEmpty()) return 0
        if (distinctIds.size <= DUAL_IN_CLAUSE_CHUNK_SIZE) {
            return countHiddenMmsMessagesForThreadsChunk(distinctIds, startEpochMs, endEpochMs)
        }
        val matchedIds = HashSet<Long>()
        for (chunk in distinctIds.chunked(DUAL_IN_CLAUSE_CHUNK_SIZE)) {
            matchedIds.addAll(getHiddenMmsMessageMetaIdsForThreadsChunk(chunk, startEpochMs, endEpochMs))
        }
        return matchedIds.size
    }

    @Query(
        """
        SELECT m.* FROM message_meta m
        INNER JOIN archived_sms_envelope e ON e.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'SMS'
          AND (:startEpochMs IS NULL OR m.timestamp_millis >= :startEpochMs)
          AND (:endEpochMs IS NULL OR m.timestamp_millis <= :endEpochMs)
          AND m.message_meta_id > :afterMessageMetaId
        ORDER BY m.message_meta_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getHiddenSmsMessageMetasFilteredPage(
        afterMessageMetaId: Long,
        limit: Int,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<MessageMetaEntity>

    @Query(
        """
        SELECT m.* FROM message_meta m
        INNER JOIN archived_sms_envelope e ON e.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'SMS'
          AND (m.thread_id IN (:threadIds) OR e.original_thread_id IN (:threadIds))
          AND (:startEpochMs IS NULL OR m.timestamp_millis >= :startEpochMs)
          AND (:endEpochMs IS NULL OR m.timestamp_millis <= :endEpochMs)
        ORDER BY m.message_meta_id ASC
        """,
    )
    suspend fun getHiddenSmsMessageMetasForThreadsChunk(
        threadIds: List<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<MessageMetaEntity>

    suspend fun getHiddenSmsMessageMetasForThreads(
        threadIds: Collection<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<MessageMetaEntity> {
        val distinctIds = threadIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= DUAL_IN_CLAUSE_CHUNK_SIZE) {
            return getHiddenSmsMessageMetasForThreadsChunk(distinctIds, startEpochMs, endEpochMs)
        }
        val byId = LinkedHashMap<Long, MessageMetaEntity>()
        for (chunk in distinctIds.chunked(DUAL_IN_CLAUSE_CHUNK_SIZE)) {
            for (meta in getHiddenSmsMessageMetasForThreadsChunk(chunk, startEpochMs, endEpochMs)) {
                byId[meta.messageMetaId] = meta
            }
        }
        return byId.values.sortedBy { it.messageMetaId }
    }

    @Query(
        """
        SELECT m.* FROM message_meta m
        INNER JOIN archived_mms_pdu p ON p.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'MMS'
          AND (
              :startEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) >= :startEpochMs
          )
          AND (
              :endEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) <= :endEpochMs
          )
          AND m.message_meta_id > :afterMessageMetaId
        ORDER BY m.message_meta_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getHiddenMmsMessageMetasFilteredPage(
        afterMessageMetaId: Long,
        limit: Int,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<MessageMetaEntity>

    @Query(
        """
        SELECT m.* FROM message_meta m
        INNER JOIN archived_mms_pdu p ON p.message_meta_id = m.message_meta_id
        WHERE m.storage_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND +m.protocol = 'MMS'
          AND (m.thread_id IN (:threadIds) OR p.original_thread_id IN (:threadIds))
          AND (
              :startEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) >= :startEpochMs
          )
          AND (
              :endEpochMs IS NULL
              OR (CASE WHEN m.timestamp_millis > 0 THEN m.timestamp_millis ELSE p.date_seconds * 1000 END) <= :endEpochMs
          )
        ORDER BY m.message_meta_id ASC
        """,
    )
    suspend fun getHiddenMmsMessageMetasForThreadsChunk(
        threadIds: List<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<MessageMetaEntity>

    suspend fun getHiddenMmsMessageMetasForThreads(
        threadIds: Collection<Long>,
        startEpochMs: Long? = null,
        endEpochMs: Long? = null,
    ): List<MessageMetaEntity> {
        val distinctIds = threadIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= DUAL_IN_CLAUSE_CHUNK_SIZE) {
            return getHiddenMmsMessageMetasForThreadsChunk(distinctIds, startEpochMs, endEpochMs)
        }
        val byId = LinkedHashMap<Long, MessageMetaEntity>()
        for (chunk in distinctIds.chunked(DUAL_IN_CLAUSE_CHUNK_SIZE)) {
            for (meta in getHiddenMmsMessageMetasForThreadsChunk(chunk, startEpochMs, endEpochMs)) {
                byId[meta.messageMetaId] = meta
            }
        }
        return byId.values.sortedBy { it.messageMetaId }
    }

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'TRASH_OWNED'
          AND (origin_before_trash IS NULL OR origin_before_trash != 'VAULT_OWNED')
          AND message_meta_id > :afterMessageMetaId
        ORDER BY message_meta_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getNonVaultTrashedMessageMetasPage(
        afterMessageMetaId: Long,
        limit: Int,
    ): List<MessageMetaEntity>

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'TRASH_OWNED'
          AND purge_eligible_at_millis IS NOT NULL
          AND purge_eligible_at_millis <= :cutoffMillis
        """,
    )
    suspend fun getExpiredTrashMessages(cutoffMillis: Long): List<MessageMetaEntity>

    @Query("DELETE FROM message_meta WHERE message_meta_id = :messageMetaId")
    suspend fun deleteMessageMetaById(messageMetaId: Long)

    @Query("DELETE FROM message_meta WHERE message_meta_id IN (:ids)")
    suspend fun deleteMessageMetasByIds(ids: List<Long>)

    @Transaction
    suspend fun deleteMessageMetasAndFtsByIds(ids: List<Long>) {
        if (ids.isEmpty()) return
        for (chunk in ids.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteMessageMetasByIds(chunk)
            deleteFtsEntriesByIds(chunk)
        }
    }

    // --- Archived SMS Envelope ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArchivedSms(entity: ArchivedSmsEnvelopeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArchivedSmsBatch(entities: List<ArchivedSmsEnvelopeEntity>)

    @Query("SELECT * FROM archived_sms_envelope WHERE message_meta_id = :messageMetaId LIMIT 1")
    suspend fun getArchivedSms(messageMetaId: Long): ArchivedSmsEnvelopeEntity?

    @Query(OBSERVE_ARCHIVED_SMS_FOR_VAULT_THREAD_SQL)
    fun observeArchivedSmsForVaultThread(
        threadId: Long,
        normalizedAddress: String,
    ): Flow<List<ArchivedSmsEnvelopeEntity>>

    @Query(
        """
        UPDATE archived_sms_envelope
        SET sms_type = :smsType,
            date_sent_millis = CASE WHEN :dateSentMillis >= 0 THEN :dateSentMillis ELSE date_sent_millis END,
            error_code = :errorCode
        WHERE message_meta_id = :messageMetaId
        """,
    )
    suspend fun updateArchivedSmsSendStateRow(
        messageMetaId: Long,
        smsType: Int,
        dateSentMillis: Long,
        errorCode: Int,
    ): Int

    @Query(
        """
        UPDATE archived_sms_envelope
        SET status = :deliveryStatus
        WHERE message_meta_id = :messageMetaId
        """,
    )
    suspend fun updateArchivedSmsDeliveryStatusRow(
        messageMetaId: Long,
        deliveryStatus: Int,
    ): Int

    @Query(
        """
        UPDATE archived_sms_envelope
        SET sms_type = :smsType,
            date_millis = :timestampMillis,
            date_sent_millis = 0,
            status = :deliveryStatus,
            sub_id = :subId,
            error_code = 0,
            body = COALESCE(:bodyOverride, body)
        WHERE message_meta_id = :messageMetaId
          AND sms_type = 5
        """,
    )
    @Suppress("LongParameterList")
    suspend fun resetArchivedSmsForRetryRow(
        messageMetaId: Long,
        smsType: Int,
        timestampMillis: Long,
        deliveryStatus: Int,
        subId: Int,
        bodyOverride: String? = null,
    ): Int

    @Query(
        """
        UPDATE message_meta
        SET updated_at_millis = :updatedAtMillis
        WHERE message_meta_id = :messageMetaId
        """,
    )
    suspend fun touchMessageMetaUpdatedAt(
        messageMetaId: Long,
        updatedAtMillis: Long,
    ): Int

    @Query(
        """
        UPDATE message_meta
        SET timestamp_millis = :timestampMillis,
            updated_at_millis = :timestampMillis,
            subscription_id = :subscriptionId,
            sim_slot = :simSlot,
            preview_summary = COALESCE(:previewSummaryOverride, preview_summary)
        WHERE message_meta_id = :messageMetaId
          AND storage_state = 'VAULT_OWNED'
        """,
    )
    suspend fun updateVaultOutboundMetaForRetry(
        messageMetaId: Long,
        timestampMillis: Long,
        subscriptionId: Int?,
        simSlot: Int?,
        previewSummaryOverride: String? = null,
    ): Int

    @Transaction
    suspend fun insertVaultOutboundSmsAtomic(
        meta: MessageMetaEntity,
        smsEnvelope: ArchivedSmsEnvelopeEntity,
        vaultedThread: VaultedThreadEntity? = null,
    ): Long {
        val insertedMetaId =
            insertMessageMeta(
                meta.copy(
                    messageMetaId = 0L,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    isOutbound = true,
                ),
            )
        upsertArchivedSms(smsEnvelope.copy(messageMetaId = insertedMetaId))
        if (vaultedThread != null && vaultedThread.threadId > 0L) {
            val existingRule = getVaultedThread(vaultedThread.threadId)
            if (existingRule == null || existingRule.normalizedAddressKey.isBlank()) {
                upsertVaultedThread(vaultedThread)
            }
        }
        deleteFtsEntry(insertedMetaId)
        return insertedMetaId
    }

    @Transaction
    suspend fun updateVaultOutboundSmsSendState(
        messageMetaId: Long,
        smsType: Int,
        dateSentMillis: Long? = null,
        errorCode: Int = 0,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val updatedRows =
            updateArchivedSmsSendStateRow(
                messageMetaId = messageMetaId,
                smsType = smsType,
                dateSentMillis = dateSentMillis ?: -1L,
                errorCode = errorCode,
            )
        if (updatedRows > 0) {
            touchMessageMetaUpdatedAt(messageMetaId, updatedAtMillis)
            return true
        }
        return false
    }

    @Transaction
    suspend fun updateVaultOutboundSmsDeliveryStatus(
        messageMetaId: Long,
        deliveryStatus: Int,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val updatedRows =
            updateArchivedSmsDeliveryStatusRow(
                messageMetaId = messageMetaId,
                deliveryStatus = deliveryStatus,
            )
        if (updatedRows > 0) {
            touchMessageMetaUpdatedAt(messageMetaId, updatedAtMillis)
            return true
        }
        return false
    }

    @Suppress("LongParameterList")
    @Transaction
    suspend fun resetVaultOutboundSmsForRetry(
        messageMetaId: Long,
        smsType: Int,
        subId: Int,
        simSlot: Int?,
        timestampMillis: Long,
        deliveryStatus: Int,
        bodyOverride: String? = null,
    ): Boolean {
        val updatedRows =
            resetArchivedSmsForRetryRow(
                messageMetaId = messageMetaId,
                smsType = smsType,
                timestampMillis = timestampMillis,
                deliveryStatus = deliveryStatus,
                subId = subId,
                bodyOverride = bodyOverride,
            )
        if (updatedRows > 0) {
            updateVaultOutboundMetaForRetry(
                messageMetaId = messageMetaId,
                timestampMillis = timestampMillis,
                subscriptionId = subId.takeIf { it >= 0 },
                simSlot = simSlot,
                previewSummaryOverride = bodyOverride?.take(120),
            )
            return true
        }
        return false
    }

    @Query("SELECT * FROM archived_sms_envelope WHERE message_meta_id IN (:messageMetaIds)")
    suspend fun getArchivedSmsByIdsChunk(messageMetaIds: List<Long>): List<ArchivedSmsEnvelopeEntity>

    suspend fun getArchivedSmsByIds(messageMetaIds: List<Long>): List<ArchivedSmsEnvelopeEntity> =
        chunkedIdQuery(messageMetaIds) { getArchivedSmsByIdsChunk(it) }

    @Query(
        """
        SELECT message_meta_id, address, subject, body
        FROM archived_sms_envelope
        WHERE message_meta_id IN (:messageMetaIds)
        """,
    )
    suspend fun getArchivedSmsSearchTextByIdsChunk(messageMetaIds: List<Long>): List<ArchivedSmsSearchTextProjection>

    suspend fun getArchivedSmsSearchTextByIds(messageMetaIds: List<Long>): List<ArchivedSmsSearchTextProjection> =
        chunkedIdQuery(messageMetaIds) { getArchivedSmsSearchTextByIdsChunk(it) }

    @Query(
        """
        SELECT message_meta_id
        FROM archived_sms_envelope
        WHERE message_meta_id IN (:messageMetaIds)
          AND (
              address LIKE :likePattern ESCAPE '\'
              OR (subject IS NOT NULL AND subject LIKE :likePattern ESCAPE '\')
              OR body LIKE :likePattern ESCAPE '\'
          )
        """,
    )
    suspend fun findArchivedSmsIdsMatchingLikeChunk(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long>

    suspend fun findArchivedSmsIdsMatchingLike(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long> =
        chunkedIdQuery(messageMetaIds) { chunk ->
            findArchivedSmsIdsMatchingLikeChunk(chunk, likePattern)
        }

    @Query("DELETE FROM archived_sms_envelope WHERE message_meta_id = :messageMetaId")
    suspend fun deleteArchivedSms(messageMetaId: Long)

    @Query("DELETE FROM archived_sms_envelope WHERE message_meta_id IN (:messageMetaIds)")
    suspend fun deleteArchivedSmsByIdsChunk(messageMetaIds: List<Long>)

    suspend fun deleteArchivedSmsByIds(messageMetaIds: List<Long>) {
        if (messageMetaIds.isEmpty()) return
        for (chunk in messageMetaIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteArchivedSmsByIdsChunk(chunk)
        }
    }

    // --- Archived MMS Envelope (pdu + addr + part) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArchivedMmsPdu(entity: ArchivedMmsPduEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArchivedMmsPdus(entities: List<ArchivedMmsPduEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArchivedMmsAddrs(entities: List<ArchivedMmsAddrEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArchivedMmsParts(entities: List<ArchivedMmsPartEntity>)

    @Query("SELECT * FROM archived_mms_pdu WHERE message_meta_id = :messageMetaId LIMIT 1")
    suspend fun getArchivedMmsPdu(messageMetaId: Long): ArchivedMmsPduEntity?

    @Query(OBSERVE_ARCHIVED_MMS_PDUS_FOR_VAULT_THREAD_SQL)
    fun observeArchivedMmsPdusForVaultThread(
        threadId: Long,
        normalizedAddress: String,
    ): Flow<List<ArchivedMmsPduEntity>>

    @Query(
        """
        UPDATE archived_mms_pdu
        SET msg_box = :msgBox,
            date_sent_seconds = CASE WHEN :dateSentSeconds >= 0 THEN :dateSentSeconds ELSE date_sent_seconds END,
            resp_st = CASE WHEN :responseStatus IS NOT NULL THEN :responseStatus ELSE resp_st END,
            m_id = CASE WHEN :serverMessageId IS NOT NULL THEN :serverMessageId ELSE m_id END
        WHERE message_meta_id = :messageMetaId
        """,
    )
    suspend fun updateArchivedMmsSendStateRow(
        messageMetaId: Long,
        msgBox: Int,
        dateSentSeconds: Long,
        responseStatus: Int?,
        serverMessageId: String?,
    ): Int

    @Query(
        """
        UPDATE archived_mms_pdu
        SET msg_box = 5
        WHERE message_meta_id = :messageMetaId
          AND msg_box = 4
        """,
    )
    suspend fun reconcileAbandonedArchivedMmsRow(messageMetaId: Long): Int

    @Suppress("LongParameterList")
    @Query(
        """
        UPDATE archived_mms_pdu
        SET msg_box = :msgBox,
            date_seconds = :dateSeconds,
            date_sent_seconds = 0,
            tr_id = :transactionId,
            m_size = :messageSize,
            sub_id = :subId,
            d_rpt = :deliveryReport,
            resp_st = NULL
        WHERE message_meta_id = :messageMetaId
          AND msg_box = 5
        """,
    )
    suspend fun resetArchivedMmsForRetryRow(
        messageMetaId: Long,
        msgBox: Int,
        dateSeconds: Long,
        transactionId: String,
        messageSize: Long,
        subId: Int,
        deliveryReport: Int?,
    ): Int

    @Transaction
    suspend fun insertVaultOutboundMmsAtomic(
        meta: MessageMetaEntity,
        pdu: ArchivedMmsPduEntity,
        addrs: List<ArchivedMmsAddrEntity>,
        parts: List<ArchivedMmsPartEntity>,
        vaultedThread: VaultedThreadEntity? = null,
    ): Long {
        val insertedMetaId =
            insertMessageMeta(
                meta.copy(
                    messageMetaId = 0L,
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    isOutbound = true,
                ),
            )
        upsertArchivedMmsPdu(pdu.copy(messageMetaId = insertedMetaId))
        if (addrs.isNotEmpty()) {
            insertArchivedMmsAddrs(
                addrs.map { addr ->
                    addr.copy(archivedAddrId = 0L, messageMetaId = insertedMetaId)
                },
            )
        }
        if (parts.isNotEmpty()) {
            insertArchivedMmsParts(
                parts.map { part ->
                    part.copy(archivedPartId = 0L, messageMetaId = insertedMetaId)
                },
            )
        }
        if (vaultedThread != null && vaultedThread.threadId > 0L) {
            val existingRule = getVaultedThread(vaultedThread.threadId)
            if (existingRule == null || existingRule.normalizedAddressKey.isBlank()) {
                upsertVaultedThread(vaultedThread)
            }
        }
        deleteFtsEntry(insertedMetaId)
        return insertedMetaId
    }

    @Suppress("LongParameterList")
    @Transaction
    suspend fun updateVaultOutboundMmsSendState(
        messageMetaId: Long,
        msgBox: Int,
        dateSentSeconds: Long? = null,
        responseStatus: Int? = null,
        serverMessageId: String? = null,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val updatedRows =
            updateArchivedMmsSendStateRow(
                messageMetaId = messageMetaId,
                msgBox = msgBox,
                dateSentSeconds = dateSentSeconds ?: -1L,
                responseStatus = responseStatus,
                serverMessageId = serverMessageId,
            )
        if (updatedRows > 0) {
            touchMessageMetaUpdatedAt(messageMetaId, updatedAtMillis)
            return true
        }
        return false
    }

    @Transaction
    suspend fun reconcileAbandonedVaultOutboundMms(
        messageMetaId: Long,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val updatedRows = reconcileAbandonedArchivedMmsRow(messageMetaId = messageMetaId)
        if (updatedRows > 0) {
            touchMessageMetaUpdatedAt(messageMetaId, updatedAtMillis)
            return true
        }
        return false
    }

    @Suppress("LongParameterList")
    @Transaction
    suspend fun resetVaultOutboundMmsForRetry(
        messageMetaId: Long,
        msgBox: Int,
        dateSeconds: Long,
        transactionId: String,
        messageSize: Long,
        subId: Int,
        simSlot: Int?,
        timestampMillis: Long,
        deliveryReport: Int?,
    ): Boolean {
        val updatedRows =
            resetArchivedMmsForRetryRow(
                messageMetaId = messageMetaId,
                msgBox = msgBox,
                dateSeconds = dateSeconds,
                transactionId = transactionId,
                messageSize = messageSize,
                subId = subId,
                deliveryReport = deliveryReport,
            )
        if (updatedRows > 0) {
            updateVaultOutboundMetaForRetry(
                messageMetaId = messageMetaId,
                timestampMillis = timestampMillis,
                subscriptionId = subId.takeIf { it >= 0 },
                simSlot = simSlot,
            )
            return true
        }
        return false
    }

    @Query("SELECT * FROM archived_mms_pdu WHERE message_meta_id IN (:messageMetaIds)")
    suspend fun getArchivedMmsPdusByIdsChunk(messageMetaIds: List<Long>): List<ArchivedMmsPduEntity>

    suspend fun getArchivedMmsPdusByIds(messageMetaIds: List<Long>): List<ArchivedMmsPduEntity> =
        chunkedIdQuery(messageMetaIds) { getArchivedMmsPdusByIdsChunk(it) }

    @Query(
        """
        SELECT message_meta_id, sub
        FROM archived_mms_pdu
        WHERE message_meta_id IN (:messageMetaIds)
          AND sub IS NOT NULL
          AND sub != ''
        """,
    )
    suspend fun getArchivedMmsSubjectsByIdsChunk(messageMetaIds: List<Long>): List<ArchivedMmsSubjectProjection>

    suspend fun getArchivedMmsSubjectsByIds(messageMetaIds: List<Long>): List<ArchivedMmsSubjectProjection> =
        chunkedIdQuery(messageMetaIds) { getArchivedMmsSubjectsByIdsChunk(it) }

    @Query(
        """
        SELECT message_meta_id
        FROM archived_mms_pdu
        WHERE message_meta_id IN (:messageMetaIds)
          AND sub IS NOT NULL
          AND sub != ''
          AND sub LIKE :likePattern ESCAPE '\'
        """,
    )
    suspend fun findArchivedMmsIdsMatchingSubjectLikeChunk(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long>

    suspend fun findArchivedMmsIdsMatchingSubjectLike(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long> =
        chunkedIdQuery(messageMetaIds) { chunk ->
            findArchivedMmsIdsMatchingSubjectLikeChunk(chunk, likePattern)
        }

    @Query(
        """
        SELECT * FROM archived_mms_addr
        WHERE message_meta_id = :messageMetaId
        ORDER BY seq_order ASC
        """,
    )
    suspend fun getArchivedMmsAddrs(messageMetaId: Long): List<ArchivedMmsAddrEntity>

    @Query(
        """
        SELECT * FROM archived_mms_addr
        WHERE message_meta_id IN (:messageMetaIds)
        ORDER BY message_meta_id ASC, seq_order ASC
        """,
    )
    suspend fun getArchivedMmsAddrsByIdsChunk(messageMetaIds: List<Long>): List<ArchivedMmsAddrEntity>

    suspend fun getArchivedMmsAddrsByIds(messageMetaIds: List<Long>): List<ArchivedMmsAddrEntity> =
        chunkedIdQuery(messageMetaIds) { getArchivedMmsAddrsByIdsChunk(it) }

    @Query(
        """
        SELECT * FROM archived_mms_part
        WHERE message_meta_id = :messageMetaId
        ORDER BY seq_order ASC
        """,
    )
    suspend fun getArchivedMmsParts(messageMetaId: Long): List<ArchivedMmsPartEntity>

    @Query(
        """
        SELECT * FROM archived_mms_part
        WHERE message_meta_id IN (:messageMetaIds)
        ORDER BY message_meta_id ASC, seq_order ASC
        """,
    )
    suspend fun getArchivedMmsPartsByIdsChunk(messageMetaIds: List<Long>): List<ArchivedMmsPartEntity>

    suspend fun getArchivedMmsPartsByIds(messageMetaIds: List<Long>): List<ArchivedMmsPartEntity> =
        chunkedIdQuery(messageMetaIds) { getArchivedMmsPartsByIdsChunk(it) }

    @Query(
        """
        SELECT message_meta_id, text_content
        FROM archived_mms_part
        WHERE message_meta_id IN (:messageMetaIds)
          AND LOWER(ct) = 'text/plain'
          AND text_content IS NOT NULL
          AND text_content != ''
        ORDER BY message_meta_id ASC, seq_order ASC
        """,
    )
    suspend fun getArchivedMmsTextPartsByIdsChunk(messageMetaIds: List<Long>): List<ArchivedMmsTextPartProjection>

    suspend fun getArchivedMmsTextPartsByIds(messageMetaIds: List<Long>): List<ArchivedMmsTextPartProjection> =
        chunkedIdQuery(messageMetaIds) { getArchivedMmsTextPartsByIdsChunk(it) }

    @Query(
        """
        SELECT DISTINCT message_meta_id
        FROM archived_mms_part
        WHERE message_meta_id IN (:messageMetaIds)
          AND LOWER(ct) = 'text/plain'
          AND text_content IS NOT NULL
          AND text_content != ''
          AND text_content LIKE :likePattern ESCAPE '\'
        """,
    )
    suspend fun findArchivedMmsIdsMatchingTextPartLikeChunk(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long>

    suspend fun findArchivedMmsIdsMatchingTextPartLike(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long> =
        chunkedIdQuery(messageMetaIds) { chunk ->
            findArchivedMmsIdsMatchingTextPartLikeChunk(chunk, likePattern)
        }

    @Query(
        """
        SELECT encrypted_file_relative_path FROM archived_mms_part
        WHERE message_meta_id IN (:messageMetaIds)
          AND encrypted_file_relative_path IS NOT NULL
        """,
    )
    suspend fun getEncryptedAttachmentPathsForMessagesChunk(messageMetaIds: List<Long>): List<String>

    suspend fun getEncryptedAttachmentPathsForMessages(messageMetaIds: List<Long>): List<String> =
        chunkedIdQuery(messageMetaIds) { getEncryptedAttachmentPathsForMessagesChunk(it) }

    @Query("DELETE FROM archived_mms_pdu WHERE message_meta_id = :messageMetaId")
    suspend fun deleteArchivedMmsCascade(messageMetaId: Long)

    @Query("DELETE FROM archived_mms_pdu WHERE message_meta_id IN (:messageMetaIds)")
    suspend fun deleteArchivedMmsCascadeByIdsChunk(messageMetaIds: List<Long>)

    suspend fun deleteArchivedMmsCascadeByIds(messageMetaIds: List<Long>) {
        if (messageMetaIds.isEmpty()) return
        for (chunk in messageMetaIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteArchivedMmsCascadeByIdsChunk(chunk)
        }
    }

    // --- Suppression Tombstones ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSuppressionTombstone(entity: SuppressionTombstoneEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSuppressionTombstones(entities: List<SuppressionTombstoneEntity>)

    @Query("SELECT * FROM suppression_tombstone WHERE message_meta_id = :messageMetaId LIMIT 1")
    suspend fun getTombstoneForMessage(messageMetaId: Long): SuppressionTombstoneEntity?

    @Query("SELECT * FROM suppression_tombstone WHERE message_meta_id IN (:messageMetaIds)")
    suspend fun getTombstonesByMessageMetaIdsChunk(messageMetaIds: List<Long>): List<SuppressionTombstoneEntity>

    suspend fun getTombstonesByMessageMetaIds(messageMetaIds: List<Long>): List<SuppressionTombstoneEntity> =
        chunkedIdQuery(messageMetaIds) { getTombstonesByMessageMetaIdsChunk(it) }

    @Query(
        """
        SELECT * FROM suppression_tombstone
        WHERE protocol = :protocol AND suppressed_provider_id = :providerId
        LIMIT 1
        """,
    )
    suspend fun findTombstoneByProviderId(
        protocol: MessageProtocol,
        providerId: Long,
    ): SuppressionTombstoneEntity?

    @Query(
        """
        SELECT * FROM suppression_tombstone
        WHERE protocol = :protocol
          AND suppressed_provider_id IN (:providerIds)
        """,
    )
    suspend fun findTombstonesByProviderIdsChunk(
        protocol: MessageProtocol,
        providerIds: List<Long>,
    ): List<SuppressionTombstoneEntity>

    suspend fun findTombstonesByProviderIds(
        protocol: MessageProtocol,
        providerIds: List<Long>,
    ): List<SuppressionTombstoneEntity> =
        chunkedIdQuery(providerIds) { chunk ->
            findTombstonesByProviderIdsChunk(protocol, chunk)
        }

    @Query(
        """
        SELECT * FROM suppression_tombstone
        WHERE suppressed_provider_uri = :uri
        LIMIT 1
        """,
    )
    suspend fun findTombstoneByUri(uri: String): SuppressionTombstoneEntity?

    @Query(
        """
        SELECT * FROM suppression_tombstone
        WHERE suppressed_provider_uri IN (:uris)
        """,
    )
    suspend fun findTombstonesByUrisChunk(uris: List<String>): List<SuppressionTombstoneEntity>

    suspend fun findTombstonesByUris(uris: List<String>): List<SuppressionTombstoneEntity> {
        if (uris.isEmpty()) return emptyList()
        val distinctUris = uris.distinct()
        if (distinctUris.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
            return findTombstonesByUrisChunk(distinctUris)
        }
        return distinctUris.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).flatMap { chunk ->
            findTombstonesByUrisChunk(chunk)
        }
    }

    @Query("SELECT * FROM suppression_tombstone")
    suspend fun getAllSuppressionTombstones(): List<SuppressionTombstoneEntity>

    @Query(
        """
        SELECT protocol, suppressed_provider_id
        FROM suppression_tombstone
        WHERE suppressed_provider_id > 0
        """,
    )
    suspend fun getSuppressionTombstoneProviderIds(): List<SuppressionTombstoneProviderIdProjection>

    @Query(
        """
        SELECT * FROM suppression_tombstone
        WHERE tombstone_id > :afterTombstoneId
        ORDER BY tombstone_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getSuppressionTombstonesPage(
        afterTombstoneId: Long,
        limit: Int,
    ): List<SuppressionTombstoneEntity>

    @Query("DELETE FROM suppression_tombstone WHERE message_meta_id = :messageMetaId")
    suspend fun deleteTombstoneForMessage(messageMetaId: Long)

    @Query("DELETE FROM suppression_tombstone WHERE message_meta_id IN (:messageMetaIds)")
    suspend fun deleteTombstonesByMessageMetaIdsChunk(messageMetaIds: List<Long>)

    suspend fun deleteTombstonesByMessageMetaIds(messageMetaIds: List<Long>) {
        if (messageMetaIds.isEmpty()) return
        for (chunk in messageMetaIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteTombstonesByMessageMetaIdsChunk(chunk)
        }
    }

    // --- Vaulted Thread Rules ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVaultedThreadRaw(entity: VaultedThreadEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVaultedThreadsRaw(entities: List<VaultedThreadEntity>)

    suspend fun upsertVaultedThread(entity: VaultedThreadEntity) {
        upsertVaultedThreadRaw(entity.withCanonicalNormalizedAddressKey())
    }

    suspend fun upsertVaultedThreads(entities: List<VaultedThreadEntity>) {
        if (entities.isEmpty()) return
        upsertVaultedThreadsRaw(entities.map { it.withCanonicalNormalizedAddressKey() })
    }

    @Query("SELECT * FROM vaulted_thread_rule WHERE thread_id = :threadId LIMIT 1")
    suspend fun getVaultedThread(threadId: Long): VaultedThreadEntity?

    @Query("SELECT * FROM vaulted_thread_rule ORDER BY thread_id ASC")
    fun observeAllVaultedThreads(): Flow<List<VaultedThreadEntity>>

    suspend fun isThreadOrNormalizedAddressVaulted(
        threadId: Long?,
        normalizedAddressKey: String?,
    ): Boolean {
        val validThreadId = threadId?.takeIf { it > 0L }
        val normalized = normalizedAddressKey?.trim().orEmpty()
        return when {
            validThreadId != null && normalized.isNotEmpty() ->
                existsVaultedThreadByIdOrNormalizedAddress(validThreadId, normalized)
            validThreadId != null -> existsVaultedThreadById(validThreadId)
            normalized.isNotEmpty() -> existsVaultedThreadByNormalizedAddress(normalized)
            else -> false
        }
    }

    @Query("DELETE FROM vaulted_thread_rule WHERE thread_id IN (:threadIds)")
    suspend fun deleteVaultedThreadsByIds(threadIds: List<Long>)

    @Query("DELETE FROM vaulted_thread_rule WHERE normalized_address_key = :normalizedAddressKey")
    suspend fun deleteVaultedThreadByNormalizedAddress(normalizedAddressKey: String)

    // --- FTS Search Index (strictly PROVIDER_BACKED) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFtsEntry(entry: MessageSearchFtsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFtsEntries(entries: List<MessageSearchFtsEntity>)

    @Query("DELETE FROM message_search_fts WHERE rowid = :messageMetaId")
    suspend fun deleteFtsEntry(messageMetaId: Long)

    @Query("DELETE FROM message_search_fts WHERE rowid IN (:messageMetaIds)")
    suspend fun deleteFtsEntriesByIds(messageMetaIds: List<Long>)

    @Query(
        """
        SELECT message_meta_id
        FROM message_meta
        WHERE message_meta_id IN (:messageMetaIds)
          AND storage_state = 'PROVIDER_BACKED'
        """,
    )
    suspend fun getProviderBackedIdsByIdsChunk(messageMetaIds: List<Long>): List<Long>

    suspend fun getProviderBackedIdsByIds(messageMetaIds: List<Long>): List<Long> =
        chunkedIdQuery(messageMetaIds) { getProviderBackedIdsByIdsChunk(it) }

    @Query(
        """
        UPDATE message_meta
        SET display_title = :displayTitle, updated_at_millis = :updatedAtMillis
        WHERE message_meta_id IN (:messageMetaIds)
          AND storage_state = 'PROVIDER_BACKED'
        """,
    )
    suspend fun updateProviderBackedDisplayTitlesChunk(
        messageMetaIds: List<Long>,
        displayTitle: String,
        updatedAtMillis: Long,
    ): Int

    suspend fun updateProviderBackedDisplayTitles(
        messageMetaIds: List<Long>,
        displayTitle: String,
        updatedAtMillis: Long,
    ): Int =
        chunkedIdUpdate(messageMetaIds) { chunk ->
            updateProviderBackedDisplayTitlesChunk(
                messageMetaIds = chunk,
                displayTitle = displayTitle,
                updatedAtMillis = updatedAtMillis,
            )
        }

    @Query(
        """
        SELECT provider_message_id
        FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND protocol = :protocol
          AND is_read = 0
          AND provider_message_id IS NOT NULL
        """,
    )
    suspend fun getProviderBackedUnreadProviderIds(protocol: MessageProtocol): List<Long>

    @Query(
        """
        UPDATE message_meta
        SET is_read = 1, updated_at_millis = :updatedAtMillis
        WHERE storage_state = 'PROVIDER_BACKED'
          AND is_read = 0
          AND thread_id IN (:threadIds)
        """,
    )
    suspend fun markProviderBackedThreadsAsReadChunk(
        threadIds: List<Long>,
        updatedAtMillis: Long,
    ): Int

    suspend fun markProviderBackedThreadsAsRead(
        threadIds: List<Long>,
        updatedAtMillis: Long,
    ): Int =
        chunkedIdUpdate(threadIds) { chunk ->
            markProviderBackedThreadsAsReadChunk(chunk, updatedAtMillis)
        }

    @Query(
        """
        UPDATE message_meta
        SET is_read = 1, updated_at_millis = :updatedAtMillis
        WHERE storage_state = 'PROVIDER_BACKED'
          AND is_read = 0
          AND address IN (:addresses)
        """,
    )
    suspend fun markProviderBackedAddressesAsReadChunk(
        addresses: List<String>,
        updatedAtMillis: Long,
    ): Int

    suspend fun markProviderBackedAddressesAsRead(
        addresses: List<String>,
        updatedAtMillis: Long,
    ): Int {
        if (addresses.isEmpty()) return 0
        val distinct = addresses.distinct()
        var total = 0
        for (chunk in distinct.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            total += markProviderBackedAddressesAsReadChunk(chunk, updatedAtMillis)
        }
        return total
    }

    @Query(
        """
        UPDATE message_meta
        SET is_read = :isRead, updated_at_millis = :updatedAtMillis
        WHERE storage_state = 'PROVIDER_BACKED'
          AND protocol = :protocol
          AND provider_message_id IN (:providerMessageIds)
          AND is_read != :isRead
        """,
    )
    suspend fun updateProviderBackedReadStateByProviderIdsChunk(
        protocol: MessageProtocol,
        providerMessageIds: List<Long>,
        isRead: Boolean,
        updatedAtMillis: Long,
    ): Int

    suspend fun updateProviderBackedReadStateByProviderIds(
        protocol: MessageProtocol,
        providerMessageIds: List<Long>,
        isRead: Boolean,
        updatedAtMillis: Long,
    ): Int =
        chunkedIdUpdate(providerMessageIds) { chunk ->
            updateProviderBackedReadStateByProviderIdsChunk(
                protocol = protocol,
                providerMessageIds = chunk,
                isRead = isRead,
                updatedAtMillis = updatedAtMillis,
            )
        }

    @Query("UPDATE message_search_fts SET display_title = :displayTitle WHERE rowid IN (:messageMetaIds)")
    suspend fun updateFtsDisplayTitlesChunk(
        messageMetaIds: List<Long>,
        displayTitle: String,
    )

    suspend fun updateFtsDisplayTitles(
        messageMetaIds: List<Long>,
        displayTitle: String,
    ) {
        if (messageMetaIds.isEmpty()) return
        for (chunk in messageMetaIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            updateFtsDisplayTitlesChunk(chunk, displayTitle)
        }
    }

    @Query("SELECT rowid AS message_meta_id, searchable_body FROM message_search_fts WHERE rowid IN (:messageMetaIds)")
    suspend fun getFtsSearchableBodiesByIdsChunk(messageMetaIds: List<Long>): List<FtsSearchableBodyProjection>

    suspend fun getFtsSearchableBodiesByIds(messageMetaIds: List<Long>): List<FtsSearchableBodyProjection> =
        chunkedIdQuery(messageMetaIds) { getFtsSearchableBodiesByIdsChunk(it) }

    @Query(SEARCH_PROVIDER_BACKED_MESSAGES_SQL)
    suspend fun searchProviderBackedMessages(ftsQuery: String): List<MessageMetaEntity>

    @Query(SEARCH_PROVIDER_BACKED_MESSAGES_ASC_SQL)
    suspend fun searchProviderBackedMessagesAsc(ftsQuery: String): List<MessageMetaEntity>

    // --- Atomic SQLCipher State Machine Transactions ---

    @Query("DELETE FROM pinned_messages WHERE message_id IN (:messageIds)")
    suspend fun deletePinnedMessagesByMessageIdsChunk(messageIds: List<String>)

    suspend fun deletePinnedMessagesByMessageIds(messageIds: List<String>) {
        if (messageIds.isEmpty()) return
        for (chunk in messageIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deletePinnedMessagesByMessageIdsChunk(chunk)
        }
    }

    @Query("DELETE FROM pinned_messages WHERE thread_id IN (:threadIds)")
    suspend fun deletePinnedMessagesByThreadIdsChunk(threadIds: List<Long>)

    suspend fun deletePinnedMessagesByThreadIds(threadIds: List<Long>) {
        if (threadIds.isEmpty()) return
        for (chunk in threadIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deletePinnedMessagesByThreadIdsChunk(chunk)
        }
    }

    @Transaction
    suspend fun commitHideSnapshotsBatchBeforeProviderDelete(
        smsItems: List<SmsHideSnapshotBatchItem>,
        mmsItems: List<MmsHideSnapshotBatchItem>,
    ) {
        if (smsItems.isEmpty() && mmsItems.isEmpty()) return
        val allMetas = ArrayList<MessageMetaEntity>(smsItems.size + mmsItems.size)
        val allMetaIds = ArrayList<Long>(smsItems.size + mmsItems.size)
        val allTombstones = ArrayList<SuppressionTombstoneEntity>(smsItems.size + mmsItems.size)
        val pinnedMessageIds = ArrayList<String>(smsItems.size + mmsItems.size)
        val vaultRulesByThreadId = LinkedHashMap<Long, VaultedThreadEntity>()

        for (item in smsItems) {
            allMetas += item.updatedMeta
            allMetaIds += item.updatedMeta.messageMetaId
            allTombstones += item.tombstone
            pinnedMessageIds += "sms:${item.tombstone.suppressedProviderId}"
            item.vaultThreadRule?.let { vaultRulesByThreadId[it.threadId] = it }
        }
        for (item in mmsItems) {
            allMetas += item.updatedMeta
            allMetaIds += item.updatedMeta.messageMetaId
            allTombstones += item.tombstone
            pinnedMessageIds += "mms:${item.tombstone.suppressedProviderId}"
            item.vaultThreadRule?.let { vaultRulesByThreadId[it.threadId] = it }
        }

        updateMessageMetas(allMetas)
        if (smsItems.isNotEmpty()) {
            upsertArchivedSmsBatch(smsItems.map { it.smsEnvelope })
        }
        if (mmsItems.isNotEmpty()) {
            deleteArchivedMmsCascadeByIds(mmsItems.map { it.updatedMeta.messageMetaId })
            upsertArchivedMmsPdus(mmsItems.map { it.pdu })
            val allAddrs = mmsItems.flatMap { it.addrs }
            if (allAddrs.isNotEmpty()) {
                insertArchivedMmsAddrs(allAddrs)
            }
            val allParts = mmsItems.flatMap { it.parts }
            if (allParts.isNotEmpty()) {
                insertArchivedMmsParts(allParts)
            }
        }
        upsertSuppressionTombstones(allTombstones)
        for (chunk in allMetaIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteFtsEntriesByIds(chunk)
        }
        deletePinnedMessagesByMessageIds(pinnedMessageIds)
        if (vaultRulesByThreadId.isNotEmpty()) {
            upsertVaultedThreads(vaultRulesByThreadId.values.toList())
            deletePinnedMessagesByThreadIds(vaultRulesByThreadId.keys.toList())
        }
    }

    @Transaction
    suspend fun rollbackBatchToProviderBackedAfterProviderDeleteFailure(
        items: List<RollbackProviderBackedBatchItem>,
        clearVaultedThreadIds: Collection<Long> = emptyList(),
        clearVaultedSenderAddresses: Collection<String> = emptyList(),
    ) {
        if (items.isEmpty()) return
        val metaIds = items.map { it.restoredMeta.messageMetaId }
        deleteArchivedSmsByIds(metaIds)
        deleteArchivedMmsCascadeByIds(metaIds)
        deleteTombstonesByMessageMetaIds(metaIds)
        updateMessageMetas(items.map { it.restoredMeta })
        val ftsEntries = items.mapNotNull { it.restoredFts }
        if (ftsEntries.isNotEmpty()) {
            upsertFtsEntries(ftsEntries)
        }
        if (clearVaultedThreadIds.isNotEmpty() || clearVaultedSenderAddresses.isNotEmpty()) {
            cleanupVaultedThreadRulesIfEmpty(
                threadIds = clearVaultedThreadIds,
                senderAddresses = clearVaultedSenderAddresses,
            )
        }
    }

    @Transaction
    suspend fun finalizeRematerializationToProviderBacked(
        restoredMeta: MessageMetaEntity,
        ftsEntry: MessageSearchFtsEntity,
        clearVaultThreadIfEmpty: Boolean,
    ) {
        finalizeRematerializationToProviderBacked(
            restoredMeta = restoredMeta,
            ftsEntry = ftsEntry,
            clearVaultThreadIfEmpty = clearVaultThreadIfEmpty,
            originalThreadId = restoredMeta.threadId,
        )
    }

    @Transaction
    suspend fun finalizeRematerializationToProviderBacked(
        restoredMeta: MessageMetaEntity,
        ftsEntry: MessageSearchFtsEntity,
        clearVaultThreadIfEmpty: Boolean,
        originalThreadId: Long,
    ) {
        deleteArchivedSms(restoredMeta.messageMetaId)
        deleteArchivedMmsCascade(restoredMeta.messageMetaId)
        deleteTombstoneForMessage(restoredMeta.messageMetaId)
        updateMessageMeta(restoredMeta)
        upsertFtsEntry(ftsEntry)
        if (clearVaultThreadIfEmpty) {
            cleanupVaultedThreadRulesIfEmpty(
                threadIds = listOf(originalThreadId, restoredMeta.threadId),
                senderAddresses = listOf(restoredMeta.address),
            )
        }
    }

    @Transaction
    suspend fun finalizeRematerializationBatchToProviderBacked(
        items: List<RematerializationBatchItem>,
        clearVaultThreadIfEmpty: Boolean,
    ) {
        if (items.isEmpty()) return
        val metaIds = items.map { it.restoredMeta.messageMetaId }
        deleteArchivedSmsByIds(metaIds)
        deleteArchivedMmsCascadeByIds(metaIds)
        deleteTombstonesByMessageMetaIds(metaIds)
        updateMessageMetas(items.map { it.restoredMeta })
        upsertFtsEntries(items.map { it.ftsEntry })
        if (clearVaultThreadIfEmpty) {
            val threadIds =
                ArrayList<Long>(items.size * 2).apply {
                    for (item in items) {
                        add(item.originalThreadId)
                        add(item.restoredMeta.threadId)
                    }
                }
            val senderAddresses = items.map { it.restoredMeta.address }
            cleanupVaultedThreadRulesIfEmpty(
                threadIds = threadIds,
                senderAddresses = senderAddresses,
            )
        }
    }

    @Transaction
    suspend fun cleanupVaultedThreadRulesIfEmpty(
        threadIds: Collection<Long>,
        senderAddresses: Collection<String>,
    ) {
        val distinctThreadIds = threadIds.distinct()
        val nonEmptyThreadIds =
            if (distinctThreadIds.isEmpty()) {
                emptySet()
            } else {
                findThreadIdsWithMessageState(distinctThreadIds, MessageStorageState.VAULT_OWNED)
            }
        val emptyThreadIds = distinctThreadIds.filter { it !in nonEmptyThreadIds }
        if (emptyThreadIds.isNotEmpty()) {
            for (chunk in emptyThreadIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
                deleteVaultedThreadsByIds(chunk)
            }
        }
        val normalizedTargets =
            senderAddresses
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { SenderAddressNormalizer.DEFAULT.normalize(it) }
                .filter { it.isNotEmpty() }
                .toSet()
        if (normalizedTargets.isEmpty()) return

        val remainingVaultedNormalized =
            getDistinctVaultedAddresses()
                .asSequence()
                .map { SenderAddressNormalizer.DEFAULT.normalize(it) }
                .filter { it.isNotEmpty() }
                .toSet()
        val addressesToClear = normalizedTargets - remainingVaultedNormalized
        if (addressesToClear.isEmpty()) return

        for (normalizedAddress in addressesToClear) {
            deleteVaultedThreadByNormalizedAddress(normalizedAddress)
        }
        val staleRuleThreadIds =
            getAllVaultedThreads()
                .filter { rule ->
                    val normalizedRuleAddress = SenderAddressNormalizer.DEFAULT.normalize(rule.normalizedAddressKey)
                    normalizedRuleAddress.isNotEmpty() && normalizedRuleAddress in addressesToClear
                }.map { it.threadId }
                .distinct()
        for (chunk in staleRuleThreadIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteVaultedThreadsByIds(chunk)
        }
    }

    @Transaction
    suspend fun transitionEncryptedOwnershipWithoutProviderIo(
        updatedMeta: MessageMetaEntity,
        updatedTombstoneState: MessageStorageState,
    ) {
        updateMessageMeta(updatedMeta)
        deleteFtsEntry(updatedMeta.messageMetaId)
        val existingTombstone = getTombstoneForMessage(updatedMeta.messageMetaId)
        if (existingTombstone != null) {
            upsertSuppressionTombstone(existingTombstone.copy(ownershipState = updatedTombstoneState))
        }
        if (updatedTombstoneState == MessageStorageState.VAULT_OWNED) {
            upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = updatedMeta.threadId,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize(updatedMeta.address),
                    lockedAtMillis = updatedMeta.updatedAtMillis,
                ),
            )
        }
    }

    @Transaction
    suspend fun transitionEncryptedOwnershipBatchWithoutProviderIo(
        updatedMetas: List<MessageMetaEntity>,
        updatedTombstoneState: MessageStorageState,
    ) {
        if (updatedMetas.isEmpty()) return
        val metaIds = updatedMetas.map { it.messageMetaId }
        val existingTombstonesById =
            getTombstonesByMessageMetaIds(metaIds).associateBy { it.messageMetaId }
        for (updatedMeta in updatedMetas) {
            updateMessageMeta(updatedMeta)
        }
        for (chunk in metaIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteFtsEntriesByIds(chunk)
        }
        val updatedTombstones =
            updatedMetas.mapNotNull { meta ->
                existingTombstonesById[meta.messageMetaId]?.copy(ownershipState = updatedTombstoneState)
            }
        if (updatedTombstones.isNotEmpty()) {
            upsertSuppressionTombstones(updatedTombstones)
        }
        if (updatedTombstoneState == MessageStorageState.VAULT_OWNED) {
            val rules =
                updatedMetas
                    .distinctBy { it.threadId }
                    .map { meta ->
                        VaultedThreadEntity(
                            threadId = meta.threadId,
                            normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize(meta.address),
                            lockedAtMillis = meta.updatedAtMillis,
                        )
                    }
            upsertVaultedThreads(rules)
        }
    }

    @Transaction
    suspend fun insertRestoredVaultTrashSms(
        meta: MessageMetaEntity,
        smsEnvelope: ArchivedSmsEnvelopeEntity,
    ): Long {
        val insertedMetaId = insertMessageMeta(meta.copy(messageMetaId = 0L, providerMessageId = null))
        upsertArchivedSms(smsEnvelope.copy(messageMetaId = insertedMetaId))
        deleteFtsEntry(insertedMetaId)
        return insertedMetaId
    }

    @Transaction
    suspend fun insertRestoredVaultTrashMms(
        meta: MessageMetaEntity,
        pdu: ArchivedMmsPduEntity,
        addrs: List<ArchivedMmsAddrEntity>,
        parts: List<ArchivedMmsPartEntity>,
    ): Long {
        val insertedMetaId = insertMessageMeta(meta.copy(messageMetaId = 0L, providerMessageId = null))
        upsertArchivedMmsPdu(pdu.copy(messageMetaId = insertedMetaId))
        if (addrs.isNotEmpty()) {
            insertArchivedMmsAddrs(addrs.map { it.copy(archivedAddrId = 0L, messageMetaId = insertedMetaId) })
        }
        if (parts.isNotEmpty()) {
            insertArchivedMmsParts(parts.map { it.copy(archivedPartId = 0L, messageMetaId = insertedMetaId) })
        }
        deleteFtsEntry(insertedMetaId)
        return insertedMetaId
    }

    @Transaction
    suspend fun insertRestoredVaultTrashSmsBatch(items: List<RestoredVaultTrashSmsBatchItem>): List<Long> {
        if (items.isEmpty()) return emptyList()
        val insertedIds =
            insertMessageMetas(
                items.map { item -> item.meta.copy(messageMetaId = 0L, providerMessageId = null) },
            )
        upsertArchivedSmsBatch(
            items.mapIndexed { index, item -> item.smsEnvelope.copy(messageMetaId = insertedIds[index]) },
        )
        for (chunk in insertedIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteFtsEntriesByIds(chunk)
        }
        return insertedIds
    }

    @Transaction
    suspend fun insertRestoredVaultTrashMmsBatch(items: List<RestoredVaultTrashMmsBatchItem>): List<Long> {
        if (items.isEmpty()) return emptyList()
        val insertedIds =
            insertMessageMetas(
                items.map { item -> item.meta.copy(messageMetaId = 0L, providerMessageId = null) },
            )
        upsertArchivedMmsPdus(
            items.mapIndexed { index, item -> item.pdu.copy(messageMetaId = insertedIds[index]) },
        )
        val allAddrs =
            items.flatMapIndexed { index, item ->
                val insertedMetaId = insertedIds[index]
                item.addrs.map { it.copy(archivedAddrId = 0L, messageMetaId = insertedMetaId) }
            }
        if (allAddrs.isNotEmpty()) {
            insertArchivedMmsAddrs(allAddrs)
        }
        val allParts =
            items.flatMapIndexed { index, item ->
                val insertedMetaId = insertedIds[index]
                item.parts.map { it.copy(archivedPartId = 0L, messageMetaId = insertedMetaId) }
            }
        if (allParts.isNotEmpty()) {
            insertArchivedMmsParts(allParts)
        }
        for (chunk in insertedIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
            deleteFtsEntriesByIds(chunk)
        }
        return insertedIds
    }

    @Transaction
    suspend fun upsertVaultedThreadsAndTombstonesBatch(
        vaultedThreads: List<VaultedThreadEntity>,
        tombstones: List<SuppressionTombstoneEntity>,
    ) {
        if (vaultedThreads.isNotEmpty()) {
            upsertVaultedThreads(vaultedThreads)
        }
        if (tombstones.isNotEmpty()) {
            upsertSuppressionTombstones(tombstones)
        }
    }

    companion object {
        const val DEFAULT_PROJECTION_PAGE_SIZE = 500
    }
}

data class HiddenMessageSummaryCounts(
    @ColumnInfo(name = "vault_count")
    val vaultCount: Int,
    @ColumnInfo(name = "trash_count")
    val trashCount: Int,
    @ColumnInfo(name = "vault_originated_trash_count")
    val vaultOriginatedTrashCount: Int,
) {
    val totalHiddenCount: Int
        get() = vaultCount + trashCount

    val hasProtectedVaultItems: Boolean
        get() = vaultCount > 0 || vaultOriginatedTrashCount > 0
}

data class VaultTrashInventoryMetrics(
    @ColumnInfo(name = "vault_conversation_count")
    val vaultConversationCount: Int,
    @ColumnInfo(name = "vault_message_count")
    val vaultMessageCount: Int,
    @ColumnInfo(name = "vault_mms_photo_count")
    val vaultMmsPhotoCount: Int,
    @ColumnInfo(name = "recycle_bin_message_count")
    val recycleBinMessageCount: Int,
    @ColumnInfo(name = "recycle_bin_mms_count")
    val recycleBinMmsCount: Int,
    @ColumnInfo(name = "vault_originated_trash_count")
    val vaultOriginatedTrashCount: Int,
    @ColumnInfo(name = "vault_originated_trash_mms_count")
    val vaultOriginatedTrashMmsCount: Int = 0,
) {
    val totalHiddenCount: Int
        get() = vaultMessageCount + recycleBinMessageCount

    val hasProtectedVaultItems: Boolean
        get() = vaultMessageCount > 0 || vaultOriginatedTrashCount > 0
}

data class TrashLeadItemProjection(
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
)

data class TrashLeadCandidateProjection(
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
    @ColumnInfo(name = "effective_trash_timestamp")
    val effectiveTrashTimestamp: Long,
) {
    fun toTrashLeadItem(): TrashLeadItemProjection =
        TrashLeadItemProjection(
            displayTitle = displayTitle,
            protocol = protocol,
        )
}

data class ProviderBackedSyncKeyProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
    @ColumnInfo(name = "provider_message_id")
    val providerMessageId: Long,
)

data class ProviderBackedDisplayTitleProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
)

data class FtsSearchableBodyProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "searchable_body")
    val searchableBody: String,
)

data class ArchivedSmsSearchTextProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "subject")
    val subject: String?,
    @ColumnInfo(name = "body")
    val body: String,
)

data class ArchivedMmsSubjectProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "sub")
    val subject: String,
)

data class ArchivedMmsTextPartProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "text_content")
    val textContent: String,
)

data class MessageIdTimestampProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "timestamp_millis")
    val timestampMillis: Long,
)

data class SuppressionTombstoneProviderIdProjection(
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
    @ColumnInfo(name = "suppressed_provider_id")
    val suppressedProviderId: Long,
)

data class TrashedThreadAddressProjection(
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "address")
    val address: String,
)

data class HiddenMessageInventoryProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "protocol")
    val protocol: MessageProtocol,
    @ColumnInfo(name = "storage_state")
    val storageState: MessageStorageState,
    @ColumnInfo(name = "origin_before_trash")
    val originBeforeTrash: MessageStorageState?,
    @ColumnInfo(name = "timestamp_millis")
    val timestampMillis: Long,
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "attachment_count")
    val attachmentCount: Int,
    @ColumnInfo(name = "mms_photo_count")
    val mmsPhotoCount: Int,
    @ColumnInfo(name = "trashed_at_millis")
    val trashedAtMillis: Long?,
)

data class RestoredVaultTrashSmsBatchItem(
    val meta: MessageMetaEntity,
    val smsEnvelope: ArchivedSmsEnvelopeEntity,
)

data class RestoredVaultTrashMmsBatchItem(
    val meta: MessageMetaEntity,
    val pdu: ArchivedMmsPduEntity,
    val addrs: List<ArchivedMmsAddrEntity>,
    val parts: List<ArchivedMmsPartEntity>,
)

data class SmsHideSnapshotBatchItem(
    val updatedMeta: MessageMetaEntity,
    val smsEnvelope: ArchivedSmsEnvelopeEntity,
    val tombstone: SuppressionTombstoneEntity,
    val vaultThreadRule: VaultedThreadEntity?,
)

data class MmsHideSnapshotBatchItem(
    val updatedMeta: MessageMetaEntity,
    val pdu: ArchivedMmsPduEntity,
    val addrs: List<ArchivedMmsAddrEntity>,
    val parts: List<ArchivedMmsPartEntity>,
    val tombstone: SuppressionTombstoneEntity,
    val vaultThreadRule: VaultedThreadEntity?,
)

data class RollbackProviderBackedBatchItem(
    val restoredMeta: MessageMetaEntity,
    val restoredFts: MessageSearchFtsEntity?,
)

data class RematerializationBatchItem(
    val restoredMeta: MessageMetaEntity,
    val ftsEntry: MessageSearchFtsEntity,
    val originalThreadId: Long,
)

internal const val SEARCH_PROVIDER_BACKED_MESSAGES_SQL =
    """
    SELECT m.* FROM message_search_fts AS fts
    CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
    WHERE message_search_fts MATCH :ftsQuery
      AND m.storage_state = 'PROVIDER_BACKED'
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule AS vtr
          WHERE m.thread_id > 0
            AND vtr.thread_id = m.thread_id
      )
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule AS vtr
          WHERE m.normalized_address != ''
            AND vtr.normalized_address_key = m.normalized_address
      )
    ORDER BY m.timestamp_millis DESC
    """

internal const val SEARCH_PROVIDER_BACKED_MESSAGES_ASC_SQL =
    """
    SELECT m.* FROM message_search_fts AS fts
    CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
    WHERE message_search_fts MATCH :ftsQuery
      AND m.storage_state = 'PROVIDER_BACKED'
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule AS vtr
          WHERE m.thread_id > 0
            AND vtr.thread_id = m.thread_id
      )
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule AS vtr
          WHERE m.normalized_address != ''
            AND vtr.normalized_address_key = m.normalized_address
      )
    ORDER BY m.timestamp_millis ASC, m.message_meta_id ASC
    """

internal const val OBSERVE_ARCHIVED_SMS_FOR_VAULT_THREAD_SQL =
    """
    SELECT e.* FROM archived_sms_envelope AS e
    INNER JOIN (
        SELECT m.message_meta_id FROM message_meta m
        WHERE m.storage_state = 'VAULT_OWNED'
          AND :threadId > 0
          AND m.thread_id = :threadId
        UNION
        SELECT m.message_meta_id FROM message_meta m
        WHERE m.storage_state = 'VAULT_OWNED'
          AND :normalizedAddress != ''
          AND m.normalized_address = :normalizedAddress
    ) AS matched ON matched.message_meta_id = e.message_meta_id
    ORDER BY e.date_millis ASC, e.message_meta_id ASC
    """

internal const val OBSERVE_ARCHIVED_MMS_PDUS_FOR_VAULT_THREAD_SQL =
    """
    SELECT p.* FROM archived_mms_pdu AS p
    INNER JOIN (
        SELECT m.message_meta_id FROM message_meta m
        WHERE m.storage_state = 'VAULT_OWNED'
          AND :threadId > 0
          AND m.thread_id = :threadId
        UNION
        SELECT m.message_meta_id FROM message_meta m
        WHERE m.storage_state = 'VAULT_OWNED'
          AND :normalizedAddress != ''
          AND m.normalized_address = :normalizedAddress
    ) AS matched ON matched.message_meta_id = p.message_meta_id
    ORDER BY p.date_seconds ASC, p.message_meta_id ASC
    """

private const val SQLITE_IN_CLAUSE_CHUNK_SIZE = 500
private const val DUAL_IN_CLAUSE_CHUNK_SIZE = 400

private suspend inline fun <T> chunkedIdQuery(
    ids: List<Long>,
    queryChunk: suspend (List<Long>) -> List<T>,
): List<T> {
    if (ids.isEmpty()) return emptyList()
    val distinctIds = ids.distinct()
    if (distinctIds.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
        return queryChunk(distinctIds)
    }
    return distinctIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).flatMap { chunk -> queryChunk(chunk) }
}

private suspend inline fun chunkedIdUpdate(
    ids: List<Long>,
    updateChunk: suspend (List<Long>) -> Int,
): Int {
    if (ids.isEmpty()) return 0
    val distinctIds = ids.distinct()
    if (distinctIds.size <= SQLITE_IN_CLAUSE_CHUNK_SIZE) {
        return updateChunk(distinctIds)
    }
    var total = 0
    for (chunk in distinctIds.chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
        total += updateChunk(chunk)
    }
    return total
}

fun MessageMetaEntity.isProtectedVaultItem(): Boolean =
    storageState == MessageStorageState.VAULT_OWNED ||
        (storageState == MessageStorageState.TRASH_OWNED && originBeforeTrash == MessageStorageState.VAULT_OWNED)

fun List<MessageMetaEntity>?.hasExistingProtectedVaultItems(): Boolean = this == null || any { it.isProtectedVaultItem() }

suspend fun VaultTrashDao.hasExistingProtectedVaultItems(): Boolean = hasProtectedVaultItems()

private fun VaultedThreadEntity.withCanonicalNormalizedAddressKey(): VaultedThreadEntity {
    val canonical = SenderAddressNormalizer.DEFAULT.normalize(normalizedAddressKey)
    return if (canonical == normalizedAddressKey) this else copy(normalizedAddressKey = canonical)
}

fun escapeSqlLikePattern(raw: String): String =
    buildString(raw.length) {
        for (ch in raw) {
            if (ch == '\\' || ch == '%' || ch == '_') {
                append('\\')
            }
            append(ch)
        }
    }

fun buildSqlLikeContainsPattern(token: String): String = "%${escapeSqlLikePattern(token)}%"
