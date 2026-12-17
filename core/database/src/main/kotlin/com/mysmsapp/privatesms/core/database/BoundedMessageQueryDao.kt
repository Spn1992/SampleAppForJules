package com.mysmsapp.privatesms.core.database

import androidx.room.Dao
import androidx.room.Query
import com.mysmsapp.privatesms.core.model.MessageStorageState

/**
 * Bounded 100k-scale SQLite queries for `message_meta` and `message_search_fts`.
 *
 * Lives in a dedicated DAO (separate from `VaultTrashDao`) to keep hot search, retention,
 * and targeted thread/sender queries bounded by explicit `LIMIT` and keyset cursors while
 * strictly preserving `PROVIDER_BACKED` privacy isolation.
 */
@Dao
interface BoundedMessageQueryDao {
    @Query(SEARCH_PROVIDER_BACKED_FTS_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsPage(
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        attachmentsOnly: Boolean = false,
        category: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(
        """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (
              :simSlot IS NULL
              OR m.sim_slot = :simSlot
              OR (
                  :hasFallbackSubIds = 1
                  AND (m.sim_slot IS NULL OR m.sim_slot <= 0)
                  AND m.subscription_id IN (:fallbackSubIds)
              )
          )
          AND (:attachmentsOnly = 0 OR m.protocol = 'MMS' OR m.attachment_count > 0 OR m.mms_photo_count > 0)
          AND (
              :category IS NULL OR EXISTS (
                  SELECT 1 FROM classification_audit_records AS a
                  WHERE a.category = :category
                    AND a.messageId = CASE m.protocol
                        WHEN 'SMS' THEN 'sms:' || m.provider_message_id
                        WHEN 'MMS' THEN 'mms:' || m.provider_message_id
                        ELSE ''
                    END
              )
          )
          AND (
              :starredOnly = 0 OR EXISTS (
                  SELECT 1 FROM starred_messages AS s
                  WHERE s.message_id = CASE m.protocol
                      WHEN 'SMS' THEN 'sms:' || m.provider_message_id
                      WHEN 'MMS' THEN 'mms:' || m.provider_message_id
                      ELSE ''
                  END
              )
          )
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis < :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id < :cursorMessageMetaId)
          )
        ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
        """,
    )
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedFilteredPage(
        minTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        attachmentsOnly: Boolean = false,
        category: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND message_meta_id > :afterMessageMetaId
        ORDER BY message_meta_id ASC
        LIMIT :limit
        """,
    )
    suspend fun getProviderBackedPageById(
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND thread_id IN (:threadIds)
        ORDER BY timestamp_millis DESC, message_meta_id DESC
        """,
    )
    suspend fun getProviderBackedByThreadIds(threadIds: List<Long>): List<MessageMetaEntity>

    @Query(
        """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND address = :address COLLATE NOCASE
        ORDER BY timestamp_millis DESC, message_meta_id DESC
        """,
    )
    suspend fun getProviderBackedByAddress(address: String): List<MessageMetaEntity>

    @Query("SELECT COUNT(*) FROM message_meta WHERE storage_state = :state")
    suspend fun countByStorageState(state: MessageStorageState): Int

    @Query("SELECT EXISTS(SELECT 1 FROM message_meta WHERE storage_state = :state LIMIT 1)")
    suspend fun existsByStorageState(state: MessageStorageState): Boolean

    companion object {
        const val DEFAULT_PAGE_LIMIT = 200
        val EMPTY_SUB_ID_SENTINEL: List<Int> = listOf(-1)

        internal const val SEARCH_PROVIDER_BACKED_FTS_PAGE_SQL =
            """
        SELECT m.* FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (
              :simSlot IS NULL
              OR m.sim_slot = :simSlot
              OR (
                  :hasFallbackSubIds = 1
                  AND (m.sim_slot IS NULL OR m.sim_slot <= 0)
                  AND m.subscription_id IN (:fallbackSubIds)
              )
          )
          AND (:attachmentsOnly = 0 OR m.protocol = 'MMS' OR m.attachment_count > 0 OR m.mms_photo_count > 0)
          AND (
              :category IS NULL OR EXISTS (
                  SELECT 1 FROM classification_audit_records AS a
                  WHERE a.category = :category
                    AND a.messageId = CASE m.protocol
                        WHEN 'SMS' THEN 'sms:' || m.provider_message_id
                        WHEN 'MMS' THEN 'mms:' || m.provider_message_id
                        ELSE ''
                    END
              )
          )
          AND (
              :starredOnly = 0 OR EXISTS (
                  SELECT 1 FROM starred_messages AS s
                  WHERE s.message_id = CASE m.protocol
                      WHEN 'SMS' THEN 'sms:' || m.provider_message_id
                      WHEN 'MMS' THEN 'mms:' || m.provider_message_id
                      ELSE ''
                  END
              )
          )
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis < :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id < :cursorMessageMetaId)
          )
        ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
        """
    }
}
