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
import kotlinx.coroutines.flow.flow

/**
 * Encrypted per-conversation thread summary persisted in `PrivateSmsDatabase` (SQLCipher)
 * so cold starts immediately hydrate all synced threads without full `TelephonyProvider` rescans.
 */
@Entity(
    tableName = "inbox_thread_summaries",
    indices = [
        Index(value = ["thread_id", "timestamp_epoch_ms"], orders = [Index.Order.ASC, Index.Order.DESC]),
        Index(value = ["timestamp_epoch_ms"]),
        Index(value = ["timestamp_epoch_ms", "thread_key"], orders = [Index.Order.DESC, Index.Order.ASC]),
        Index(value = ["category"]),
        Index(value = ["custom_folder_name"]),
        Index(
            value = ["has_unread", "timestamp_epoch_ms", "thread_key"],
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.ASC],
        ),
        Index(value = ["sender_address", "timestamp_epoch_ms"], orders = [Index.Order.ASC, Index.Order.DESC]),
        Index(value = ["has_outbound_message", "sender_address"]),
        Index(value = ["latest_message_is_outbound", "sender_address"]),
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
    @ColumnInfo(name = "sender_address", collate = ColumnInfo.NOCASE)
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
    @ColumnInfo(name = "has_outbound_message")
    val hasOutboundMessage: Boolean? = null,
    @ColumnInfo(name = "failed_message_count", defaultValue = "0")
    val failedMessageCount: Int = 0,
    @ColumnInfo(name = "has_unread", defaultValue = "0")
    val hasUnread: Boolean = unreadCount > 0,
)

/**
 * Narrow 8-column unread thread projection for `InboxUnreadWidgetState`, avoiding
 * full-table `SELECT *` scans over read conversations and unused columns.
 */
data class UnreadInboxThreadSummaryProjection(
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
    @ColumnInfo(name = "unread_count")
    val unreadCount: Int,
)

/**
 * Narrow 2-column unread status projection for repeating unread alert checks, avoiding
 * full-table `SELECT *` scans over all 17 columns of `inbox_thread_summaries`.
 */
data class ThreadUnreadStatusProjection(
    @ColumnInfo(name = "unread_count")
    val unreadCount: Int,
    @ColumnInfo(name = "latest_message_is_read")
    val latestMessageIsRead: Boolean,
)

/**
 * Narrow 5-column projection for Direct Share shortcut resolution, avoiding full-table
 * `SELECT *` reads of unused columns on `inbox_thread_summaries`.
 */
