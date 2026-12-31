package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private const val PINNED_DELETE_CHUNK_SIZE = 500

internal const val VISIBLE_PINNED_MESSAGE_SQL = """
    SELECT pm.* FROM pinned_messages pm
    WHERE pm.thread_id = :threadId
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule vtr
          WHERE vtr.thread_id = :threadId
      )
      AND NOT EXISTS (
          SELECT 1 FROM message_meta mm
          INNER JOIN vaulted_thread_rule vtr
              ON mm.normalized_address != ''
              AND vtr.normalized_address_key = mm.normalized_address
          WHERE mm.thread_id = :threadId
      )
      AND NOT EXISTS (
          SELECT 1 FROM suppression_tombstone st
          WHERE st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
            AND st.protocol = CASE
                WHEN pm.message_id LIKE 'sms:%' THEN 'SMS'
                WHEN pm.message_id LIKE 'mms:%' THEN 'MMS'
            END
            AND st.suppressed_provider_id = CAST(SUBSTR(pm.message_id, 5) AS INTEGER)
            AND (
                (st.protocol = 'SMS' AND pm.message_id = 'sms:' || st.suppressed_provider_id)
                OR (st.protocol = 'MMS' AND pm.message_id = 'mms:' || st.suppressed_provider_id)
            )
      )
    ORDER BY pm.pinned_at_epoch_millis DESC, pm.message_id ASC
"""

internal const val VISIBLE_PINNED_MESSAGE_WITH_EXCLUDED_ADDRESSES_SQL = """
    SELECT pm.* FROM pinned_messages pm
    WHERE pm.thread_id = :threadId
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule vtr
          WHERE vtr.thread_id = :threadId
      )
      AND NOT EXISTS (
          SELECT 1 FROM message_meta mm
          INNER JOIN vaulted_thread_rule vtr
              ON mm.normalized_address != ''
              AND vtr.normalized_address_key = mm.normalized_address
          WHERE mm.thread_id = :threadId
      )
      AND (
          :hasExcludedVaultAddresses = 0
          OR NOT EXISTS (
              SELECT 1 FROM message_meta mm
              WHERE mm.thread_id = :threadId
                AND mm.normalized_address != ''
                AND mm.normalized_address IN (:excludedVaultAddresses)
          )
      )
      AND NOT EXISTS (
          SELECT 1 FROM suppression_tombstone st
          WHERE st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
            AND st.protocol = CASE
                WHEN pm.message_id LIKE 'sms:%' THEN 'SMS'
                WHEN pm.message_id LIKE 'mms:%' THEN 'MMS'
            END
            AND st.suppressed_provider_id = CAST(SUBSTR(pm.message_id, 5) AS INTEGER)
            AND (
                (st.protocol = 'SMS' AND pm.message_id = 'sms:' || st.suppressed_provider_id)
                OR (st.protocol = 'MMS' AND pm.message_id = 'mms:' || st.suppressed_provider_id)
            )
      )
    ORDER BY pm.pinned_at_epoch_millis DESC, pm.message_id ASC
"""

/**
 * Persists active pinned messages per conversation thread.
 *
 * Uses a composite `(thread_id, message_id)` primary key so multiple messages can be pinned in the
 * same conversation without overwriting earlier pins, while keeping TelephonyProvider rows
 * completely read-only (Golden Message Safety).
 */
@Entity(
    tableName = "pinned_messages",
    primaryKeys = ["thread_id", "message_id"],
    indices = [
        Index(
            value = ["thread_id", "pinned_at_epoch_millis", "message_id"],
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.ASC],
        ),
        Index(value = ["message_id"]),
        Index(value = ["pinned_at_epoch_millis"]),
    ],
)
data class PinnedMessageEntity(
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "message_id")
    val messageId: String,
    @ColumnInfo(name = "preview_text")
    val previewText: String,
    @ColumnInfo(name = "message_timestamp_epoch_millis")
    val messageTimestampEpochMillis: Long,
    @ColumnInfo(name = "pinned_at_epoch_millis")
    val pinnedAtEpochMillis: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface PinnedMessageDao {
    @Query(VISIBLE_PINNED_MESSAGE_SQL)
    fun observePinnedMessages(threadId: Long): Flow<List<PinnedMessageEntity>>

    @Query(VISIBLE_PINNED_MESSAGE_WITH_EXCLUDED_ADDRESSES_SQL)
    fun observeVisiblePinnedMessages(
        threadId: Long,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL,
    ): Flow<List<PinnedMessageEntity>>

    @Query(VISIBLE_PINNED_MESSAGE_SQL)
    suspend fun getPinnedMessages(threadId: Long): List<PinnedMessageEntity>

    @Query(VISIBLE_PINNED_MESSAGE_WITH_EXCLUDED_ADDRESSES_SQL)
    suspend fun getVisiblePinnedMessages(
        threadId: Long,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = BoundedMessageQueryDao.EMPTY_VAULT_ADDRESS_SENTINEL,
    ): List<PinnedMessageEntity>

    fun observePinnedMessage(threadId: Long): Flow<PinnedMessageEntity?> = observePinnedMessages(threadId).map { it.firstOrNull() }

    suspend fun getPinnedMessage(threadId: Long): PinnedMessageEntity? = getPinnedMessages(threadId).firstOrNull()

    @Query("SELECT message_id FROM pinned_messages")
    suspend fun getPinnedMessageIds(): List<String>

    @Query("SELECT * FROM pinned_messages ORDER BY pinned_at_epoch_millis DESC")
    suspend fun getAllPinnedMessages(): List<PinnedMessageEntity>

    @Upsert
    suspend fun pinMessage(entity: PinnedMessageEntity)

    @Upsert
    suspend fun pinMessages(entities: List<PinnedMessageEntity>)

    @Query("DELETE FROM pinned_messages WHERE thread_id = :threadId")
    suspend fun unpinThread(threadId: Long)

    @Query("DELETE FROM pinned_messages WHERE thread_id IN (:threadIds)")
    suspend fun unpinThreadsChunk(threadIds: List<Long>)

    @Transaction
    suspend fun unpinThreads(threadIds: Collection<Long>) {
        val validThreadIds =
            threadIds
                .asSequence()
                .filter { it > 0L }
                .distinct()
                .toList()
        if (validThreadIds.isEmpty()) return
        for (chunk in validThreadIds.chunked(PINNED_DELETE_CHUNK_SIZE)) {
            unpinThreadsChunk(chunk)
        }
    }

    @Query("DELETE FROM pinned_messages WHERE thread_id = :threadId AND message_id = :messageId")
    suspend fun unpinIfMatches(
        threadId: Long,
        messageId: String,
    )

    @Query("DELETE FROM pinned_messages WHERE message_id IN (:messageIds)")
    suspend fun unpinByMessageIdsChunk(messageIds: List<String>)

    @Transaction
    suspend fun unpinByMessageIds(messageIds: List<String>) {
        if (messageIds.isEmpty()) return
        for (chunk in messageIds.distinct().chunked(PINNED_DELETE_CHUNK_SIZE)) {
            unpinByMessageIdsChunk(chunk)
        }
    }
}
