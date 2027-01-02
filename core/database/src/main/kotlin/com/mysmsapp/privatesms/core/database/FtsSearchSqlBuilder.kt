package com.mysmsapp.privatesms.core.database

import androidx.sqlite.db.SimpleSQLiteQuery

/**
 * Filter specification for dynamic provider-backed FTS search queries.
 *
 * Only active predicates are emitted into SQL so SQLite avoids unnecessary correlated
 * subqueries (`single_message_overrides`, `classification_audit_records`,
 * `starred_messages`, `thread_triage_state`, and `vaulted_thread_rule` when the vault
 * snapshot is confirmed empty) and body `LIKE` clauses when those filters are inactive.
 */
data class FtsSearchQuerySpec(
    val ftsQuery: String,
    val minTimestampMillis: Long? = null,
    val maxTimestampMillis: Long? = null,
    val simSlot: Int? = null,
    val hasFallbackSubIds: Boolean = false,
    val fallbackSubIds: List<Int> = BoundedMessageQueryDao.EMPTY_SUB_ID_SENTINEL,
    val excludeVaultedRows: Boolean = true,
    val excludedVaultAddresses: List<String> = emptyList(),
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
    val archiveFilterMode: Int = BoundedMessageQueryDao.ARCHIVE_FILTER_NONE,
    val archivedThreadIds: List<Long> = BoundedMessageQueryDao.EMPTY_ARCHIVED_THREAD_ID_SENTINEL,
) {
    val requiresVaultSqlExclusion: Boolean
        get() = excludeVaultedRows || excludedVaultAddresses.isNotEmpty()
}

/**
 * Cursor and sort direction parameters for keyset-paginated FTS search queries.
 */
data class FtsSearchPageCursor(
    val isAsc: Boolean = false,
    val cursorTimestampMillis: Long? = null,
    val cursorId: Long = if (isAsc) Long.MIN_VALUE else Long.MAX_VALUE,
    val limit: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
)

/**
 * Builds parameterized SQLite queries for all five provider-backed FTS query families
 * (ungrouped metadata, ungrouped with body, grouped by thread, single-thread with body,
 * and chunked multi-thread with body) in ascending and descending order.
 *
 * Every query preserves `FROM message_search_fts AS fts CROSS JOIN message_meta AS m ON
 * m.message_meta_id = fts.rowid` so SQLite always scans `message_search_fts` before
 * looking up `message_meta` rows by primary key.
 */
