package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import com.mysmsapp.privatesms.core.model.MessageProtocol

data class ProviderBackedSearchRow(
    @Embedded
    val meta: MessageMetaEntity,
    @ColumnInfo(name = "searchable_body")
    val searchableBody: String? = null,
)

data class ProviderBackedConversationSearchRow(
    @Embedded
    val representative: MessageMetaEntity,
    @ColumnInfo(name = "match_count")
    val matchCount: Int,
    @ColumnInfo(name = "group_timestamp_millis")
    val groupTimestampMillis: Long,
)

data class ProviderBackedThreadMatchCount(
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "match_count")
    val matchCount: Int,
)

data class ProviderBackedThreadIdProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
)

data class ProviderBackedAddressIdProjection(
    @ColumnInfo(name = "message_meta_id")
    val messageMetaId: Long,
    @ColumnInfo(name = "address")
    val address: String,
)

data class ProviderBackedRecentSenderProjection(
    @ColumnInfo(name = "thread_id")
    val threadId: Long,
    @ColumnInfo(name = "address")
    val address: String,
    @ColumnInfo(name = "normalized_address")
    val normalizedAddress: String,
    @ColumnInfo(name = "display_title")
    val displayTitle: String,
    @ColumnInfo(name = "latest_timestamp_millis")
    val latestTimestampMillis: Long,
)

