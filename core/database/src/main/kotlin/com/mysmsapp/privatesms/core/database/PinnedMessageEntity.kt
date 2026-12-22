package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

private const val PINNED_DELETE_CHUNK_SIZE = 500

/**
 * Persists a single active pinned message per conversation thread.
 *
 * Uses `thread_id` as the primary key so pinning a new message in the same thread atomically
 * replaces any previous pin via `@Upsert`, while keeping TelephonyProvider rows completely
 * read-only (Golden Message Safety).
 */
@Entity(
    tableName = "pinned_messages",
    indices = [
        Index(value = ["message_id"]),
        Index(value = ["pinned_at_epoch_millis"]),
    ],
)
data class PinnedMessageEntity(
    @PrimaryKey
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
interface PinnedMessageDao {
    @Query("SELECT * FROM pinned_messages WHERE thread_id = :threadId LIMIT 1")
    fun observePinnedMessage(threadId: Long): Flow<PinnedMessageEntity?>

    @Query("SELECT * FROM pinned_messages WHERE thread_id = :threadId LIMIT 1")
    suspend fun getPinnedMessage(threadId: Long): PinnedMessageEntity?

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