data class DirectShareThreadSummaryProjection(
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "sender_address")
    val senderAddress: String,
    @ColumnInfo(name = "snippet")
    val snippet: String,
    @ColumnInfo(name = "latest_message_is_mms")
    val latestMessageIsMms: Boolean,
    @ColumnInfo(name = "timestamp_epoch_ms")
    val timestampEpochMs: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface InboxThreadSummaryDao {
    @Query("SELECT * FROM inbox_thread_summaries ORDER BY timestamp_epoch_ms DESC")
    suspend fun getAll(): List<InboxThreadSummaryEntity>

    suspend fun getDirectShareSummaries(): List<DirectShareThreadSummaryProjection> =
        getAll().map { entity ->
            DirectShareThreadSummaryProjection(
                threadId = entity.threadId,
                senderAddress = entity.senderAddress,
                snippet = entity.snippet,
                latestMessageIsMms = entity.latestMessageIsMms,
                timestampEpochMs = entity.timestampEpochMs,
            )
        }

    suspend fun getUnreadSummaries(): List<UnreadInboxThreadSummaryProjection> =
        getAll()
            .filter { it.unreadCount > 0 && it.senderAddress.isNotBlank() }
            .sortedWith(
                compareByDescending<InboxThreadSummaryEntity> { it.timestampEpochMs }
                    .thenBy { it.threadKey },
            ).map { entity ->
                UnreadInboxThreadSummaryProjection(
                    threadKey = entity.threadKey,
                    threadId = entity.threadId,
                    latestMessageRowId = entity.latestMessageRowId,
                    latestMessageIsMms = entity.latestMessageIsMms,
                    senderAddress = entity.senderAddress,
                    snippet = entity.snippet,
                    timestampEpochMs = entity.timestampEpochMs,
                    unreadCount = entity.unreadCount,
                )
            }

    suspend fun getUnreadSummaries(limit: Int): List<UnreadInboxThreadSummaryProjection> {
        if (limit <= 0) return emptyList()
        return getUnreadSummaries().take(limit)
    }

    suspend fun getUnreadSummariesBefore(
        beforeTimestampEpochMs: Long,
        beforeThreadKey: String,
        limit: Int,
    ): List<UnreadInboxThreadSummaryProjection> {
        if (limit <= 0) return emptyList()
        return getUnreadSummaries()
            .asSequence()
            .filter { summary ->
                summary.timestampEpochMs < beforeTimestampEpochMs ||
                    (summary.timestampEpochMs == beforeTimestampEpochMs && summary.threadKey > beforeThreadKey)
            }.take(limit)
            .toList()
    }

    suspend fun findUnreadStatusByThreadId(threadId: Long): ThreadUnreadStatusProjection? =
        getAll()
            .asSequence()
            .filter { it.threadId == threadId }
            .maxByOrNull { it.timestampEpochMs }
            ?.let { entity ->
                ThreadUnreadStatusProjection(
                    unreadCount = entity.unreadCount,
                    latestMessageIsRead = entity.latestMessageIsRead,
                )
            }

    suspend fun findUnreadStatusBySenderAddress(senderAddress: String): ThreadUnreadStatusProjection? {
        val trimmed = senderAddress.trim()
        if (trimmed.isEmpty()) return null
        return getAll()
            .asSequence()
            .filter { it.senderAddress.equals(trimmed, ignoreCase = true) }
            .maxByOrNull { it.timestampEpochMs }
            ?.let { entity ->
                ThreadUnreadStatusProjection(
                    unreadCount = entity.unreadCount,
                    latestMessageIsRead = entity.latestMessageIsRead,
                )
            }
    }

    @Query("SELECT COUNT(*) FROM inbox_thread_summaries")
    suspend fun countAll(): Int

    suspend fun getOutboundParticipatedSenderAddresses(): List<String> =
        getAll()
            .asSequence()
            .filter {
                (it.hasOutboundMessage == true || it.latestMessageIsOutbound == true) &&
                    it.senderAddress.isNotBlank()
            }.map { it.senderAddress }
            .distinct()
            .toList()

    fun observeOutboundParticipatedSenderAddresses(): Flow<List<String>> = flow { emit(getOutboundParticipatedSenderAddresses()) }

    suspend fun hasOutboundParticipationByThreadId(threadId: Long): Boolean =
        getAll().any {
            it.threadId == threadId &&
                (it.hasOutboundMessage == true || it.latestMessageIsOutbound == true)
        }

    suspend fun hasOutboundParticipationByThreadKey(threadKey: String): Boolean =
        getAll().any {
            it.threadKey == threadKey &&
                (it.hasOutboundMessage == true || it.latestMessageIsOutbound == true)
        }

    suspend fun hasOutboundParticipationBySenderAddress(senderAddress: String): Boolean {
        val trimmed = senderAddress.trim()
        if (trimmed.isEmpty()) return false
        return getAll().any {
            it.senderAddress.equals(trimmed, ignoreCase = true) &&
                (it.hasOutboundMessage == true || it.latestMessageIsOutbound == true)
        }
    }

    @Suppress("ReturnCount")
    suspend fun hasOutboundParticipation(
        threadId: Long?,
        senderAddress: String?,
        normalizedSender: String? = null,
    ): Boolean {
        if (threadId != null && threadId > 0L && hasOutboundParticipationByThreadId(threadId)) {
            return true
        }
        val normalized = normalizedSender?.trim().orEmpty()
        if (normalized.isNotEmpty() && hasOutboundParticipationByThreadKey("sender:$normalized")) {
            return true
        }
        if (threadId == null || threadId <= 0L) {
            val trimmed = senderAddress?.trim().orEmpty()
            if (trimmed.isNotEmpty() && hasOutboundParticipationBySenderAddress(trimmed)) {
                return true
            }
            if (
                normalized.isNotEmpty() &&
                !normalized.equals(trimmed, ignoreCase = true) &&
                hasOutboundParticipationBySenderAddress(normalized)
            ) {
                return true
            }
        }
        return false
    }

    suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>)

    @Query(
        """
        UPDATE inbox_thread_summaries
        SET unread_count = :unreadCount,
            has_unread = CASE WHEN :unreadCount > 0 THEN 1 ELSE 0 END,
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

    suspend fun deleteByThreadKeys(threadKeys: List<String>) {
        if (threadKeys.isEmpty()) return
        val keySet = threadKeys.toHashSet()
        val remaining = getAll().filterNot { it.threadKey in keySet }
        replaceAll(remaining)
    }

    @Transaction
    suspend fun deleteByThreadKeysInChunks(threadKeys: List<String>) {
        if (threadKeys.isEmpty()) return
        for (chunk in threadKeys.chunked(BATCH_CHUNK_SIZE)) {
            deleteByThreadKeys(chunk)
        }
    }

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

@Dao
@Suppress("OptionalAbstractKeyword", "TooManyFunctions")
internal interface RoomInboxThreadSummaryDao : InboxThreadSummaryDao {
    @Upsert
    abstract suspend fun upsertAllNormalized(summaries: List<InboxThreadSummaryEntity>)

    override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) {
        if (summaries.isEmpty()) return
        upsertAllNormalized(
            summaries.map { summary ->
                val expectedHasUnread = summary.unreadCount > 0
                if (summary.hasUnread == expectedHasUnread) summary else summary.copy(hasUnread = expectedHasUnread)
            },
        )
    }

    @Query(
        """
        SELECT
            thread_id,
            sender_address,
            snippet,
            latest_message_is_mms,
            timestamp_epoch_ms
        FROM inbox_thread_summaries
        ORDER BY timestamp_epoch_ms DESC
        """,
    )
    abstract override suspend fun getDirectShareSummaries(): List<DirectShareThreadSummaryProjection>

    @Query(
        """
        SELECT
            thread_key,
            thread_id,
            latest_message_row_id,
            latest_message_is_mms,
            sender_address,
            snippet,
            timestamp_epoch_ms,
            unread_count
        FROM inbox_thread_summaries
        WHERE has_unread = 1
          AND unread_count > 0
          AND TRIM(sender_address) != ''
        ORDER BY timestamp_epoch_ms DESC, thread_key ASC
        """,
    )
    abstract override suspend fun getUnreadSummaries(): List<UnreadInboxThreadSummaryProjection>

    @Query(
        """
        SELECT
            thread_key,
            thread_id,
            latest_message_row_id,
            latest_message_is_mms,
            sender_address,
            snippet,
            timestamp_epoch_ms,
            unread_count
        FROM inbox_thread_summaries
        WHERE has_unread = 1
          AND unread_count > 0
          AND TRIM(sender_address) != ''
        ORDER BY timestamp_epoch_ms DESC, thread_key ASC
        LIMIT :limit
        """,
    )
    abstract override suspend fun getUnreadSummaries(limit: Int): List<UnreadInboxThreadSummaryProjection>

    @Query(
        """
        SELECT
            thread_key,
            thread_id,
            latest_message_row_id,
            latest_message_is_mms,
            sender_address,
            snippet,
            timestamp_epoch_ms,
            unread_count
        FROM inbox_thread_summaries
        WHERE has_unread = 1
          AND unread_count > 0
          AND TRIM(sender_address) != ''
          AND timestamp_epoch_ms <= :beforeTimestampEpochMs
          AND (
              timestamp_epoch_ms < :beforeTimestampEpochMs
              OR thread_key > :beforeThreadKey
          )
        ORDER BY timestamp_epoch_ms DESC, thread_key ASC
        LIMIT :limit
        """,
    )
    abstract override suspend fun getUnreadSummariesBefore(
        beforeTimestampEpochMs: Long,
        beforeThreadKey: String,
        limit: Int,
    ): List<UnreadInboxThreadSummaryProjection>

    @Query(
        """
        SELECT unread_count, latest_message_is_read
        FROM inbox_thread_summaries
        WHERE thread_id = :threadId
        ORDER BY timestamp_epoch_ms DESC
        LIMIT 1
        """,
    )
    abstract override suspend fun findUnreadStatusByThreadId(threadId: Long): ThreadUnreadStatusProjection?

    @Query(
        """
        SELECT unread_count, latest_message_is_read
        FROM inbox_thread_summaries
        WHERE sender_address = :senderAddress COLLATE NOCASE
        ORDER BY timestamp_epoch_ms DESC
        LIMIT 1
        """,
    )
    abstract override suspend fun findUnreadStatusBySenderAddress(senderAddress: String): ThreadUnreadStatusProjection?

    @Query(
        """
        SELECT sender_address
        FROM inbox_thread_summaries
        WHERE has_outbound_message = 1
          AND TRIM(sender_address) != ''
        UNION
        SELECT sender_address
        FROM inbox_thread_summaries
        WHERE latest_message_is_outbound = 1
          AND TRIM(sender_address) != ''
        """,
    )
    abstract override suspend fun getOutboundParticipatedSenderAddresses(): List<String>

    @Query(
        """
        SELECT sender_address
        FROM inbox_thread_summaries
        WHERE has_outbound_message = 1
          AND TRIM(sender_address) != ''
        UNION
        SELECT sender_address
        FROM inbox_thread_summaries
        WHERE latest_message_is_outbound = 1
          AND TRIM(sender_address) != ''
        """,
    )
    abstract override fun observeOutboundParticipatedSenderAddresses(): Flow<List<String>>

    @Query("DELETE FROM inbox_thread_summaries WHERE thread_key IN (:threadKeys)")
    abstract override suspend fun deleteByThreadKeys(threadKeys: List<String>)

    @Query(
        """
        SELECT EXISTS(
            SELECT 1
            FROM inbox_thread_summaries
            WHERE thread_id = :threadId
              AND (has_outbound_message = 1 OR latest_message_is_outbound = 1)
            LIMIT 1
        )
        """,
    )
    abstract override suspend fun hasOutboundParticipationByThreadId(threadId: Long): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1
            FROM inbox_thread_summaries
            WHERE thread_key = :threadKey
              AND (has_outbound_message = 1 OR latest_message_is_outbound = 1)
            LIMIT 1
        )
        """,
    )
    abstract override suspend fun hasOutboundParticipationByThreadKey(threadKey: String): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1
            FROM inbox_thread_summaries
            WHERE sender_address = :senderAddress COLLATE NOCASE
              AND (has_outbound_message = 1 OR latest_message_is_outbound = 1)
            LIMIT 1
        )
        """,
    )
    abstract override suspend fun hasOutboundParticipationBySenderAddress(senderAddress: String): Boolean
}