data class ProviderBackedMmsReconciliationUpdate(
    val messageMetaId: Long,
    val attachmentCount: Int,
    val mmsPhotoCount: Int,
    val previewSummary: String,
    val senderAddress: String,
    val displayTitle: String,
    val searchableBody: String,
    val updatedAtMillis: Long,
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
    @Query(QUERY_RECENT_PROVIDER_BACKED_SENDERS_SQL)
    @Suppress("LongParameterList")
    suspend fun getRecentProviderBackedSenders(
        contactLikePattern: String? = null,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        scanLimit: Int = DEFAULT_RECENT_SENDER_SCAN_LIMIT,
        limit: Int = DEFAULT_RECENT_SENDER_LIMIT,
    ): List<ProviderBackedRecentSenderProjection>

    @Query(QUERY_PROVIDER_BACKED_SENDERS_BY_NORMALIZED_ADDRESSES_SQL)
    suspend fun getProviderBackedSendersByNormalizedAddresses(
        normalizedAddresses: List<String>,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        limit: Int = DEFAULT_RECENT_SENDER_LIMIT,
    ): List<ProviderBackedRecentSenderProjection>

    @Query(QUERY_PROVIDER_BACKED_SENDERS_FALLBACK_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedSendersFallback(
        contactLikePattern: String,
        digitLikePattern: String? = null,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        scanLimit: Int = DEFAULT_FALLBACK_SENDER_SCAN_LIMIT,
        limit: Int = DEFAULT_RECENT_SENDER_LIMIT,
    ): List<ProviderBackedRecentSenderProjection>

    @Query(HAS_PROVIDER_BACKED_MESSAGES_BEYOND_SCAN_LIMIT_SQL)
    suspend fun hasProviderBackedMessagesBeyondScanLimit(
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        scanLimit: Int = DEFAULT_RECENT_SENDER_SCAN_LIMIT,
    ): Boolean

    @Query(SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_THREAD_ID_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFilteredSubstringForThreadIdPage(
        likePattern: String?,
        threadId: Long,
        isOutbound: Boolean? = null,
        senderNormalizedAddress: String? = null,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_ADDRESS_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFilteredSubstringForAddressPage(
        likePattern: String?,
        normalizedAddress: String,
        isOutbound: Boolean? = null,
        senderNormalizedAddress: String? = null,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(HAS_PROVIDER_BACKED_OLDER_THAN_FOR_THREAD_ID_SQL)
    suspend fun hasProviderBackedMessageOlderThanForThreadId(
        threadId: Long,
        beforeTimestampMillis: Long,
    ): Boolean

    @Query(HAS_PROVIDER_BACKED_OLDER_THAN_FOR_ADDRESS_SQL)
    suspend fun hasProviderBackedMessageOlderThanForAddress(
        normalizedAddress: String,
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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFtsEntries(entries: List<MessageSearchFtsEntity>)

    @Query(
        "DELETE FROM message_meta WHERE message_meta_id IN (:messageMetaIds) AND storage_state = 'PROVIDER_BACKED'",
    )
    suspend fun deleteProviderBackedMessageMetaByIdsChunk(messageMetaIds: List<Long>)

    @Query("DELETE FROM message_search_fts WHERE rowid IN (:messageMetaIds)")
    suspend fun deleteFtsEntriesByIdsChunk(messageMetaIds: List<Long>)

    @Transaction
    suspend fun reconcileProviderBackedMmsBatch(
        deletedMessageMetaIds: List<Long>,
        retainedUpdates: List<ProviderBackedMmsReconciliationUpdate>,
    ) {
        if (deletedMessageMetaIds.isNotEmpty()) {
            val distinctDeleteIds = deletedMessageMetaIds.distinct()
            for (chunk in distinctDeleteIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
                deleteProviderBackedMessageMetaByIdsChunk(chunk)
                deleteFtsEntriesByIdsChunk(chunk)
            }
        }
        if (retainedUpdates.isNotEmpty()) {
            val ftsEntries = ArrayList<MessageSearchFtsEntity>(retainedUpdates.size)
            for (update in retainedUpdates) {
                updateProviderBackedMmsMetadata(
                    messageMetaId = update.messageMetaId,
                    attachmentCount = update.attachmentCount,
                    mmsPhotoCount = update.mmsPhotoCount,
                    previewSummary = update.previewSummary,
                    updatedAtMillis = update.updatedAtMillis,
                )
                ftsEntries.add(
                    MessageSearchFtsEntity(
                        rowId = update.messageMetaId,
                        senderAddress = update.senderAddress,
                        displayTitle = update.displayTitle,
                        searchableBody = update.searchableBody,
                    ),
                )
            }
            upsertFtsEntries(ftsEntries)
        }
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
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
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
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedOutboundFilteredPage(
        isOutbound: Boolean,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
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
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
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
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_WITH_BODY_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedOutboundFilteredWithBodyPage(
        isOutbound: Boolean,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(SEARCH_PROVIDER_BACKED_FTS_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsPageAsc(
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(QUERY_PROVIDER_BACKED_FILTERED_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedFilteredPageAsc(
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedOutboundFilteredPageAsc(
        isOutbound: Boolean,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(SEARCH_PROVIDER_BACKED_FTS_WITH_BODY_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsWithBodyPageAsc(
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_FILTERED_WITH_BODY_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedFilteredWithBodyPageAsc(
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_WITH_BODY_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedOutboundFilteredWithBodyPageAsc(
        isOutbound: Boolean,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedArchivedThreadsFilteredPage(
        archivedThreadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedArchivedThreadsFilteredPageAsc(
        archivedThreadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_WITH_BODY_PAGE_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedArchivedThreadsFilteredWithBodyPage(
        archivedThreadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_WITH_BODY_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedArchivedThreadsFilteredWithBodyPageAsc(
        archivedThreadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(SEARCH_PROVIDER_BACKED_FTS_GROUPED_PAGE_DESC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsGroupedPageDesc(
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorThreadId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedConversationSearchRow>

    @Query(SEARCH_PROVIDER_BACKED_FTS_GROUPED_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedFtsGroupedPageAsc(
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        archiveFilterMode: Int = ARCHIVE_FILTER_NONE,
        archivedThreadIds: List<Long> = EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
        cursorTimestampMillis: Long? = null,
        cursorThreadId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedConversationSearchRow>

    @RawQuery
    suspend fun queryProviderBackedGroupedCandidatesRaw(query: SupportSQLiteQuery): List<MessageMetaEntity>

    @RawQuery
    suspend fun countProviderBackedGroupedMatchesRaw(query: SupportSQLiteQuery): List<ProviderBackedThreadMatchCount>

    @RawQuery
    suspend fun searchProviderBackedFtsMetadataRaw(query: SupportSQLiteQuery): List<MessageMetaEntity>

    @RawQuery
    suspend fun searchProviderBackedFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow>

    @RawQuery
    suspend fun searchProviderBackedFtsGroupedRaw(query: SupportSQLiteQuery): List<ProviderBackedConversationSearchRow>

    @RawQuery
    suspend fun searchProviderBackedThreadFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow>

    @RawQuery
    suspend fun searchProviderBackedThreadsFtsWithBodyRaw(query: SupportSQLiteQuery): List<ProviderBackedSearchRow>

    @Query(SEARCH_PROVIDER_BACKED_THREAD_FTS_WITH_BODY_PAGE_DESC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedThreadFtsWithBodyPageDesc(
        threadId: Long,
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(SEARCH_PROVIDER_BACKED_THREAD_FTS_WITH_BODY_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedThreadFtsWithBodyPageAsc(
        threadId: Long,
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_DESC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedThreadFilteredWithBodyPageDesc(
        threadId: Long,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MAX_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedThreadFilteredWithBodyPageAsc(
        threadId: Long,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        cursorTimestampMillis: Long? = null,
        cursorMessageMetaId: Long = Long.MIN_VALUE,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(SEARCH_PROVIDER_BACKED_THREADS_FTS_WITH_BODY_DESC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedThreadsFtsWithBodyChunkDesc(
        threadIds: List<Long>,
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Suppress("LongParameterList")
    suspend fun searchProviderBackedThreadsFtsWithBodyDesc(
        threadIds: List<Long>,
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow> =
        executeChunkedThreadBatchQuery(
            threadIds = threadIds,
            extraBindArgsSize = fallbackSubIds.size + excludedVaultAddresses.size,
            ascending = false,
            limit = limit,
        ) { chunk, chunkLimit ->
            searchProviderBackedThreadsFtsWithBodyChunkDesc(
                threadIds = chunk,
                ftsQuery = ftsQuery,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                amountOnly = amountOnly,
                linksOnly = linksOnly,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                limit = chunkLimit,
            )
        }

    @Query(SEARCH_PROVIDER_BACKED_THREADS_FTS_WITH_BODY_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun searchProviderBackedThreadsFtsWithBodyChunkAsc(
        threadIds: List<Long>,
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Suppress("LongParameterList")
    suspend fun searchProviderBackedThreadsFtsWithBodyAsc(
        threadIds: List<Long>,
        ftsQuery: String,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow> =
        executeChunkedThreadBatchQuery(
            threadIds = threadIds,
            extraBindArgsSize = fallbackSubIds.size + excludedVaultAddresses.size,
            ascending = true,
            limit = limit,
        ) { chunk, chunkLimit ->
            searchProviderBackedThreadsFtsWithBodyChunkAsc(
                threadIds = chunk,
                ftsQuery = ftsQuery,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                amountOnly = amountOnly,
                linksOnly = linksOnly,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                limit = chunkLimit,
            )
        }

    @Query(QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_DESC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedThreadsFilteredWithBodyChunkDesc(
        threadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Suppress("LongParameterList")
    suspend fun queryProviderBackedThreadsFilteredWithBodyDesc(
        threadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow> =
        executeChunkedThreadBatchQuery(
            threadIds = threadIds,
            extraBindArgsSize = fallbackSubIds.size + excludedVaultAddresses.size,
            ascending = false,
            limit = limit,
        ) { chunk, chunkLimit ->
            queryProviderBackedThreadsFilteredWithBodyChunkDesc(
                threadIds = chunk,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                amountOnly = amountOnly,
                linksOnly = linksOnly,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                limit = chunkLimit,
            )
        }

    @Query(QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_ASC_SQL)
    @Suppress("LongParameterList")
    suspend fun queryProviderBackedThreadsFilteredWithBodyChunkAsc(
        threadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Suppress("LongParameterList")
    suspend fun queryProviderBackedThreadsFilteredWithBodyAsc(
        threadIds: List<Long>,
        minTimestampMillis: Long? = null,
        maxTimestampMillis: Long? = null,
        simSlot: Int? = null,
        hasFallbackSubIds: Boolean = false,
        fallbackSubIds: List<Int> = EMPTY_SUB_ID_SENTINEL,
        hasExcludedVaultAddresses: Boolean = false,
        excludedVaultAddresses: List<String> = EMPTY_VAULT_ADDRESS_SENTINEL,
        attachmentsOnly: Boolean = false,
        imagesOnly: Boolean = false,
        unreadOnly: Boolean = false,
        contactFilterPattern: String? = null,
        isOutbound: Boolean? = null,
        amountOnly: Boolean = false,
        linksOnly: Boolean = false,
        category: String? = null,
        customFolderName: String? = null,
        starredOnly: Boolean = false,
        limit: Int = DEFAULT_THREAD_BATCH_LIMIT,
    ): List<ProviderBackedSearchRow> =
        executeChunkedThreadBatchQuery(
            threadIds = threadIds,
            extraBindArgsSize = fallbackSubIds.size + excludedVaultAddresses.size,
            ascending = true,
            limit = limit,
        ) { chunk, chunkLimit ->
            queryProviderBackedThreadsFilteredWithBodyChunkAsc(
                threadIds = chunk,
                minTimestampMillis = minTimestampMillis,
                maxTimestampMillis = maxTimestampMillis,
                simSlot = simSlot,
                hasFallbackSubIds = hasFallbackSubIds,
                fallbackSubIds = fallbackSubIds,
                hasExcludedVaultAddresses = hasExcludedVaultAddresses,
                excludedVaultAddresses = excludedVaultAddresses,
                attachmentsOnly = attachmentsOnly,
                imagesOnly = imagesOnly,
                unreadOnly = unreadOnly,
                contactFilterPattern = contactFilterPattern,
                isOutbound = isOutbound,
                amountOnly = amountOnly,
                linksOnly = linksOnly,
                category = category,
                customFolderName = customFolderName,
                starredOnly = starredOnly,
                limit = chunkLimit,
            )
        }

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

    @Query(GET_PROVIDER_BACKED_PAGE_UP_TO_TIMESTAMP_SQL)
    suspend fun getProviderBackedPageUpToTimestamp(
        maxTimestampMillis: Long,
        cursorTimestampMillis: Long = 0L,
        cursorMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<MessageMetaEntity>

    @Query(GET_AUDIT_MESSAGE_IDS_BY_WINNING_RULE_IDS_PAGE_SQL)
    suspend fun getAuditMessageIdsByWinningRuleIdsPage(
        winningRuleIds: List<String>,
        afterMessageId: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<String>

    @Query(GET_AUDIT_MESSAGE_IDS_BY_WINNING_RULE_ID_PAGE_SQL)
    suspend fun getAuditMessageIdsByWinningRuleIdPage(
        winningRuleId: String,
        afterMessageId: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<String>

    @Query(GET_AUDIT_MESSAGE_IDS_BY_CUSTOM_FOLDER_NAME_PAGE_SQL)
    suspend fun getAuditMessageIdsByCustomFolderNamePage(
        customFolderName: String,
        afterMessageId: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<String>

    @Query(GET_PASSBOOK_SMS_BY_SENDER_ADDRESSES_PAGE_SQL)
    suspend fun getPassbookSmsBySenderAddressesPage(
        senderAddresses: List<String>,
        afterSmsId: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<SmsMessageMetaEntity>

    @Query(GET_PASSBOOK_SMS_BY_SENDER_ADDRESS_PAGE_SQL)
    suspend fun getPassbookSmsBySenderAddressPage(
        senderAddress: String,
        afterSmsId: String = "",
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<SmsMessageMetaEntity>

    @Query(GET_PROVIDER_BACKED_SMS_BY_NORMALIZED_ADDRESSES_PAGE_SQL)
    suspend fun getProviderBackedSmsByNormalizedAddressesPage(
        normalizedAddresses: List<String>,
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

    @Query(GET_PROVIDER_BACKED_SMS_BY_NORMALIZED_ADDRESS_PAGE_SQL)
    suspend fun getProviderBackedSmsByNormalizedAddressPage(
        normalizedAddress: String,
        afterMessageMetaId: Long = 0L,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): List<ProviderBackedSearchRow>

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

    @Query(GET_PROVIDER_BACKED_BY_ADDRESS_SQL)
    suspend fun getProviderBackedByAddress(address: String): List<MessageMetaEntity>

    @Query(GET_PROVIDER_BACKED_IDS_BY_THREAD_IDS_SQL)
    suspend fun getProviderBackedIdsByThreadIds(threadIds: List<Long>): List<ProviderBackedThreadIdProjection>

    @Query(GET_PROVIDER_BACKED_IDS_BY_ADDRESSES_SQL)
    suspend fun getProviderBackedIdsByAddresses(addresses: List<String>): List<ProviderBackedAddressIdProjection>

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
        const val DEFAULT_THREAD_BATCH_LIMIT = 1_000
        private const val SQLITE_IN_CHUNK_SIZE = 500
        private const val SQLITE_MAX_BIND_PARAMS = 999
        private const val FIXED_THREAD_BATCH_BIND_PARAM_COUNT = 32
        const val MAX_SQL_EXCLUDED_VAULT_ADDRESSES = 200
        const val ARCHIVE_FILTER_NONE = 0
        const val ARCHIVE_FILTER_ACTIVE_ONLY = 1
        const val ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS = 2
        const val ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS = 3
        const val MAX_SQL_ARCHIVED_THREAD_IDS = 500
        val EMPTY_SUB_ID_SENTINEL: List<Int> = listOf(-1)
        val EMPTY_VAULT_ADDRESS_SENTINEL: List<String> = listOf("__no_excluded_vault_address__")
        val EMPTY_ARCHIVED_THREAD_ID_SENTINEL: List<Long> = listOf(-1L)

        internal fun threadBatchChunkSize(
            fallbackSubIdsSize: Int,
            excludedVaultAddressesSize: Int = 0,
        ): Int =
            (SQLITE_MAX_BIND_PARAMS - FIXED_THREAD_BATCH_BIND_PARAM_COUNT - fallbackSubIdsSize - excludedVaultAddressesSize)
                .coerceIn(1, SQLITE_IN_CHUNK_SIZE)

        private suspend inline fun executeChunkedThreadBatchQuery(
            threadIds: List<Long>,
            extraBindArgsSize: Int,
            ascending: Boolean,
            limit: Int,
            queryChunk: suspend (List<Long>, Int) -> List<ProviderBackedSearchRow>,
        ): List<ProviderBackedSearchRow> {
            if (threadIds.isEmpty() || limit <= 0) return emptyList()
            val distinctIds = threadIds.distinct()
            val maxChunkSize = threadBatchChunkSize(extraBindArgsSize)
            if (distinctIds.size <= maxChunkSize) {
                return queryChunk(distinctIds, limit)
            }
            val orderedIds = if (ascending) distinctIds.sorted() else distinctIds.sortedDescending()
            val collected = ArrayList<ProviderBackedSearchRow>(minOf(limit, DEFAULT_THREAD_BATCH_LIMIT))
            for (chunk in orderedIds.chunked(maxChunkSize)) {
                val remaining = limit - collected.size
                if (remaining <= 0) break
                collected += queryChunk(chunk, remaining)
            }
            return collected
        }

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

        internal const val GET_PROVIDER_BACKED_BY_ADDRESS_SQL =
            """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND address = :address COLLATE NOCASE
        ORDER BY +timestamp_millis DESC, message_meta_id DESC
        """

        internal const val GET_PROVIDER_BACKED_IDS_BY_THREAD_IDS_SQL =
            """
        SELECT message_meta_id, thread_id FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND thread_id IN (:threadIds)
        """

        internal const val GET_PROVIDER_BACKED_IDS_BY_ADDRESSES_SQL =
            """
        SELECT message_meta_id, address FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND address IN (:addresses)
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
              AND normalized_address = :normalizedAddress
              AND :normalizedAddress != ''
              AND timestamp_millis < :beforeTimestampMillis
        )
        """

        internal const val SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_THREAD_ID_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.thread_id = :threadId
          AND m.storage_state = 'PROVIDER_BACKED'
          AND (
              :likePattern IS NULL
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE :likePattern ESCAPE '\' COLLATE NOCASE
          )
          AND (:isOutbound IS NULL OR m.is_outbound = :isOutbound)
          AND (
              :senderNormalizedAddress IS NULL
              OR :senderNormalizedAddress = ''
              OR m.normalized_address = :senderNormalizedAddress
          )
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (:maxTimestampMillis IS NULL OR m.timestamp_millis <= :maxTimestampMillis)
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis < :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id < :cursorMessageMetaId)
          )
        ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
        """

        internal const val SEARCH_PROVIDER_BACKED_FILTERED_SUBSTRING_FOR_ADDRESS_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.normalized_address = :normalizedAddress
          AND :normalizedAddress != ''
          AND (
              :likePattern IS NULL
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE :likePattern ESCAPE '\' COLLATE NOCASE
          )
          AND (:isOutbound IS NULL OR m.is_outbound = :isOutbound)
          AND (
              :senderNormalizedAddress IS NULL
              OR :senderNormalizedAddress = ''
              OR m.normalized_address = :senderNormalizedAddress
          )
          AND (:minTimestampMillis IS NULL OR m.timestamp_millis >= :minTimestampMillis)
          AND (:maxTimestampMillis IS NULL OR m.timestamp_millis <= :maxTimestampMillis)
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

        private const val PROVIDER_BACKED_VAULT_EXCLUSION_SQL =
            """
          AND NOT EXISTS (
              SELECT 1 FROM vaulted_thread_rule AS vtr
              WHERE m.thread_id > 0
                AND vtr.thread_id = m.thread_id
          )
          AND NOT EXISTS (
              SELECT 1 FROM vaulted_thread_rule AS vtr
              WHERE m.normalized_address != ''
                AND vtr.normalized_address_key = m.normalized_address
          )
          AND (
              COALESCE(:hasExcludedVaultAddresses, 0) = 0
              OR m.normalized_address = ''
              OR m.normalized_address NOT IN (:excludedVaultAddresses)
          )
            """

        private const val PROVIDER_BACKED_SEARCH_COMMON_BASE_FILTERS_SQL =
            """
$PROVIDER_BACKED_VAULT_EXCLUSION_SQL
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
            """

        private const val PROVIDER_BACKED_ARCHIVE_FILTER_SQL =
            """
          AND (
              :archiveFilterMode != 1
              OR NOT EXISTS (
                  SELECT 1 FROM thread_triage_state AS ts
                  WHERE ts.is_archived = 1
                    AND ts.thread_key = 'thread:' || m.thread_id
              )
          )
          AND (
              :archiveFilterMode != 2
              OR m.thread_id IN (:archivedThreadIds)
          )
          AND (
              :archiveFilterMode != 3
              OR EXISTS (
                  SELECT 1 FROM thread_triage_state AS ts
                  WHERE ts.is_archived = 1
                    AND ts.thread_key = 'thread:' || m.thread_id
              )
          )
            """

        private const val PROVIDER_BACKED_SEARCH_COMMON_FILTERS_SQL =
            """
$PROVIDER_BACKED_SEARCH_COMMON_BASE_FILTERS_SQL
$PROVIDER_BACKED_ARCHIVE_FILTER_SQL
            """

        private const val PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL =
            """
$PROVIDER_BACKED_SEARCH_COMMON_BASE_FILTERS_SQL
          AND (:isOutbound IS NULL OR m.is_outbound = :isOutbound)
            """

        private const val PROVIDER_BACKED_SEARCH_FILTERS_SQL =
            """
$PROVIDER_BACKED_SEARCH_COMMON_FILTERS_SQL
          AND (:isOutbound IS NULL OR m.is_outbound = :isOutbound)
            """

        private const val PROVIDER_BACKED_BODY_FILTERS_SQL =
            """
          AND (
              :amountOnly = 0
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%₹%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%rs%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%inr%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%$%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%€%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%£%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%rupees%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%usd%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%eur%'
              OR COALESCE(fts.searchable_body, m.preview_summary) LIKE '%gbp%'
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
            """

        private const val PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL =
            """
$EFFECTIVE_CATEGORY_FILTER_SQL
          AND (
              :customFolderName IS NULL
              OR EXISTS (
                  SELECT 1 FROM classification_audit_records AS cf
                  WHERE cf.customFolderName = :customFolderName COLLATE NOCASE
                    AND cf.messageId = CASE m.protocol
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
            """

        private const val PROVIDER_BACKED_SEARCH_TAIL_SQL =
            """
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis < :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id < :cursorMessageMetaId)
          )
        ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
            """

        private const val PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL =
            """
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis > :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id > :cursorMessageMetaId)
          )
        ORDER BY m.timestamp_millis ASC, m.message_meta_id ASC
        LIMIT :limit
            """

        // Unary `+` on `m.timestamp_millis` in ORDER BY prevents SQLite's planner from choosing
        // `index_message_meta_storage_state_timestamp_millis` (scanning all active rows) over
        // `index_message_meta_storage_state_thread_id_timestamp_millis` for bounded `IN` seeks.
        private const val PROVIDER_BACKED_ARCHIVED_THREADS_TAIL_SQL =
            """
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis < :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id < :cursorMessageMetaId)
          )
        ORDER BY +m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
            """

        private const val PROVIDER_BACKED_ARCHIVED_THREADS_TAIL_ASC_SQL =
            """
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
          AND (
              :cursorTimestampMillis IS NULL
              OR m.timestamp_millis > :cursorTimestampMillis
              OR (m.timestamp_millis = :cursorTimestampMillis AND m.message_meta_id > :cursorMessageMetaId)
          )
        ORDER BY +m.timestamp_millis ASC, m.message_meta_id ASC
        LIMIT :limit
            """

        private const val PROVIDER_BACKED_GROUPED_TAIL_DESC_SQL =
            """
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
        GROUP BY m.thread_id
        HAVING (
            :cursorTimestampMillis IS NULL
            OR MAX(m.timestamp_millis) < :cursorTimestampMillis
            OR (MAX(m.timestamp_millis) = :cursorTimestampMillis AND m.thread_id < :cursorThreadId)
        )
        ORDER BY group_timestamp_millis DESC, m.thread_id DESC
        LIMIT :limit
            """

        private const val PROVIDER_BACKED_GROUPED_TAIL_ASC_SQL =
            """
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
        GROUP BY m.thread_id
        HAVING (
            :cursorTimestampMillis IS NULL
            OR MIN(m.timestamp_millis) > :cursorTimestampMillis
            OR (MIN(m.timestamp_millis) = :cursorTimestampMillis AND m.thread_id > :cursorThreadId)
        )
        ORDER BY group_timestamp_millis ASC, m.thread_id ASC
        LIMIT :limit
            """

        internal const val SEARCH_PROVIDER_BACKED_FTS_PAGE_SQL =
            """
        SELECT m.* FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_FILTERED_PAGE_SQL =
            """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_PAGE_SQL =
            """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.is_outbound = :isOutbound
$PROVIDER_BACKED_SEARCH_COMMON_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val SEARCH_PROVIDER_BACKED_FTS_WITH_BODY_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_FILTERED_WITH_BODY_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_WITH_BODY_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.is_outbound = :isOutbound
$PROVIDER_BACKED_SEARCH_COMMON_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val SEARCH_PROVIDER_BACKED_FTS_PAGE_ASC_SQL =
            """
        SELECT m.* FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_FILTERED_PAGE_ASC_SQL =
            """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_PAGE_ASC_SQL =
            """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.is_outbound = :isOutbound
$PROVIDER_BACKED_SEARCH_COMMON_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        internal const val SEARCH_PROVIDER_BACKED_FTS_WITH_BODY_PAGE_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_FILTERED_WITH_BODY_PAGE_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_OUTBOUND_FILTERED_WITH_BODY_PAGE_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.is_outbound = :isOutbound
$PROVIDER_BACKED_SEARCH_COMMON_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        const val QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_PAGE_SQL =
            """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:archivedThreadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_ARCHIVED_THREADS_TAIL_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_PAGE_ASC_SQL =
            """
        SELECT m.* FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:archivedThreadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_ARCHIVED_THREADS_TAIL_ASC_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_WITH_BODY_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:archivedThreadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_ARCHIVED_THREADS_TAIL_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_ARCHIVED_THREADS_FILTERED_WITH_BODY_PAGE_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:archivedThreadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_ARCHIVED_THREADS_TAIL_ASC_SQL
        """

        const val GET_PROVIDER_BACKED_PAGE_UP_TO_TIMESTAMP_SQL =
            """
        SELECT * FROM message_meta
        WHERE storage_state = 'PROVIDER_BACKED'
          AND timestamp_millis > 0
          AND timestamp_millis <= :maxTimestampMillis
          AND timestamp_millis >= :cursorTimestampMillis
          AND (
              timestamp_millis > :cursorTimestampMillis
              OR message_meta_id > :cursorMessageMetaId
          )
        ORDER BY timestamp_millis ASC, message_meta_id ASC
        LIMIT :limit
        """

        internal const val SEARCH_PROVIDER_BACKED_FTS_GROUPED_PAGE_DESC_SQL =
            """
        SELECT m.*,
               COUNT(*) AS match_count,
               MAX(m.timestamp_millis) AS group_timestamp_millis
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_GROUPED_TAIL_DESC_SQL
        """

        internal const val SEARCH_PROVIDER_BACKED_FTS_GROUPED_PAGE_ASC_SQL =
            """
        SELECT m.*,
               COUNT(*) AS match_count,
               MIN(m.timestamp_millis) AS group_timestamp_millis
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
$PROVIDER_BACKED_SEARCH_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_GROUPED_TAIL_ASC_SQL
        """

        internal const val SEARCH_PROVIDER_BACKED_THREAD_FTS_WITH_BODY_PAGE_DESC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id = :threadId
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val SEARCH_PROVIDER_BACKED_THREAD_FTS_WITH_BODY_PAGE_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id = :threadId
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_DESC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id = :threadId
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_SQL
        """

        internal const val QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id = :threadId
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_ASC_SQL
        """

        internal const val SEARCH_PROVIDER_BACKED_THREADS_FTS_WITH_BODY_DESC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:threadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
        ORDER BY m.thread_id DESC, m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
        """

        internal const val SEARCH_PROVIDER_BACKED_THREADS_FTS_WITH_BODY_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_search_fts AS fts
        CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid
        WHERE message_search_fts MATCH :ftsQuery
          AND m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:threadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
        ORDER BY m.thread_id ASC, m.timestamp_millis ASC, m.message_meta_id ASC
        LIMIT :limit
        """

        internal const val QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_DESC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:threadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
        ORDER BY m.thread_id DESC, m.timestamp_millis DESC, m.message_meta_id DESC
        LIMIT :limit
        """

        internal const val QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_ASC_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.thread_id IN (:threadIds)
$PROVIDER_BACKED_SEARCH_BASE_FILTERS_SQL
$PROVIDER_BACKED_BODY_FILTERS_SQL
$PROVIDER_BACKED_SEARCH_TAIL_FILTERS_SQL
        ORDER BY m.thread_id ASC, m.timestamp_millis ASC, m.message_meta_id ASC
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

        internal const val GET_AUDIT_MESSAGE_IDS_BY_WINNING_RULE_ID_PAGE_SQL =
            """
        SELECT messageId
        FROM classification_audit_records
        WHERE winningRuleId = :winningRuleId
          AND messageId > :afterMessageId
        ORDER BY messageId ASC
        LIMIT :limit
        """

        internal const val GET_AUDIT_MESSAGE_IDS_BY_CUSTOM_FOLDER_NAME_PAGE_SQL =
            """
        SELECT messageId
        FROM classification_audit_records
        WHERE customFolderName = :customFolderName COLLATE NOCASE
          AND messageId > :afterMessageId
        ORDER BY messageId ASC
        LIMIT :limit
        """

        internal const val GET_PASSBOOK_SMS_BY_SENDER_ADDRESSES_PAGE_SQL =
            """
        SELECT *
        FROM sms_message_meta
        WHERE senderAddress IN (:senderAddresses)
          AND +smsId > :afterSmsId
        ORDER BY +smsId ASC
        LIMIT :limit
        """

        internal const val GET_PASSBOOK_SMS_BY_SENDER_ADDRESS_PAGE_SQL =
            """
        SELECT *
        FROM sms_message_meta
        WHERE senderAddress = :senderAddress
          AND smsId > :afterSmsId
        ORDER BY smsId ASC
        LIMIT :limit
        """

        internal const val GET_PROVIDER_BACKED_SMS_BY_NORMALIZED_ADDRESSES_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM message_meta AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.protocol = 'SMS'
          AND m.provider_message_id IS NOT NULL
          AND m.normalized_address IN (:normalizedAddresses)
          AND +m.message_meta_id > :afterMessageMetaId
        ORDER BY +m.message_meta_id ASC
        LIMIT :limit
        """

        internal const val GET_PROVIDER_BACKED_SMS_BY_NORMALIZED_ADDRESS_PAGE_SQL =
            """
        SELECT m.*, fts.searchable_body AS searchable_body
        FROM (
            SELECT *
            FROM message_meta
            WHERE storage_state = 'PROVIDER_BACKED'
              AND protocol = 'SMS'
              AND normalized_address = :normalizedAddress
              AND message_meta_id > :afterMessageMetaId
              AND provider_message_id IS NOT NULL
            ORDER BY message_meta_id ASC
            LIMIT :limit
        ) AS m
        LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id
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
          AND fts.rowid > :afterMessageMetaId
          AND m.storage_state = 'PROVIDER_BACKED'
          AND m.protocol = 'SMS'
          AND m.provider_message_id IS NOT NULL
          AND NOT EXISTS (
              SELECT 1 FROM sms_message_meta AS s
              WHERE s.smsId = 'sms:' || m.provider_message_id
          )
        ORDER BY fts.rowid ASC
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

        const val DEFAULT_RECENT_SENDER_SCAN_LIMIT = 250
        const val DEFAULT_FALLBACK_SENDER_SCAN_LIMIT = 2_500
        const val DEFAULT_RECENT_SENDER_LIMIT = 20

        internal const val QUERY_RECENT_PROVIDER_BACKED_SENDERS_SQL =
            """
        SELECT
            recent.thread_id AS thread_id,
            recent.address AS address,
            recent.normalized_address AS normalized_address,
            recent.display_title AS display_title,
            MAX(recent.timestamp_millis) AS latest_timestamp_millis
        FROM (
            SELECT
                m.thread_id,
                m.address,
                m.normalized_address,
                m.display_title,
                m.timestamp_millis
            FROM message_meta AS m
            WHERE m.storage_state = 'PROVIDER_BACKED'
              AND TRIM(m.address) != ''
              AND NOT EXISTS (
                  SELECT 1
                  FROM vaulted_thread_rule AS v
                  WHERE v.thread_id = m.thread_id
                     OR (m.normalized_address != '' AND v.normalized_address_key = m.normalized_address)
              )
              AND (
                  :hasExcludedVaultAddresses = 0
                  OR m.normalized_address NOT IN (:excludedVaultAddresses)
              )
            ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
            LIMIT :scanLimit
        ) AS recent
        WHERE (
            :contactLikePattern IS NULL
            OR recent.display_title LIKE :contactLikePattern ESCAPE '\' COLLATE NOCASE
            OR recent.address LIKE :contactLikePattern ESCAPE '\' COLLATE NOCASE
            OR recent.normalized_address LIKE :contactLikePattern ESCAPE '\' COLLATE NOCASE
        )
        GROUP BY CASE
            WHEN recent.normalized_address != '' THEN recent.normalized_address
            ELSE LOWER(TRIM(recent.address))
        END
        ORDER BY latest_timestamp_millis DESC
        LIMIT :limit
        """

        internal const val QUERY_PROVIDER_BACKED_SENDERS_BY_NORMALIZED_ADDRESSES_SQL =
            """
        SELECT
            m.thread_id AS thread_id,
            m.address AS address,
            m.normalized_address AS normalized_address,
            m.display_title AS display_title,
            MAX(m.timestamp_millis) AS latest_timestamp_millis
        FROM message_meta AS m
        WHERE m.storage_state = 'PROVIDER_BACKED'
          AND m.normalized_address IN (:normalizedAddresses)
          AND TRIM(m.address) != ''
          AND NOT EXISTS (
              SELECT 1
              FROM vaulted_thread_rule AS v
              WHERE v.thread_id = m.thread_id
                 OR (m.normalized_address != '' AND v.normalized_address_key = m.normalized_address)
          )
          AND (
              :hasExcludedVaultAddresses = 0
              OR m.normalized_address NOT IN (:excludedVaultAddresses)
          )
        GROUP BY m.normalized_address
        ORDER BY latest_timestamp_millis DESC
        LIMIT :limit
        """

        internal const val QUERY_PROVIDER_BACKED_SENDERS_FALLBACK_SQL =
            """
        SELECT
            recent.thread_id AS thread_id,
            recent.address AS address,
            recent.normalized_address AS normalized_address,
            recent.display_title AS display_title,
            MAX(recent.timestamp_millis) AS latest_timestamp_millis
        FROM (
            SELECT
                m.thread_id,
                m.address,
                m.normalized_address,
                m.display_title,
                m.timestamp_millis
            FROM message_meta AS m
            WHERE m.storage_state = 'PROVIDER_BACKED'
              AND TRIM(m.address) != ''
              AND NOT EXISTS (
                  SELECT 1
                  FROM vaulted_thread_rule AS v
                  WHERE v.thread_id = m.thread_id
                     OR (m.normalized_address != '' AND v.normalized_address_key = m.normalized_address)
              )
              AND (
                  :hasExcludedVaultAddresses = 0
                  OR m.normalized_address NOT IN (:excludedVaultAddresses)
              )
            ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
            LIMIT :scanLimit
        ) AS recent
        WHERE recent.display_title LIKE :contactLikePattern ESCAPE '\' COLLATE NOCASE
           OR recent.address LIKE :contactLikePattern ESCAPE '\' COLLATE NOCASE
           OR recent.normalized_address LIKE :contactLikePattern ESCAPE '\' COLLATE NOCASE
           OR (:digitLikePattern IS NOT NULL AND recent.normalized_address LIKE :digitLikePattern ESCAPE '\' COLLATE NOCASE)
        GROUP BY CASE
            WHEN recent.normalized_address != '' THEN recent.normalized_address
            ELSE LOWER(TRIM(recent.address))
        END
        ORDER BY latest_timestamp_millis DESC
        LIMIT :limit
        """

        internal const val HAS_PROVIDER_BACKED_MESSAGES_BEYOND_SCAN_LIMIT_SQL =
            """
        SELECT EXISTS(
            SELECT 1
            FROM message_meta AS m
            WHERE m.storage_state = 'PROVIDER_BACKED'
              AND TRIM(m.address) != ''
              AND NOT EXISTS (
                  SELECT 1
                  FROM vaulted_thread_rule AS v
                  WHERE v.thread_id = m.thread_id
                     OR (m.normalized_address != '' AND v.normalized_address_key = m.normalized_address)
              )
              AND (
                  :hasExcludedVaultAddresses = 0
                  OR m.normalized_address NOT IN (:excludedVaultAddresses)
              )
            ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC
            LIMIT 1 OFFSET :scanLimit
        )
        """
    }
}
