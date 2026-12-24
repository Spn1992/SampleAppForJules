package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow

/**
 * Encrypted per-conversation auto-delete timer row stored in `PrivateSmsDatabase` (SQLCipher).
 *
 * Keyed by canonical [threadKey] (`"thread:<id>"` or `"sender:<normalized>"`), matching
 * [ConversationNotificationPreferenceEntity.threadKey] and [ThreadTriageStateEntity.threadKey].
 * Only active timers are stored; rows are removed when the user sets the timer back to Off or
 * deletes the thread, and cleared automatically on full app data erasure (`clearAllTables()`).
 */
@Entity(
    tableName = "thread_auto_delete_timers",
    indices = [
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class ThreadAutoDeleteEntity(
    @PrimaryKey
    @ColumnInfo(name = "thread_key")
    val threadKey: String,
    @ColumnInfo(name = "retention_days")
    val retentionDays: Int,
    @ColumnInfo(name = "updated_at_epoch_millis", defaultValue = "0")
    val updatedAtEpochMillis: Long = 0L,
) {
    fun toWindow(): ThreadAutoDeleteWindow = ThreadAutoDeleteWindow.fromDays(retentionDays)
}

@Dao
interface ThreadAutoDeleteDao {
    @Query("SELECT * FROM thread_auto_delete_timers WHERE thread_key = :threadKey LIMIT 1")
    suspend fun getByThreadKey(threadKey: String): ThreadAutoDeleteEntity?

    @Query("SELECT * FROM thread_auto_delete_timers WHERE thread_key IN (:threadKeys)")
    suspend fun getByThreadKeysChunk(threadKeys: List<String>): List<ThreadAutoDeleteEntity>

    suspend fun getByThreadKeys(threadKeys: List<String>): List<ThreadAutoDeleteEntity> {
        if (threadKeys.isEmpty()) return emptyList()
        val distinctKeys = threadKeys.distinct()
        if (distinctKeys.size <= SQLITE_IN_CHUNK_SIZE) {
            return getByThreadKeysChunk(distinctKeys)
        }
        return distinctKeys.chunked(SQLITE_IN_CHUNK_SIZE).flatMap { chunk -> getByThreadKeysChunk(chunk) }
    }

    @Query("SELECT * FROM thread_auto_delete_timers ORDER BY updated_at_epoch_millis DESC")
    suspend fun getAll(): List<ThreadAutoDeleteEntity>

    @Query("SELECT COUNT(*) FROM thread_auto_delete_timers WHERE retention_days > 0")
    suspend fun countActive(): Int

    @Upsert
    suspend fun upsert(entity: ThreadAutoDeleteEntity)

    @Upsert
    suspend fun upsertAll(entities: List<ThreadAutoDeleteEntity>)

    @Query("DELETE FROM thread_auto_delete_timers WHERE thread_key = :threadKey")
    suspend fun deleteByThreadKey(threadKey: String)

    @Query("DELETE FROM thread_auto_delete_timers WHERE thread_key IN (:threadKeys)")
    suspend fun deleteByThreadKeysChunk(threadKeys: List<String>): Int

    suspend fun deleteByThreadKeys(threadKeys: List<String>): Int {
        if (threadKeys.isEmpty()) return 0
        val distinctKeys = threadKeys.distinct()
        if (distinctKeys.size <= SQLITE_IN_CHUNK_SIZE) {
            return deleteByThreadKeysChunk(distinctKeys)
        }
        var deleted = 0
        for (chunk in distinctKeys.chunked(SQLITE_IN_CHUNK_SIZE)) {
            deleted += deleteByThreadKeysChunk(chunk)
        }
        return deleted
    }

    companion object {
        private const val SQLITE_IN_CHUNK_SIZE: Int = 500
    }
}
