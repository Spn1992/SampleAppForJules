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

private const val VISIBLE_PINNED_MESSAGE_SQL = """
    SELECT * FROM pinned_messages
    WHERE thread_id = :threadId
      AND thread_id NOT IN (SELECT thread_id FROM vaulted_thread_rule)
      AND message_id NOT IN (
          SELECT CASE protocol
              WHEN 'SMS' THEN 'sms:' || suppressed_provider_id
              WHEN 'MMS' THEN 'mms:' || suppressed_provider_id
          END
          FROM suppression_tombstone
          WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
            AND protocol IN ('SMS', 'MMS')
      )
    ORDER BY pinned_at_epoch_millis DESC, message_id ASC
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
        Index(value = ["thread_id", "pinned_at_epoch_millis"]),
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

    @Query(VISIBLE_PINNED_MESSAGE_SQL)
    suspend fun getPinnedMessages(threadId: Long): List<PinnedMessageEntity>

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
