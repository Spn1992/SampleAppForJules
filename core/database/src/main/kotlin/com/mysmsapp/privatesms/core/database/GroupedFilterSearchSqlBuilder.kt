package com.mysmsapp.privatesms.core.database

import androidx.sqlite.db.SimpleSQLiteQuery

/**
 * Filter specification for two-phase conversation-grouped filter-only search.
 *
 * Only active predicates are emitted into SQL so SQLite avoids unnecessary
 * `message_search_fts` joins and correlated subqueries (`single_message_overrides`,
 * `classification_audit_records`, `starred_messages`) when those filters are inactive.
 */
data class GroupedFilterQuerySpec(
    val minTimestampMillis: Long? = null,
    val maxTimestampMillis: Long? = null,
    val simSlot: Int? = null,
    val hasFallbackSubIds: Boolean = false,
    val fallbackSubIds: List<Int> = BoundedMessageQueryDao.EMPTY_SUB_ID_SENTINEL,
    val attachmentsOnly: Boolean = false,
    val imagesOnly: Boolean = false,
    val unreadOnly: Boolean = false,
    val contactFilterPattern: String? = null,
    val isOutbound: Boolean? = null,
    val amountOnly: Boolean = false,
    val linksOnly: Boolean = false,
    val category: String? = null,
    val customFolderName: String? = null,
    val starredOnly: Boolean = false,
    val excludedVaultAddresses: List<String> = emptyList(),
    val archiveFilterMode: Int = BoundedMessageQueryDao.ARCHIVE_FILTER_NONE,
    val archivedThreadIds: List<Long> = emptyList(),
) {
    val requiresBodyJoin: Boolean
        get() = amountOnly || linksOnly
}

/**
 * Cursor and direction parameters for a Phase 1 timestamp-ordered candidate chunk scan.
 */
data class GroupedCandidateScanCursor(
    val isAsc: Boolean = false,
    val pageCursorTimestampMillis: Long? = null,
    val pageCursorThreadId: Long = if (isAsc) Long.MIN_VALUE else Long.MAX_VALUE,
    val scanCursorTimestampMillis: Long? = null,
    val scanCursorMessageMetaId: Long? = null,
    val limit: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
)

/**
 * Builds parameterized SQLite queries for the two-phase cursor-bounded timestamp scan:
 * 1. Phase 1 (`buildCandidateScanQuery`): scans `message_meta` strictly in timestamp order
 *    using `index_message_meta_storage_state_timestamp_millis` or
 *    `index_message_meta_storage_state_is_outbound_timestamp_millis` with `WHERE` cursor
 *    pushdown and an indexed `NOT EXISTS` check on
 *    `index_message_meta_storage_state_thread_id_timestamp_millis` when a page cursor is active.
 * 2. Phase 2 (`buildBatchedMatchCountQuery`): computes exact `match_count` values for only
 *    the winning candidate `thread_id` list in one batched indexed query.
 */
object GroupedFilterSearchSqlBuilder {
    private val AMOUNT_LIKE_PATTERNS =
        listOf("%₹%", "%rs%", "%inr%", "%$%", "%€%", "%£%", "%rupees%", "%usd%", "%eur%", "%gbp%")

    private val LINK_LIKE_PATTERNS =
        listOf("%://%", "%www.%", "%.com%", "%.in%", "%.org%", "%.net%", "%.io%", "%.app%", "%.me%", "%.ly%")

