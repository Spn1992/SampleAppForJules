package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/**
 * Encrypted per-conversation thread summary persisted in `PrivateSmsDatabase` (SQLCipher)
 * so cold starts immediately hydrate all synced threads without full `TelephonyProvider` rescans.
 */
@Entity(
    tableName = "inbox_thread_summaries",
    indices = [
        Index(value = ["thread_id"]),
        Index(value = ["timestamp_epoch_ms"]),
        Index(value = ["category"]),
        Index(value = ["custom_folder_name"]),
    ],
)
data class InboxThreadSummaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "thread_key")
    val threadKey: String,
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "latest_message_row_id")
    val latestMessageRowId: Long,
    @ColumnInfo(name = "latest_message_is_mms")
    val latestMessageIsMms: Boolean,
    @ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @ColumnInfo(name = "snippet")
    val snippet: String,
    @ColumnInfo(name = "timestamp_epoch_ms")
    val timestampEpochMs: Long,
    @ColumnInfo(name = "latest_message_is_read")
    val latestMessageIsRead: Boolean,
    @ColumnInfo(name = "sub_id")
    val subId: Int,
    @ColumnInfo(name = "mms_download_state")
    val mmsDownloadState: String,
    @ColumnInfo(name = "unread_count")
    val unreadCount: Int,
    @ColumnInfo(name = "is_otp")
    val isOtp: Boolean,
    @ColumnInfo(name = "has_autopay_notice")
    val hasAutoPayNotice: Boolean,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "updated_at_epoch_ms")
    val updatedAtEpochMs: Long,
    @ColumnInfo(name = "custom_folder_name")
    val customFolderName: String? = null,
    @ColumnInfo(name = "latest_message_is_outbound")
    val latestMessageIsOutbound: Boolean? = null,
)

@Dao
interface InboxThreadSummaryDao {
    @Query("SELECT * FROM inbox_thread_summaries ORDER BY timestamp_epoch_ms DESC")
    suspend fun getAll(): List<InboxThreadSummaryEntity>

    @Query("SELECT COUNT(*) FROM inbox_thread_summaries")
    suspend fun countAll(): Int

    @Upsert
    suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>)

    @Query(
        """
        UPDATE inbox_thread_summaries
        SET unread_count = :unreadCount,
            latest_message_is_read = CASE WHEN :unreadCount = 0 THEN 1 ELSE latest_message_is_read END,
            updated_at_epoch_ms = :updatedAtEpochMs
        WHERE thread_key = :threadKey
        """,
    )
    suspend fun updateUnreadCount(
        threadKey: String,
        unreadCount: Int,
        updatedAtEpochMs: Long,
    )

    @Transaction
    suspend fun updateUnreadCounts(
        updates: List<Pair<String, Int>>,
        updatedAtEpochMs: Long,
    ) {
        if (updates.isEmpty()) return
        for ((threadKey, unreadCount) in updates) {
            updateUnreadCount(
                threadKey = threadKey,
                unreadCount = unreadCount,
                updatedAtEpochMs = updatedAtEpochMs,
            )
        }
    }

    @Query("DELETE FROM inbox_thread_summaries")
    suspend fun clearAll()

    @Transaction
    suspend fun upsertInChunks(summaries: List<InboxThreadSummaryEntity>) {
        if (summaries.isEmpty()) return
        for (chunk in summaries.chunked(BATCH_CHUNK_SIZE)) {
            upsertAll(chunk)
        }
    }

    @Transaction
    suspend fun replaceAll(summaries: List<InboxThreadSummaryEntity>) {
        clearAll()
        if (summaries.isNotEmpty()) {
            for (chunk in summaries.chunked(BATCH_CHUNK_SIZE)) {
                upsertAll(chunk)
            }
        }
    }

    companion object {
        private const val BATCH_CHUNK_SIZE = 250
    }
}
