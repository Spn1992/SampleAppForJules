package com.mysmsapp.privatesms.core.database

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Projection representing the latest indexed message per conversation thread with aggregated badges.
 */
data class IndexedThreadRow(
    val threadKey: String,
    val threadId: Long,
    val messageId: String,
    val senderAddress: String,
    val body: String,
    val isMms: Boolean,
    val mmsDownloadState: String,
    val timestampEpochMs: Long,
    val subId: Int,
    val category: String,
    val unreadCount: Int,
    val hasOtp: Boolean,
    val hasPassbook: Boolean,
    val hasTravel: Boolean,
    val scamLabel: String?,
    val isStarred: Boolean,
)

@Dao
interface IndexedMessageDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessages(messages: List<IndexedMessageEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: IndexedMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStamps(stamps: List<MessageExtractorStampEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(checkpoint: IndexingCheckpointEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOtps(otps: List<ExtractedOtpEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReminders(reminders: List<GeneralSmartReminderEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMoveRule(rule: ScopedMoveRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSingleOverride(override: SingleMessageOverrideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPassbookOverride(override: PipelinePassbookOverrideEntity)

    @Query("DELETE FROM extracted_otps WHERE messageId = :messageId")
    suspend fun deleteOtpForMessage(messageId: String)

    @Query("DELETE FROM general_smart_reminders WHERE sourceSmsId = :sourceSmsId")
    suspend fun deleteRemindersForSourceMessage(sourceSmsId: String)

    @Query("DELETE FROM scoped_move_rules WHERE ruleId = :ruleId")
    suspend fun deleteMoveRuleById(ruleId: String)

    @Query("SELECT * FROM indexing_checkpoints WHERE checkpointId = :id LIMIT 1")
    suspend fun getCheckpointSync(id: String = IndexingCheckpointEntity.PRIMARY_CHECKPOINT_ID): IndexingCheckpointEntity?

    @Query("SELECT * FROM indexing_checkpoints WHERE checkpointId = :id LIMIT 1")
    fun observeCheckpoint(id: String = IndexingCheckpointEntity.PRIMARY_CHECKPOINT_ID): Flow<IndexingCheckpointEntity?>

    @Query(
        """
        SELECT m.threadKey, m.threadId, m.messageId, m.senderAddress, m.body,
               m.isMms, m.mmsDownloadState, m.timestampEpochMs, m.subId, m.category,
               (SELECT COUNT(*) FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.isRead = 0) AS unreadCount,
               (SELECT MAX(CASE WHEN u.hasOtp = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasOtp,
               (SELECT MAX(CASE WHEN u.hasPassbook = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasPassbook,
               (SELECT MAX(CASE WHEN u.hasTravel = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasTravel,
               (SELECT u.scamLabel FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.scamLabel IS NOT NULL ORDER BY u.timestampEpochMs DESC LIMIT 1) AS scamLabel,
               (SELECT MAX(CASE WHEN u.isStarred = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS isStarred
        FROM indexed_messages m
        INNER JOIN (
            SELECT threadKey, MAX(timestampEpochMs) AS maxTs, MAX(rowid) AS maxRowId
            FROM indexed_messages
            GROUP BY threadKey
        ) latest ON m.threadKey = latest.threadKey AND m.timestampEpochMs = latest.maxTs AND m.rowid = latest.maxRowId
        ORDER BY m.timestampEpochMs DESC, m.rowid DESC
        """,
    )
    fun pagingAllThreads(): PagingSource<Int, IndexedThreadRow>

    @Query(
        """
        SELECT m.threadKey, m.threadId, m.messageId, m.senderAddress, m.body,
               m.isMms, m.mmsDownloadState, m.timestampEpochMs, m.subId, m.category,
               (SELECT COUNT(*) FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.isRead = 0) AS unreadCount,
               (SELECT MAX(CASE WHEN u.hasOtp = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasOtp,
               (SELECT MAX(CASE WHEN u.hasPassbook = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasPassbook,
               (SELECT MAX(CASE WHEN u.hasTravel = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasTravel,
               (SELECT u.scamLabel FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.scamLabel IS NOT NULL ORDER BY u.timestampEpochMs DESC LIMIT 1) AS scamLabel,
               (SELECT MAX(CASE WHEN u.isStarred = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS isStarred
        FROM indexed_messages m
        INNER JOIN (
            SELECT threadKey, MAX(timestampEpochMs) AS maxTs, MAX(rowid) AS maxRowId
            FROM indexed_messages
            GROUP BY threadKey
        ) latest ON m.threadKey = latest.threadKey AND m.timestampEpochMs = latest.maxTs AND m.rowid = latest.maxRowId
        WHERE m.category = :category
        ORDER BY m.timestampEpochMs DESC, m.rowid DESC
        """,
    )
    fun pagingThreadsByCategory(category: String): PagingSource<Int, IndexedThreadRow>

    @Query(
        """
        SELECT m.threadKey, m.threadId, m.messageId, m.senderAddress, m.body,
               m.isMms, m.mmsDownloadState, m.timestampEpochMs, m.subId, m.category,
               (SELECT COUNT(*) FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.isRead = 0) AS unreadCount,
               (SELECT MAX(CASE WHEN u.hasOtp = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasOtp,
               (SELECT MAX(CASE WHEN u.hasPassbook = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasPassbook,
               (SELECT MAX(CASE WHEN u.hasTravel = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasTravel,
               (SELECT u.scamLabel FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.scamLabel IS NOT NULL ORDER BY u.timestampEpochMs DESC LIMIT 1) AS scamLabel,
               (SELECT MAX(CASE WHEN u.isStarred = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS isStarred
        FROM indexed_messages m
        INNER JOIN (
            SELECT threadKey, MAX(timestampEpochMs) AS maxTs, MAX(rowid) AS maxRowId
            FROM indexed_messages
            GROUP BY threadKey
        ) latest ON m.threadKey = latest.threadKey AND m.timestampEpochMs = latest.maxTs AND m.rowid = latest.maxRowId
        WHERE m.category IN ('PERSONAL', 'GENERAL')
        ORDER BY m.timestampEpochMs DESC, m.rowid DESC
        """,
    )
    fun pagingPersonalThreads(): PagingSource<Int, IndexedThreadRow>

    @Query(
        """
        SELECT m.threadKey, m.threadId, m.messageId, m.senderAddress, m.body,
               m.isMms, m.mmsDownloadState, m.timestampEpochMs, m.subId, m.category,
               (SELECT COUNT(*) FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.isRead = 0) AS unreadCount,
               (SELECT MAX(CASE WHEN u.hasOtp = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasOtp,
               (SELECT MAX(CASE WHEN u.hasPassbook = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasPassbook,
               (SELECT MAX(CASE WHEN u.hasTravel = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS hasTravel,
               (SELECT u.scamLabel FROM indexed_messages u WHERE u.threadKey = m.threadKey AND u.scamLabel IS NOT NULL ORDER BY u.timestampEpochMs DESC LIMIT 1) AS scamLabel,
               (SELECT MAX(CASE WHEN u.isStarred = 1 THEN 1 ELSE 0 END) FROM indexed_messages u WHERE u.threadKey = m.threadKey) AS isStarred
        FROM indexed_messages m
        INNER JOIN (
            SELECT threadKey, MAX(timestampEpochMs) AS maxTs, MAX(rowid) AS maxRowId
            FROM indexed_messages
            GROUP BY threadKey
        ) latest ON m.threadKey = latest.threadKey AND m.timestampEpochMs = latest.maxTs AND m.rowid = latest.maxRowId
        WHERE m.isStarred = 1
        ORDER BY m.timestampEpochMs DESC, m.rowid DESC
        """,
    )
    fun pagingStarredThreads(): PagingSource<Int, IndexedThreadRow>

    @Query(
        """
        SELECT m.* FROM indexed_messages m
        JOIN indexed_messages_fts fts ON m.rowid = fts.docid
        WHERE indexed_messages_fts MATCH :ftsQuery
        ORDER BY m.timestampEpochMs DESC
        """,
    )
    fun pagingSearchFts(ftsQuery: String): PagingSource<Int, IndexedMessageEntity>

    @Query("SELECT * FROM indexed_messages WHERE visibleInAllMessages = 1 ORDER BY timestampEpochMs DESC")
    fun pagingAllMessages(): PagingSource<Int, IndexedMessageEntity>

    @Query("SELECT * FROM indexed_messages WHERE visibleInAllMessages = 1 ORDER BY timestampEpochMs DESC")
    fun observeAllMessages(): Flow<List<IndexedMessageEntity>>

    @Query("SELECT * FROM indexed_messages WHERE threadKey = :threadKey ORDER BY timestampEpochMs ASC")
    fun observeThreadMessages(threadKey: String): Flow<List<IndexedMessageEntity>>

    @Query("SELECT * FROM indexed_messages WHERE threadKey = :threadKey ORDER BY timestampEpochMs ASC")
    suspend fun getThreadMessagesSync(threadKey: String): List<IndexedMessageEntity>

    @Query("SELECT * FROM extracted_otps WHERE timestampEpochMs >= :sinceEpochMs ORDER BY timestampEpochMs DESC LIMIT 10")
    fun observeRecentOtps(sinceEpochMs: Long): Flow<List<ExtractedOtpEntity>>

    @Query("SELECT * FROM extracted_otps ORDER BY timestampEpochMs DESC")
    suspend fun getAllOtpsSync(): List<ExtractedOtpEntity>

    @Query("SELECT * FROM general_smart_reminders ORDER BY dueAtEpochMillis ASC")
    fun observeAllReminders(): Flow<List<GeneralSmartReminderEntity>>

    @Query("SELECT * FROM general_smart_reminders ORDER BY dueAtEpochMillis ASC")
    suspend fun getAllRemindersSync(): List<GeneralSmartReminderEntity>

    @Query("SELECT * FROM scoped_move_rules ORDER BY updatedAtEpochMs DESC")
    suspend fun getAllMoveRulesSync(): List<ScopedMoveRuleEntity>

    @Query("SELECT * FROM scoped_move_rules ORDER BY updatedAtEpochMs DESC")
    fun observeAllMoveRules(): Flow<List<ScopedMoveRuleEntity>>

    @Query("SELECT * FROM single_message_overrides")
    suspend fun getAllSingleOverridesSync(): List<SingleMessageOverrideEntity>

    @Query("SELECT * FROM pipeline_passbook_overrides")
    fun observePassbookOverrides(): Flow<List<PipelinePassbookOverrideEntity>>

    @Query("SELECT * FROM pipeline_passbook_overrides")
    suspend fun getAllPassbookOverridesSync(): List<PipelinePassbookOverrideEntity>

    @Query("SELECT * FROM message_extractor_stamps WHERE messageId = :messageId")
    suspend fun getStampsForMessageSync(messageId: String): List<MessageExtractorStampEntity>

    @Query(
        """
        SELECT m.* FROM indexed_messages m
        LEFT JOIN message_extractor_stamps s
            ON m.messageId = s.messageId AND s.pluginId = :pluginId
        WHERE s.rulePackVersion IS NULL OR s.rulePackVersion != :targetVersion
        ORDER BY m.rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun getMessagesNeedingReindex(
        pluginId: String,
        targetVersion: String,
        limit: Int,
    ): List<IndexedMessageEntity>

    @Query("SELECT COUNT(*) FROM indexed_messages WHERE visibleInAllMessages = 1")
    suspend fun countAllMessagesSync(): Int

    @Transaction
    suspend fun persistIndexedBatch(
        messages: List<IndexedMessageEntity>,
        stamps: List<MessageExtractorStampEntity>,
        otps: List<ExtractedOtpEntity>,
        reminders: List<GeneralSmartReminderEntity>,
        checkpoint: IndexingCheckpointEntity,
    ) {
        if (messages.isNotEmpty()) upsertMessages(messages)
        if (stamps.isNotEmpty()) upsertStamps(stamps)
        if (otps.isNotEmpty()) upsertOtps(otps)
        if (reminders.isNotEmpty()) upsertReminders(reminders)
        upsertCheckpoint(checkpoint)
    }
}