    fun buildCandidateScanQuery(
        spec: GroupedFilterQuerySpec,
        cursor: GroupedCandidateScanCursor,
    ): SimpleSQLiteQuery {
        val sql = StringBuilder(1024)
        val args = ArrayList<Any>(24)

        sql.append("SELECT m.* FROM message_meta AS m ")
        if (spec.requiresBodyJoin) {
            sql.append("LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id ")
        }
        sql.append("WHERE m.storage_state = 'PROVIDER_BACKED' ")
        appendActiveFilters(sql, args, alias = "m", ftsAlias = "fts", spec = spec)
        appendCandidateCursorPredicates(sql, args, cursor)
        if (cursor.pageCursorTimestampMillis != null) {
            appendNotExistsAheadSubquery(sql, args, spec, cursor)
        }
        val useThreadIndexSeek =
            spec.archiveFilterMode == BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS &&
                spec.archivedThreadIds.isNotEmpty()
        val orderTsColumn = if (useThreadIndexSeek) "+m.timestamp_millis" else "m.timestamp_millis"
        if (cursor.isAsc) {
            sql.append("ORDER BY ").append(orderTsColumn).append(" ASC, m.message_meta_id ASC LIMIT ?")
        } else {
            sql.append("ORDER BY ").append(orderTsColumn).append(" DESC, m.message_meta_id DESC LIMIT ?")
        }
        args += cursor.limit.coerceAtLeast(1)
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    fun buildBatchedMatchCountQuery(
        spec: GroupedFilterQuerySpec,
        threadIds: List<Long>,
    ): SimpleSQLiteQuery {
        require(threadIds.isNotEmpty()) { "threadIds must not be empty for batched match count query" }
        val sql = StringBuilder(768)
        val args = ArrayList<Any>(threadIds.size + 16)

        sql.append("SELECT m.thread_id AS thread_id, COUNT(*) AS match_count FROM message_meta AS m ")
        if (spec.requiresBodyJoin) {
            sql.append("LEFT JOIN message_search_fts AS fts ON fts.rowid = m.message_meta_id ")
        }
        sql.append("WHERE m.storage_state = 'PROVIDER_BACKED' AND m.thread_id IN (")
        threadIds.forEachIndexed { index, threadId ->
            if (index > 0) sql.append(", ")
            sql.append("?")
            args += threadId
        }
        sql.append(") ")
        appendActiveFilters(
            sql,
            args,
            alias = "m",
            ftsAlias = "fts",
            spec = spec,
            includeArchiveFilter = false,
        )
        sql.append("GROUP BY m.thread_id")
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    @Suppress("LongParameterList")
    private fun appendActiveFilters(
        sql: StringBuilder,
        args: MutableList<Any>,
        alias: String,
        ftsAlias: String,
        spec: GroupedFilterQuerySpec,
        includeArchiveFilter: Boolean = true,
    ) {
        if (includeArchiveFilter) {
            appendArchiveFilterClause(sql, args, alias, spec)
        }
        if (spec.isOutbound != null) {
            sql.append("AND $alias.is_outbound = ? ")
            args += if (spec.isOutbound) 1 else 0
        }
        appendVaultExclusion(sql, args, alias, spec)
        appendMetadataFilters(sql, args, alias, spec)
        if (spec.requiresBodyJoin) {
            appendBodyFilters(sql, alias, ftsAlias, spec)
        }
        appendOptionalTailFilters(sql, args, alias, spec)
    }

    private fun appendVaultExclusion(
        sql: StringBuilder,
        args: MutableList<Any>,
        alias: String,
        spec: GroupedFilterQuerySpec,
    ) {
        sql.append(
            "AND NOT EXISTS (" +
                "SELECT 1 FROM vaulted_thread_rule AS vtr " +
                "WHERE $alias.thread_id > 0 AND vtr.thread_id = $alias.thread_id" +
                ") " +
                "AND NOT EXISTS (" +
                "SELECT 1 FROM vaulted_thread_rule AS vtr " +
                "WHERE $alias.normalized_address != '' AND vtr.normalized_address_key = $alias.normalized_address" +
                ") ",
        )
        val excluded = spec.excludedVaultAddresses
        if (excluded.isNotEmpty()) {
            sql.append("AND ($alias.normalized_address = '' OR $alias.normalized_address NOT IN (")
            excluded.forEachIndexed { index, address ->
                if (index > 0) sql.append(", ")
                sql.append("?")
                args += address
            }
            sql.append(")) ")
        }
    }

    private fun appendMetadataFilters(
        sql: StringBuilder,
        args: MutableList<Any>,
        alias: String,
        spec: GroupedFilterQuerySpec,
    ) {
        if (spec.minTimestampMillis != null) {
            sql.append("AND $alias.timestamp_millis >= ? ")
            args += spec.minTimestampMillis
        }
        if (spec.maxTimestampMillis != null) {
            sql.append("AND $alias.timestamp_millis <= ? ")
            args += spec.maxTimestampMillis
        }
        appendSimSlotFilter(sql, args, alias, spec)
        if (spec.attachmentsOnly) {
            sql.append("AND ($alias.attachment_count > 0 OR $alias.mms_photo_count > 0) ")
        }
        if (spec.imagesOnly) {
            sql.append("AND $alias.mms_photo_count > 0 ")
        }
        if (spec.unreadOnly) {
            sql.append("AND $alias.is_read = 0 ")
        }
        if (spec.contactFilterPattern != null) {
            sql.append(
                "AND ($alias.display_title LIKE ? ESCAPE '\\' COLLATE NOCASE " +
                    "OR $alias.address LIKE ? ESCAPE '\\' COLLATE NOCASE) ",
            )
            args += spec.contactFilterPattern
            args += spec.contactFilterPattern
        }
    }

    private fun appendSimSlotFilter(
        sql: StringBuilder,
        args: MutableList<Any>,
        alias: String,
        spec: GroupedFilterQuerySpec,
    ) {
        val simSlot = spec.simSlot ?: return
        if (spec.hasFallbackSubIds && spec.fallbackSubIds.isNotEmpty()) {
            sql.append("AND (+$alias.sim_slot = ? OR (($alias.sim_slot IS NULL OR $alias.sim_slot <= 0) AND $alias.subscription_id IN (")
            args += simSlot
            spec.fallbackSubIds.forEachIndexed { index, subId ->
                if (index > 0) sql.append(", ")
                sql.append("?")
                args += subId
            }
            sql.append("))) ")
        } else {
            sql.append("AND +$alias.sim_slot = ? ")
            args += simSlot
        }
    }

    private fun appendBodyFilters(
        sql: StringBuilder,
        alias: String,
        ftsAlias: String,
        spec: GroupedFilterQuerySpec,
    ) {
        val bodyExpr = "COALESCE($ftsAlias.searchable_body, $alias.preview_summary)"
        if (spec.amountOnly) {
            sql.append("AND (")
            AMOUNT_LIKE_PATTERNS.forEachIndexed { index, pattern ->
                if (index > 0) sql.append(" OR ")
                sql.append("$bodyExpr LIKE '$pattern'")
            }
            sql.append(") ")
        }
        if (spec.linksOnly) {
            sql.append("AND (")
            LINK_LIKE_PATTERNS.forEachIndexed { index, pattern ->
                if (index > 0) sql.append(" OR ")
                sql.append("$bodyExpr LIKE '$pattern'")
            }
            sql.append(") ")
        }
    }

    private fun appendOptionalTailFilters(
        sql: StringBuilder,
        args: MutableList<Any>,
        alias: String,
        spec: GroupedFilterQuerySpec,
    ) {
        val canonicalIdExpr =
            "CASE $alias.protocol " +
                "WHEN 'SMS' THEN 'sms:' || $alias.provider_message_id " +
                "WHEN 'MMS' THEN 'mms:' || $alias.provider_message_id " +
                "ELSE '' END"
        if (spec.category != null) {
            sql.append(
                "AND COALESCE(" +
                    "(SELECT o.targetCategory FROM single_message_overrides AS o WHERE o.messageId = $canonicalIdExpr LIMIT 1), " +
                    "(SELECT a.category FROM classification_audit_records AS a WHERE a.messageId = $canonicalIdExpr LIMIT 1)" +
                    ") = ? ",
            )
            args += spec.category
        }
        if (spec.customFolderName != null) {
            sql.append(
                "AND EXISTS (" +
                    "SELECT 1 FROM classification_audit_records AS cf " +
                    "WHERE cf.customFolderName = ? COLLATE NOCASE AND cf.messageId = $canonicalIdExpr" +
                    ") ",
            )
            args += spec.customFolderName
        }
        if (spec.starredOnly) {
            sql.append(
                "AND EXISTS (" +
                    "SELECT 1 FROM starred_messages AS s WHERE s.message_id = $canonicalIdExpr" +
                    ") ",
            )
        }
    }

    private fun appendCandidateCursorPredicates(
        sql: StringBuilder,
        args: MutableList<Any>,
        cursor: GroupedCandidateScanCursor,
    ) {
        val cmpEq = if (cursor.isAsc) ">=" else "<="
        val cmpStrict = if (cursor.isAsc) ">" else "<"
        val scanTs = cursor.scanCursorTimestampMillis ?: cursor.pageCursorTimestampMillis
        if (scanTs != null) {
            sql.append("AND m.timestamp_millis $cmpEq ? ")
            args += scanTs
            val scanMetaId = cursor.scanCursorMessageMetaId
            if (scanMetaId != null) {
                sql.append("AND (m.timestamp_millis $cmpStrict ? OR m.message_meta_id $cmpStrict ?) ")
                args += scanTs
                args += scanMetaId
            }
        }
        val pageTs = cursor.pageCursorTimestampMillis
        if (pageTs != null) {
            sql.append("AND (m.timestamp_millis $cmpStrict ? OR m.thread_id $cmpStrict ?) ")
            args += pageTs
            args += cursor.pageCursorThreadId
        }
    }

    private fun appendNotExistsAheadSubquery(
        sql: StringBuilder,
        args: MutableList<Any>,
        spec: GroupedFilterQuerySpec,
        cursor: GroupedCandidateScanCursor,
    ) {
        val pageTs = cursor.pageCursorTimestampMillis ?: return
        val aheadRangeOp = if (cursor.isAsc) "<=" else ">="
        val aheadStrictOp = if (cursor.isAsc) "<" else ">"
        val aheadThreadOp = if (cursor.isAsc) "<=" else ">="

        sql.append("AND NOT EXISTS (SELECT 1 FROM message_meta AS ahead ")
        if (spec.requiresBodyJoin) {
            sql.append("LEFT JOIN message_search_fts AS ahead_fts ON ahead_fts.rowid = ahead.message_meta_id ")
        }
        sql.append(
            "WHERE ahead.storage_state = 'PROVIDER_BACKED' " +
                "AND ahead.thread_id = m.thread_id " +
                "AND ahead.timestamp_millis $aheadRangeOp ? " +
                "AND (ahead.timestamp_millis $aheadStrictOp ? OR ahead.thread_id $aheadThreadOp ?) ",
        )
        args += pageTs
        args += pageTs
        args += cursor.pageCursorThreadId
        appendActiveFilters(
            sql,
            args,
            alias = "ahead",
            ftsAlias = "ahead_fts",
            spec = spec,
            includeArchiveFilter = false,
        )
        sql.append(") ")
    }
}

private fun appendArchiveFilterClause(
    sql: StringBuilder,
    args: MutableList<Any>,
    alias: String,
    spec: GroupedFilterQuerySpec,
) {
    when (spec.archiveFilterMode) {
        BoundedMessageQueryDao.ARCHIVE_FILTER_ACTIVE_ONLY -> {
            sql.append(
                "AND NOT EXISTS (" +
                    "SELECT 1 FROM thread_triage_state AS ts " +
                    "WHERE ts.is_archived = 1 AND ts.thread_key = 'thread:' || $alias.thread_id" +
                    ") ",
            )
        }
        BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS -> {
            val ids = spec.archivedThreadIds
            if (ids.isNotEmpty()) {
                sql.append("AND $alias.thread_id IN (")
                ids.forEachIndexed { index, threadId ->
                    if (index > 0) sql.append(", ")
                    sql.append("?")
                    args += threadId
                }
                sql.append(") ")
            }
        }
        BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS -> {
            sql.append(
                "AND EXISTS (" +
                    "SELECT 1 FROM thread_triage_state AS ts " +
                    "WHERE ts.is_archived = 1 AND ts.thread_key = 'thread:' || $alias.thread_id" +
                    ") ",
            )
        }
    }
}
