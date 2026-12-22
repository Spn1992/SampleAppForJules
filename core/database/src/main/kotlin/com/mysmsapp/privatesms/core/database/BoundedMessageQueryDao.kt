package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.mysmsapp.privatesms.core.model.MessageProtocol

data class ProviderBackedSearchRow(
    @Embedded
    val meta: MessageMetaEntity,
    @ColumnInfo(name = "searchable_body")
    val searchableBody: String? = null,
)

/**
 * Bounded 100k-scale SQLite queries for `message_meta` and `message_search_fts`.
 *
 * Lives in a dedicated DAO (separate from `VaultTrashDao`) to keep hot search, retention,
 * and targeted thread/sender queries bounded by explicit `LIMIT` and keyset cursors while
 * strictly preserving `PROVIDER_BACKED` privacy isolation.
 */
@Dao
@Suppress("TooManyFunctions", "LargeClass")
interface BoundedMessageQueryDao {
    @Query(SEARCH_PROVIDER_BACKED_FTS_FOR_THREAD_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsForThreadPage(
        ftsQuery: String,
        threadId: Long,
        rawAddress: String? = null,
        normalizedAddress: String? = null,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(SEARCH_PROVIDER_BACKED_SUBSTRING_FOR_THREAD_ID_PAGE_SQL)
    suspend fun searchProviderBackedSubstringForThreadIdPage(
        likePattern: String,
        threadId: Long,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(SEARCH_PROVIDER_BACKED_SUBSTRING_FOR_ADDRESS_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedSubstringForAddressPage(
        likePattern: String,
        rawAddress: String? = null,
        normalizedAddress: String? = null,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Suppress("LongParameterList")
    suspend fun searchProviderBackedSubstringForThreadPage(
        likePattern: String,
        threadId: Long,
        rawAddress: String? = null,
        normalizedAddress: String? = null,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity> =
        if (threadId > 0L) {
            searchProviderBackedSubstringForThreadIdPage(
                likePattern = likePattern,
                threadId = threadId,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
        } else {
            searchProviderBackedSubstringForAddressPage(
                likePattern = likePattern,
                rawAddress = rawAddress,
                normalizedAddress = normalizedAddress,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
        }

    @Query(HAS_PROVIDER_BACKED_OLDER_THAN_FOR_THREAD_ID_SQL)
    suspend fun hasProviderBackedMessageOlderThanForThreadId(
        threadId: Long,
        beforeTimestampMillis: Long,
    ): Boolean

    @Query(HAS_PROVIDER_BACKED_OLDER_THAN_FOR_ADDRESS_SQL)
    suspend fun hasProviderBackedMessageOlderThanForAddress(
        rawAddress: String?,
        normalizedAddress: String?,
        beforeTimestampMillis: Long,
    ): Boolean

    @Query(
        """
        UPDATE message_meta
        SET attachment_count = :attachmentCount,
            mms_photo_count = :mmsPhotoCount,
            preview_summary = :previewSummary,
            updated_at_millis = :updatedAtMillis
        WHERE message_meta_id = :messageMetaId
          AND storage_state = 'PROVIDER_BACKED'
        """,
    )
    suspend fun updateProviderBackedMmsMetadata(
        messageMetaId: Long,
        attachmentCount: Int,
        mmsPhotoCount: Int,
        previewSummary: String,
        updatedAtMillis: Long,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFtsEntry(entry: MessageSearchFtsEntity)

    @Query("DELETE FROM message_meta WHERE message_meta_id = :messageMetaId AND storage_state = 'PROVIDER_BACKED'")
    suspend fun deleteProviderBackedMessageMetaById(messageMetaId: Long)

    @Query("DELETE FROM message_search_fts WHERE rowid = :messageMetaId")
    suspend fun deleteFtsEntryById(messageMetaId: Long)

    @Transaction
    @Suppress("LongParameterList")
    suspend fun updateProviderBackedMmsMetaAndFts(
        messageMetaId: Long,
        attachmentCount: Int,
        mmsPhotoCount: Int,
        previewSummary: String,
        senderAddress: String,
        displayTitle: String,
        searchableBody: String,
        updatedAtMillis: Long,
    ) {
        updateProviderBackedMmsMetadata(
            messageMetaId = messageMetaId,
            attachmentCount = attachmentCount,
            mmsPhotoCount = mmsPhotoCount,
            previewSummary = previewSummary,
            updatedAtMillis = updatedAtMillis,
        )
        upsertFtsEntry(
            MessageSearchFtsEntity(
                rowId = messageMetaId,
                senderAddress = senderAddress,
                displayTitle = displayTitle,
                searchableBody = searchableBody,
            ),
        )
    }

    @Transaction
    suspend fun deleteProviderBackedMmsMetaAndFts(messageMetaId: Long) {
        deleteProviderBackedMessageMetaById(messageMetaId)
        deleteFtsEntryById(messageMetaId)
    }

    @Query(SEARCH_PROVIDER_BACKED_FTS_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsPage(
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        category: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(QUERY_PROVIDER_BACKED_FILTERED_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedFilteredPage(
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        category: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(SEARCH_PROVIDER_BACKED_FTS_WITH_BODY_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsWithBodyPage(
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_FILTERED_WITH_BODY_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedFilteredWithBodyPage(
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query("SELECT message_id FROM starred_messages ORDER BY starred_at_epoch_millis DESC")
    suspend fun getStarredCanonicalMessageIds(): List<String>

    @Query(GET_PROVIDER_BACKED_BY_PROTOCOL_AND_PROVIDER_IDS_SQL)
    suspend fun getProviderBackedByProtocolAndProviderIdsChunk(
        protocol: MessageProtocol,
        providerIds: List<Long>,
    ): List<MessageMetaEntity>

    suspend fun getProviderBackedByProtocolAndProviderIds(
        protocol: MessageProtocol,
        providerIds: List<Long>,
    ): List<MessageMetaEntity> {
        if (providerIds.isEmpty()) return emptyList()
        val distinctIds = providerIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CHUNK_SIZE) {
            return getProviderBackedByProtocolAndProviderIdsChunk(protocol, distinctIds)
        }
        return distinctIds
            .chunked(SQLITE_IN_CHUNK_SIZE)
            .flatMap { chunk -> getProviderBackedByProtocolAndProviderIdsChunk(protocol, chunk) }
            .sortedWith(compareByDescending<MessageMetaEntity> { it.timestampMillis }.thenByDescending { it.messageMetaId })
    }

    @Query(GET_PROVIDER_BACKED_WITH_BODY_BY_PROTOCOL_AND_PROVIDER_IDS_SQL)
    suspend fun getProviderBackedWithBodyByProtocolAndProviderIdsChunk(
        protocol: MessageProtocol,
        providerIds: List<Long>,
    ): List<ProviderBackedSearchRow>

    suspend fun getProviderBackedWithBodyByProtocolAndProviderIds(
        protocol: MessageProtocol,
        providerIds: List<Long>,
    ): List<ProviderBackedSearchRow> {
        if (providerIds.isEmpty()) return emptyList()
        val distinctIds = providerIds.distinct()
        if (distinctIds.size <= SQLITE_IN_CHUNK_SIZE) {
            return getProviderBackedWithBodyByProtocolAndProviderIdsChunk(protocol, distinctIds)
        }
        return distinctIds
            .chunked(SQLITE_IN_CHUNK_SIZE)
            .flatMap { chunk -> getProviderBackedWithBodyByProtocolAndProviderIdsChunk(protocol, chunk) }
            .sortedWith(
                compareByDescending<ProviderBackedSearchRow> { it.meta.timestampMillis }
                    .thenByDescending { it.meta.messageMetaId },
            )
    }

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

    @Query(GET_AUDIT_MESSAGE_IDS_BY_WINNING_RULE_IDS_PAGE_SQL)
    suspend fun getAuditMessageIdsByWinningRuleIdsPage(
        winningRuleIds: List<String>,
        afterMessageId: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<String>

    @Query(GET_PASSBOOK_SMS_MATCHING_BODY_PAGE_SQL)
    suspend fun getPassbookSmsMatchingBodyPage(
        likePattern: String,
        afterSmsId: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<SmsMessageMetaEntity>

    @Query(GET_PROVIDER_BACKED_SMS_FTS_EXCLUDING_PASSBOOK_PAGE_SQL)
    suspend fun getProviderBackedSmsFtsPageExcludingPassbook(
        ftsQuery: String,
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(GET_PROVIDER_BACKED_SMS_SUBSTRING_EXCLUDING_PASSBOOK_PAGE_SQL)
    suspend fun getProviderBackedSmsSubstringPageExcludingPassbook(
        likePattern: String,
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(GET_PROVIDER_BACKED_SMS_EXCLUDING_PASSBOOK_PAGE_SQL)
    suspend fun getProviderBackedSmsPageExcludingPassbook(
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(GET_PROVIDER_BACKED_BY_THREAD_IDS_SQL)
    suspend fun getProviderBackedByThreadIds(threadIds: List<Long>): List<MessageMetaEntity>

    @Query(GET_PROVIDER_BACKED_BY_ADDRESS_SQL)
    suspend fun getProviderBackedByAddress(address: String): List<MessageMetaEntity>

    @Query(
        """
        SELECT * FROM inbox_thread_summaries
        ORDER BY timestamp_epoch_ms DESC, thread_key ASC
        LIMIT :limit
        """,
    )
    suspend fun getInboxThreadSummariesFirstPage(limit: Int = DEFAULT_PAGE_LIMIT): List<InboxThreadSummaryEntity>

    @Query(
        """
        SELECT * FROM inbox_thread_summaries
        WHERE timestamp_epoch_ms <= :cursorTimestampEpochMs
          AND (
              timestamp_epoch_ms < :cursorTimestampEpochMs
              OR thread_key > :cursorThreadKey
          )
        ORDER BY timestamp_epoch_ms DESC, thread_key ASC
        LIMIT :limit
        """,
    )
    suspend fun getInboxThreadSummariesPageAfterCursor(
        cursorTimestampEpochMs: Long,
        cursorThreadKey: String,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<InboxThreadSummaryEntity>

    suspend fun getInboxThreadSummariesPage(
        cursorTimestampEpochMs: Long? = null,
        cursorThreadKey: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<InboxThreadSummaryEntity> =
        if (cursorTimestampEpochMs == null) {
            getInboxThreadSummariesFirstPage(limit = limit)
        } else {
            getInboxThreadSummariesPageAfterCursor(
                cursorTimestampEpochMs = cursorTimestampEpochMs,
                cursorThreadKey = cursorThreadKey,
                limit = limit,
            )
        }

    companion object {
        const val DEFAULT_PAGE_LIMIT = 200
        private const val SQLITE_IN_CHUNK_SIZE = 500
        val EMPTY_SUB_ID_SENTINEL: List<Int> = listOf(-1)

        fun buildEscapedLikePattern(rawQuery: String): String {
            val sb = StringBuilder(rawQuery.length + 8)
            sb.append('%')
            for (ch in rawQuery) {
                when (ch) {
                    '\\', '%', '_' -> {
                        sb.append('\\')
                        sb.append(ch)
                    }
                    else -> sb.append(ch)
                }
            }
            sb.append('%')
            return sb.toString()
        }

        internal const val GET_PROVIDER_BACKED_BY_PROTOCOL_AND_PROVIDER_IDS_SQL =
            """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND protocol = :protocol
          AND provider_message_id IN (:providerIds)
        ORDER BY +timestamp_millis DESC, message_meta_id DESC
        """

        internal const val GET_PROVIDER_BACKED_WITH_BODY_BY_PROTOCOL_AND_PROVIDER_IDS_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.protocol = :protocol
          AND m.provider_message_id IN (:providerIds)
        ORDER BY +m.timestamp_millis DESC, m.message_meta_id DESC
        """

        internal const val GET_PROVIDER_BACKED_BY_THREAD_IDS_SQL =
            """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND thread_id IN (:threadIds)
        ORDER BY +timestamp_millis DESC, message_meta_id DESC
        """

        internal const val GET_PROVIDER_BACKED_BY_ADDRESS_SQL =
            """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND address = :address COLLATE NOCASE
        ORDER BY +timestamp_millis DESC, message_meta_id DESC
        """

        internal const val HAS_PROVIDER_BACKED_OLDER_THAN_FOR_THREAD_ID_SQL =
            """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE thread_id = :threadId
              AND storage_state = 'PROVIDER_BACKED'
              AND +timestamp_millis < :beforeTimestampMillis
        )
        """

        internal const val HAS_PROVIDER_BACKED_OLDER_THAN_FOR_ADDRESS_SQL =
            """
        SELECT EXISTS(
            SELECT 1 FROM message_meta
            WHERE storage_state = 'PROVIDER_BACKED'
              AND timestamp_millis < :beforeTimestampMillis
              AND (
                  (:rawAddress IS NOT NULL AND address = :rawAddress COLLATE NOCASE)
                  OR (
                      :normalizedAddress IS NOT NULL
                      AND (
                          address = :normalizedAddress COLLATE NOCASE
                          OR REPLACE(REPLACE(REPLACE(REPLACE(TRIM(address), ' ', ''), '-', ''), '(', ''), ')', '') = :normalizedAddress COLLATE NOCASE
                      )
                  )
              )
        )
        """

        internal const val SEARCH_PROVIDER_BACKED_SUBSTRING_FOR_THREAD_ID_PAGE_SQL =
            """
        SELECT m.*
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.thread_id = :threadId
          AND m.storage_state = 'PROVIDER_BACKED'
          AND COALESCE(fts.searchable_body, m.preview_summary) LIKE :likePattern ESCAPE '\' COLLATE NOCASE
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis < :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id < :cursorMessageMetaId)
          )
        ORDER BY +m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
        """

        internal const val SEARCH_PROVIDER_BACKED_SUBSTRING_FOR_ADDRESS_PAGE_SQL =
            """
        SELECT m.*
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND (
              (:rawAddress IS NOT NULL AND m.address = :rawAddress COLLATE NOCASE)
              OR (
                  :normalizedAddress IS NOT NULL
                  AND (
                      m.address = :normalizedAddress COLLATE NOCASE
                      OR REPLACE(REPLACE(REPLACE(REPLACE(TRIM(m.address), ' ', ''), '-', ''), '(', ''), ')', '') = :normalizedAddress COLLATE NOCASE
                  )
              )
          )
          AND COALESCE(fts.searchable_body, m.preview_summary) LIKE :likePattern ESCAPE '\' COLLATE NOCASE
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis < :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id < :cursorMessageMetaId)
          )
        ORDER BY +m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
        """

        internal const val SEARCH_PROVIDER_BACKED_FTS_FOR_THREAD_PAGE_SQL =
            """
        SELECT m.* FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND (
              (:threadId > 0 AND m.thread_id = :threadId)
              OR (
                  :threadId <= 0
                  AND (
                      (:rawAddress IS NOT NULL AND m.address = :rawAddress COLLATE NOCASE)
                      OR (
                          :normalizedAddress IS NOT NULL
                          AND (
                              m.address = :normalizedAddress COLLATE NOCASE
                              OR REPLACE(REPLACE(REPLACE(REPLACE(TRIM(m.address), ' ', ''), '-', ''), '(', ''), ')', '') = :normalizedAddress COLLATE NOCASE
                          )
                      )
                  )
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

        private const val EFFECTIVE_CATEGORY_FILTER_SQL =
            """
          AND (
              :category IS NULL
              OR COALESCE(
                  (
                      SELECT o.targetCategory FROM single_message_overrides AS o
                      WHERE o.messageId = CASE m.protocol
                          WHEN 'SMS' THEN 'sms:' || m.provider_message_id
                          WHEN 'MMS' THEN 'mms:' || m.provider_message_id
                          ELSE ''
                      END
                      LIMIT 1
                  ),
                  (
                      SELECT a.category FROM classification_audit_records AS a
                      WHERE a.messageId = CASE m.protocol
                          WHEN 'SMS' THEN 'sms:' || m.provider_message_id
                          WHEN 'MMS' THEN 'mms:' || m.provider_message_id
                          ELSE ''
                      END
                      LIMIT 1
                  )
              ) = :category
          )
            """

        internal const val SEARCH_PROVIDER_BACKED_FTS_PAGE_SQL =
            """
        SELECT m.* FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (:maxTimestampMillis IS NULL OR m.timestamp_millis <= :maxTimestampMillis)
          AND (
              :simSlot IS NULL
              OR m.sim_slot = :simSlot
              OR (
                  :hasFallbackSubIds = 1
                  AND (m.sim_slot IS NULL OR m.sim_slot <= 0)
                  AND m.subscription_id IN (:fallbackSubIds)
              )
          )
          AND (:attachmentsOnly = 0 OR m.attachment_count > 0 OR m.mms_photo_count > 0)
          AND (:imagesOnly = 0 OR m.mms_photo_count > 0)
          AND (:unreadOnly = 0 OR m.is_read = 0)
          AND (
              :contactFilterPattern IS NULL
              OR m.display_title LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
              OR m.address LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
          )
$EFFECTIVE_CATEGORY_FILTER_SQL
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

        internal const val QUERY_PROVIDER_BACKED_FILTERED_PAGE_SQL =
            """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (:maxTimestampMillis IS NULL OR m.timestamp_millis <= :maxTimestampMillis)
          AND (
              :simSlot IS NULL
              OR m.sim_slot = :simSlot
              OR (
                  :hasFallbackSubIds = 1
                  AND (m.sim_slot IS NULL OR m.sim_slot <= 0)
                  AND m.subscription_id IN (:fallbackSubIds)
              )
          )
          AND (:attachmentsOnly = 0 OR m.attachment_count > 0 OR m.mms_photo_count > 0)
          AND (:imagesOnly = 0 OR m.mms_photo_count > 0)
          AND (:unreadOnly = 0 OR m.is_read = 0)
          AND (
              :contactFilterPattern IS NULL
              OR m.display_title LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
              OR m.address LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
          )
$EFFECTIVE_CATEGORY_FILTER_SQL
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

        internal const val SEARCH_PROVIDER_BACKED_FTS_WITH_BODY_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (:maxTimestampMillis IS NULL OR m.timestamp_millis <= :maxTimestampMillis)
          AND (
              :simSlot IS NULL
              OR m.sim_slot = :simSlot
              OR (
                  :hasFallbackSubIds = 1
                  AND (m.sim_slot IS NULL OR m.sim_slot <= 0)
                  AND m.subscription_id IN (:fallbackSubIds)
              )
          )
          AND (:attachmentsOnly = 0 OR m.attachment_count > 0 OR m.mms_photo_count > 0)
          AND (:imagesOnly = 0 OR m.mms_photo_count > 0)
          AND (:unreadOnly = 0 OR m.is_read = 0)
          AND (
              :contactFilterPattern IS NULL
              OR m.display_title LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
              OR m.address LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
          )
          AND (
              :amountOnly = 0
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%₹%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%rs%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%inr%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%$%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%€%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%£%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%rupees%'
          )
          AND (
              :linksOnly = 0
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%://%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%www.%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.com%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.in%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.org%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.net%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.io%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.app%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.me%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.ly%'
          )
$EFFECTIVE_CATEGORY_FILTER_SQL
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

        internal const val QUERY_PROVIDER_BACKED_FILTERED_WITH_BODY_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (:maxTimestampMillis IS NULL OR m.timestamp_millis <= :maxTimestampMillis)
          AND (
              :simSlot IS NULL
              OR m.sim_slot = :simSlot
              OR (
                  :hasFallbackSubIds = 1
                  AND (m.sim_slot IS NULL OR m.sim_slot <= 0)
                  AND m.subscription_id IN (:fallbackSubIds)
              )
          )
          AND (:attachmentsOnly = 0 OR m.attachment_count > 0 OR m.mms_photo_count > 0)
          AND (:imagesOnly = 0 OR m.mms_photo_count > 0)
          AND (:unreadOnly = 0 OR m.is_read = 0)
          AND (
              :contactFilterPattern IS NULL
              OR m.display_title LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
              OR m.address LIKE :contactFilterPattern ESCAPE '\' COLLATE NOCASE
          )
          AND (
              :amountOnly = 0
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%₹%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%rs%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%inr%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%$%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%€%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%£%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%rupees%'
          )
          AND (
              :linksOnly = 0
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%://%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%www.%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.com%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.in%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.org%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.net%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.io%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.app%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.me%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%.ly%'
          )
$EFFECTIVE_CATEGORY_FILTER_SQL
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

        internal const val GET_AUDIT_MESSAGE_IDS_BY_WINNING_RULE_IDS_PAGE_SQL =
            """
        SELECT messageId
        FROM classification_audit_records
        WHERE winningRuleId IN (:winningRuleIds)
          AND messageId > :afterMessageId
        ORDER BY messageId ASC
        LIMIT :limit
        """

        internal const val GET_PASSBOOK_SMS_MATCHING_BODY_PAGE_SQL =
            """
        SELECT *
        FROM sms_message_meta
        WHERE previewBody LIKE :likePattern ESCAPE '\' COLLATE NOCASE
          AND smsId > :afterSmsId
        ORDER BY smsId ASC
        LIMIT :limit
        """

        internal const val GET_PROVIDER_BACKED_SMS_FTS_EXCLUDING_PASSBOOK_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE fts.searchable_body MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND m.protocol = 'SMS'
          AND m.provider_message_id IS NOT NULL
          AND m.message_meta_id > :afterMessageMetaId
          AND NOT EXISTS (
              SELECT 1 FROM sms_message_meta AS s
              WHERE s.smsId = 'sms:' || m.provider_message_id
          )
        ORDER BY m.message_meta_id ASC
        LIMIT :limit
        """

        internal const val GET_PROVIDER_BACKED_SMS_SUBSTRING_EXCLUDING_PASSBOOK_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.protocol = 'SMS'
          AND m.provider_message_id IS NOT NULL
          AND m.message_meta_id > :afterMessageMetaId
          AND NOT EXISTS (
              SELECT 1 FROM sms_message_meta AS s
              WHERE s.smsId = 'sms:' || m.provider_message_id
          )
          AND COALESCE(fts.searchable_body, m.preview_summary) LIKE :likePattern ESCAPE '\' COLLATE NOCASE
        ORDER BY m.message_meta_id ASC
        LIMIT :limit
        """

        internal const val GET_PROVIDER_BACKED_SMS_EXCLUDING_PASSBOOK_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.protocol = 'SMS'
          AND m.provider_message_id IS NOT NULL
          AND m.message_meta_id > :afterMessageMetaId
          AND NOT EXISTS (
              SELECT 1 FROM sms_message_meta AS s
              WHERE s.smsId = 'sms:' || m.provider_message_id
          )
        ORDER BY m.message_meta_id ASC
        LIMIT :limit
        """
    }
}
