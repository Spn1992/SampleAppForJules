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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

private const val STARRED_DELETE_CHUNK_SIZE = 500

/**
 * Persists message IDs explicitly starred by the user (`SPEC.md` Section 4.2 & 4.4).
 * Uses canonical message IDs (`sms:<providerId>`, `mms:<providerId>`, or logical ID) so
 * starred status survives thread reloads and protects starred OTPs from auto-delete.
 */
@Entity(
    tableName = "starred_messages",
    indices = [Index(value = ["starred_at_epoch_millis"])],
)
data class StarredMessageEntity(
    @PrimaryKey
    @ColumnInfo(name = "message_id")
    val messageId: String,
    @ColumnInfo(name = "starred_at_epoch_millis")
    val starredAtEpochMillis: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface StarredMessageDao {
    @Query("SELECT message_id FROM starred_messages ORDER BY starred_at_epoch_millis DESC")
    fun observeStarredMessageIds(): Flow<List<String>>

    @Query("SELECT message_id FROM starred_messages ORDER BY starred_at_epoch_millis DESC")
    suspend fun getStarredMessageIds(): List<String>

    @Query("SELECT message_id FROM starred_messages WHERE message_id IN (:messageIds)")
    fun observeStarredMessageIdsChunk(messageIds: List<String>): Flow<List<String>>

    @Query("SELECT message_id FROM starred_messages WHERE message_id IN (:messageIds)")
    suspend fun getStarredMessageIdsChunk(messageIds: List<String>): List<String>

    fun observeStarredMessageIdsFor(messageIds: Collection<String>): Flow<Set<String>> {
        val distinctIds = messageIds.distinct()
        if (distinctIds.isEmpty()) return flowOf(emptySet())
        val chunks = distinctIds.chunked(STARRED_DELETE_CHUNK_SIZE)
        if (chunks.size == 1) {
            return observeStarredMessageIdsChunk(chunks.first()).map { it.toSet() }
        }
        return combine(chunks.map(::observeStarredMessageIdsChunk)) { chunkResults ->
            buildSet {
                for (chunkIds in chunkResults) {
                    addAll(chunkIds)
                }
            }
        }
    }

    suspend fun getStarredMessageIdsFor(messageIds: Collection<String>): Set<String> {
        val distinctIds = messageIds.distinct()
        if (distinctIds.isEmpty()) return emptySet()
        return buildSet {
            for (chunk in distinctIds.chunked(STARRED_DELETE_CHUNK_SIZE)) {
                addAll(getStarredMessageIdsChunk(chunk))
            }
        }
    }

    @Query("SELECT EXISTS(SELECT 1 FROM starred_messages WHERE message_id = :messageId)")
    suspend fun isStarred(messageId: String): Boolean

    @Upsert
    suspend fun star(entity: StarredMessageEntity)

    @Upsert
    suspend fun starAll(entities: List<StarredMessageEntity>)

    @Query("DELETE FROM starred_messages WHERE message_id = :messageId")
    suspend fun unstar(messageId: String)

    @Query("DELETE FROM starred_messages WHERE message_id IN (:messageIds)")
    suspend fun unstarChunk(messageIds: List<String>)

    @Transaction
    suspend fun unstarAll(messageIds: List<String>) {
        if (messageIds.isEmpty()) return
        for (chunk in messageIds.distinct().chunked(STARRED_DELETE_CHUNK_SIZE)) {
            unstarChunk(chunk)
        }
    }
}