object FtsSearchSqlBuilder {
    fun buildMetadataPageQuery(
        spec: FtsSearchQuerySpec,
        cursor: FtsSearchPageCursor = FtsSearchPageCursor(),
    ): SimpleSQLiteQuery {
        val sql = StringBuilder(768)
        val args = ArrayList<Any>(24)
        sql.append(
            "SELECT m.* FROM message_search_fts AS fts " +
                "CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid " +
                "WHERE message_search_fts MATCH ? " +
                "AND m.storage_state = 'PROVIDER_BACKED' ",
        )
        args += spec.ftsQuery
        appendFtsWhereFilters(
            sql = sql,
            args = args,
            spec = spec,
            options = FtsWhereFilterOptions(includeBodyFilters = false),
        )
        appendFtsRowCursor(sql, args, cursor)
        appendFtsRowOrderAndLimit(sql, args, cursor.isAsc, cursor.limit)
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    fun buildWithBodyPageQuery(
        spec: FtsSearchQuerySpec,
        cursor: FtsSearchPageCursor = FtsSearchPageCursor(),
    ): SimpleSQLiteQuery {
        val sql = StringBuilder(1024)
        val args = ArrayList<Any>(24)
        sql.append(
            "SELECT m.*, fts.searchable_body AS searchable_body " +
                "FROM message_search_fts AS fts " +
                "CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid " +
                "WHERE message_search_fts MATCH ? " +
                "AND m.storage_state = 'PROVIDER_BACKED' ",
        )
        args += spec.ftsQuery
        appendFtsWhereFilters(
            sql = sql,
            args = args,
            spec = spec,
            options = FtsWhereFilterOptions(includeBodyFilters = true),
        )
        appendFtsRowCursor(sql, args, cursor)
        appendFtsRowOrderAndLimit(sql, args, cursor.isAsc, cursor.limit)
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    fun buildGroupedPageQuery(
        spec: FtsSearchQuerySpec,
        cursor: FtsSearchPageCursor = FtsSearchPageCursor(),
    ): SimpleSQLiteQuery {
        val sql = StringBuilder(1024)
        val args = ArrayList<Any>(24)
        val groupAgg = if (cursor.isAsc) "MIN" else "MAX"
        sql.append(
            "SELECT m.*, COUNT(*) AS match_count, " +
                "$groupAgg(m.timestamp_millis) AS group_timestamp_millis " +
                "FROM message_search_fts AS fts " +
                "CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid " +
                "WHERE message_search_fts MATCH ? " +
                "AND m.storage_state = 'PROVIDER_BACKED' ",
        )
        args += spec.ftsQuery
        appendFtsWhereFilters(
            sql = sql,
            args = args,
            spec = spec,
            options =
                FtsWhereFilterOptions(
                    includeBodyFilters = true,
                    includeThreadVaultInWhere = false,
                    includeArchiveSubqueryInWhere = false,
                ),
        )
        sql.append("GROUP BY m.thread_id ")
        appendFtsGroupedHaving(sql, args, spec, cursor)
        if (cursor.isAsc) {
            sql.append("ORDER BY group_timestamp_millis ASC, m.thread_id ASC LIMIT ?")
        } else {
            sql.append("ORDER BY group_timestamp_millis DESC, m.thread_id DESC LIMIT ?")
        }
        args += cursor.limit.coerceAtLeast(1)
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    fun buildThreadWithBodyPageQuery(
        threadId: Long,
        spec: FtsSearchQuerySpec,
        cursor: FtsSearchPageCursor = FtsSearchPageCursor(),
    ): SimpleSQLiteQuery {
        val sql = StringBuilder(1024)
        val args = ArrayList<Any>(24)
        sql.append(
            "SELECT m.*, fts.searchable_body AS searchable_body " +
                "FROM message_search_fts AS fts " +
                "CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid " +
                "WHERE message_search_fts MATCH ? " +
                "AND m.storage_state = 'PROVIDER_BACKED' " +
                "AND m.thread_id = ? ",
        )
        args += spec.ftsQuery
        args += threadId
        appendFtsWhereFilters(
            sql = sql,
            args = args,
            spec = spec,
            options =
                FtsWhereFilterOptions(
                    includeBodyFilters = true,
                    includeArchiveFilter = false,
                ),
        )
        appendFtsRowCursor(sql, args, cursor)
        appendFtsRowOrderAndLimit(sql, args, cursor.isAsc, cursor.limit)
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    fun buildThreadsBatchWithBodyQuery(
        threadIds: List<Long>,
        spec: FtsSearchQuerySpec,
        isAsc: Boolean = false,
        limit: Int = BoundedMessageQueryDao.DEFAULT_PAGE_LIMIT,
    ): SimpleSQLiteQuery {
        require(threadIds.isNotEmpty()) { "threadIds must not be empty for batched thread FTS query" }
        val sql = StringBuilder(1024)
        val args = ArrayList<Any>(threadIds.size + 24)
        sql.append(
            "SELECT m.*, fts.searchable_body AS searchable_body " +
                "FROM message_search_fts AS fts " +
                "CROSS JOIN message_meta AS m ON m.message_meta_id = fts.rowid " +
                "WHERE message_search_fts MATCH ? " +
                "AND m.storage_state = 'PROVIDER_BACKED' " +
                "AND m.thread_id IN (",
        )
        args += spec.ftsQuery
        threadIds.forEachIndexed { index, threadId ->
            if (index > 0) sql.append(", ")
            sql.append("?")
            args += threadId
        }
        sql.append(") ")
        appendFtsWhereFilters(
            sql = sql,
            args = args,
            spec = spec,
            options =
                FtsWhereFilterOptions(
                    includeBodyFilters = true,
                    includeArchiveFilter = false,
                ),
        )
        if (isAsc) {
            sql.append("ORDER BY m.thread_id ASC, m.timestamp_millis ASC, m.message_meta_id ASC LIMIT ?")
        } else {
            sql.append("ORDER BY m.thread_id DESC, m.timestamp_millis DESC, m.message_meta_id DESC LIMIT ?")
        }
        args += limit.coerceAtLeast(1)
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }
}

private val FTS_AMOUNT_LIKE_PATTERNS =
    listOf("%₹%", "%rs%", "%inr%", "%$%", "%€%", "%£%", "%rupees%", "%usd%", "%eur%", "%gbp%")

private val FTS_LINK_LIKE_PATTERNS =
    listOf("%://%", "%www.%", "%.com%", "%.in%", "%.org%", "%.net%", "%.io%", "%.app%", "%.me%", "%.ly%")

private data class FtsWhereFilterOptions(
    val includeBodyFilters: Boolean,
    val includeThreadVaultInWhere: Boolean = true,
    val includeArchiveFilter: Boolean = true,
    val includeArchiveSubqueryInWhere: Boolean = true,
)

private fun appendFtsWhereFilters(
    sql: StringBuilder,
    args: MutableList<Any>,
    spec: FtsSearchQuerySpec,
    options: FtsWhereFilterOptions,
) {
    if (spec.requiresVaultSqlExclusion) {
        appendFtsVaultWhereClause(sql, args, spec, includeThreadCheck = options.includeThreadVaultInWhere)
    }
    appendFtsMetadataFilters(sql, args, spec)
    if (options.includeArchiveFilter) {
        appendFtsArchiveWhereClause(sql, args, spec, includeSubqueryModes = options.includeArchiveSubqueryInWhere)
    }
    if (spec.isOutbound != null) {
        sql.append("AND m.is_outbound = ? ")
        args += if (spec.isOutbound) 1 else 0
    }
    if (options.includeBodyFilters) {
        appendFtsBodyFilters(sql, spec)
    }
    appendFtsTailFilters(sql, args, spec)
}

private fun appendFtsVaultWhereClause(
    sql: StringBuilder,
    args: MutableList<Any>,
    spec: FtsSearchQuerySpec,
    includeThreadCheck: Boolean,
) {
    if (includeThreadCheck) {
        sql.append(
            "AND NOT EXISTS (" +
                "SELECT 1 FROM vaulted_thread_rule AS vtr " +
                "WHERE m.thread_id > 0 AND vtr.thread_id = m.thread_id" +
                ") ",
        )
    }
    sql.append(
        "AND NOT EXISTS (" +
            "SELECT 1 FROM vaulted_thread_rule AS vtr " +
            "WHERE m.normalized_address != '' AND vtr.normalized_address_key = m.normalized_address" +
            ") ",
    )
    val excluded = spec.excludedVaultAddresses
    if (excluded.isNotEmpty()) {
        sql.append("AND (m.normalized_address = '' OR m.normalized_address NOT IN (")
        excluded.forEachIndexed { index, address ->
            if (index > 0) sql.append(", ")
            sql.append("?")
            args += address
        }
        sql.append(")) ")
    }
}

private fun appendFtsMetadataFilters(
    sql: StringBuilder,
    args: MutableList<Any>,
    spec: FtsSearchQuerySpec,
) {
    if (spec.minTimestampMillis != null) {
        sql.append("AND m.timestamp_millis >= ? ")
        args += spec.minTimestampMillis
    }
    if (spec.maxTimestampMillis != null) {
        sql.append("AND m.timestamp_millis <= ? ")
        args += spec.maxTimestampMillis
    }
    appendFtsSimSlotFilter(sql, args, spec)
    if (spec.attachmentsOnly) {
        sql.append("AND (m.attachment_count > 0 OR m.mms_photo_count > 0) ")
    }
    if (spec.imagesOnly) {
        sql.append("AND m.mms_photo_count > 0 ")
    }
    if (spec.unreadOnly) {
        sql.append("AND m.is_read = 0 ")
    }
    if (spec.contactFilterPattern != null) {
        sql.append(
            "AND (m.display_title LIKE ? ESCAPE '\\' COLLATE NOCASE " +
                "OR m.address LIKE ? ESCAPE '\\' COLLATE NOCASE) ",
        )
        args += spec.contactFilterPattern
        args += spec.contactFilterPattern
    }
}

private fun appendFtsSimSlotFilter(
    sql: StringBuilder,
    args: MutableList<Any>,
    spec: FtsSearchQuerySpec,
) {
    val simSlot = spec.simSlot ?: return
    if (spec.hasFallbackSubIds && spec.fallbackSubIds.isNotEmpty()) {
        sql.append("AND (m.sim_slot = ? OR ((m.sim_slot IS NULL OR m.sim_slot <= 0) AND m.subscription_id IN (")
        args += simSlot
        spec.fallbackSubIds.forEachIndexed { index, subId ->
            if (index > 0) sql.append(", ")
            sql.append("?")
            args += subId
        }
        sql.append("))) ")
    } else {
        sql.append("AND m.sim_slot = ? ")
        args += simSlot
    }
}

private fun appendFtsArchiveWhereClause(
    sql: StringBuilder,
    args: MutableList<Any>,
    spec: FtsSearchQuerySpec,
    includeSubqueryModes: Boolean,
) {
    when (spec.archiveFilterMode) {
        BoundedMessageQueryDao.ARCHIVE_FILTER_ACTIVE_ONLY -> {
            if (includeSubqueryModes) {
                sql.append(
                    "AND NOT EXISTS (" +
                        "SELECT 1 FROM thread_triage_state AS ts " +
                        "WHERE ts.is_archived = 1 AND ts.thread_key = 'thread:' || m.thread_id" +
                        ") ",
                )
            }
        }
        BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS -> {
            val ids = spec.archivedThreadIds
            if (ids.isEmpty()) {
                sql.append("AND 1 = 0 ")
            } else {
                sql.append("AND m.thread_id IN (")
                ids.forEachIndexed { index, threadId ->
                    if (index > 0) sql.append(", ")
                    sql.append("?")
                    args += threadId
                }
                sql.append(") ")
            }
        }
        BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS -> {
            if (includeSubqueryModes) {
                sql.append(
                    "AND EXISTS (" +
                        "SELECT 1 FROM thread_triage_state AS ts " +
                        "WHERE ts.is_archived = 1 AND ts.thread_key = 'thread:' || m.thread_id" +
                        ") ",
                )
            }
        }
    }
}

private fun appendFtsBodyFilters(
    sql: StringBuilder,
    spec: FtsSearchQuerySpec,
) {
    val bodyExpr = "COALESCE(fts.searchable_body, m.preview_summary)"
    if (spec.amountOnly) {
        sql.append("AND (")
        FTS_AMOUNT_LIKE_PATTERNS.forEachIndexed { index, pattern ->
            if (index > 0) sql.append(" OR ")
            sql.append("$bodyExpr LIKE '$pattern'")
        }
        sql.append(") ")
    }
    if (spec.linksOnly) {
        sql.append("AND (")
        FTS_LINK_LIKE_PATTERNS.forEachIndexed { index, pattern ->
            if (index > 0) sql.append(" OR ")
            sql.append("$bodyExpr LIKE '$pattern'")
        }
        sql.append(") ")
    }
}

private fun appendFtsTailFilters(
    sql: StringBuilder,
    args: MutableList<Any>,
    spec: FtsSearchQuerySpec,
) {
    val canonicalIdExpr =
        "CASE m.protocol " +
            "WHEN 'SMS' THEN 'sms:' || m.provider_message_id " +
            "WHEN 'MMS' THEN 'mms:' || m.provider_message_id " +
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

private fun appendFtsRowCursor(
    sql: StringBuilder,
    args: MutableList<Any>,
    cursor: FtsSearchPageCursor,
) {
    val cursorTs = cursor.cursorTimestampMillis ?: return
    val cmp = if (cursor.isAsc) ">" else "<"
    sql.append("AND (m.timestamp_millis $cmp ? OR (m.timestamp_millis = ? AND m.message_meta_id $cmp ?)) ")
    args += cursorTs
    args += cursorTs
    args += cursor.cursorId
}

private fun appendFtsRowOrderAndLimit(
    sql: StringBuilder,
    args: MutableList<Any>,
    isAsc: Boolean,
    limit: Int,
) {
    if (isAsc) {
        sql.append("ORDER BY m.timestamp_millis ASC, m.message_meta_id ASC LIMIT ?")
    } else {
        sql.append("ORDER BY m.timestamp_millis DESC, m.message_meta_id DESC LIMIT ?")
    }
    args += limit.coerceAtLeast(1)
}

private fun appendFtsGroupedHaving(
    sql: StringBuilder,
    args: MutableList<Any>,
    spec: FtsSearchQuerySpec,
    cursor: FtsSearchPageCursor,
) {
    val conditions = ArrayList<String>(3)
    if (spec.requiresVaultSqlExclusion) {
        conditions +=
            "NOT EXISTS (" +
            "SELECT 1 FROM vaulted_thread_rule AS vtr " +
            "WHERE m.thread_id > 0 AND vtr.thread_id = m.thread_id" +
            ")"
    }
    when (spec.archiveFilterMode) {
        BoundedMessageQueryDao.ARCHIVE_FILTER_ACTIVE_ONLY ->
            conditions +=
                "NOT EXISTS (" +
                "SELECT 1 FROM thread_triage_state AS ts " +
                "WHERE ts.is_archived = 1 AND ts.thread_key = 'thread:' || m.thread_id" +
                ")"
        BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS ->
            conditions +=
                "EXISTS (" +
                "SELECT 1 FROM thread_triage_state AS ts " +
                "WHERE ts.is_archived = 1 AND ts.thread_key = 'thread:' || m.thread_id" +
                ")"
    }
    val cursorTs = cursor.cursorTimestampMillis
    if (cursorTs != null) {
        val groupAgg = if (cursor.isAsc) "MIN" else "MAX"
        val cmp = if (cursor.isAsc) ">" else "<"
        conditions += "($groupAgg(m.timestamp_millis) $cmp ? OR ($groupAgg(m.timestamp_millis) = ? AND m.thread_id $cmp ?))"
        args += cursorTs
        args += cursorTs
        args += cursor.cursorId
    }
    if (conditions.isNotEmpty()) {
        sql.append("HAVING ")
        conditions.forEachIndexed { index, condition ->
            if (index > 0) sql.append(" AND ")
            sql.append(condition)
        }
        sql.append(" ")
    }
}
