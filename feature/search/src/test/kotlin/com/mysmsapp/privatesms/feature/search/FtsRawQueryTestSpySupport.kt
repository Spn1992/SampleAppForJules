package com.mysmsapp.privatesms.feature.search

import androidx.sqlite.db.SupportSQLiteProgram
import androidx.sqlite.db.SupportSQLiteQuery

internal fun collectBoundArgs(query: SupportSQLiteQuery): List<Any?> {
    val args = MutableList<Any?>(query.argCount) { null }
    query.bindTo(
        object : SupportSQLiteProgram {
            override fun bindNull(index: Int) {
                args[index - 1] = null
            }

            override fun bindLong(
                index: Int,
                value: Long,
            ) {
                args[index - 1] = value
            }

            override fun bindDouble(
                index: Int,
                value: Double,
            ) {
                args[index - 1] = value
            }

            override fun bindString(
                index: Int,
                value: String,
            ) {
                args[index - 1] = value
            }

            override fun bindBlob(
                index: Int,
                value: ByteArray,
            ) {
                args[index - 1] = value
            }

            override fun clearBindings() {
                args.fill(null)
            }

            override fun close() = Unit
        },
    )
    return args
}

internal fun extractBatchedThreadIds(query: SupportSQLiteQuery): List<Long> {
    val sql = query.sql
    val marker = "AND m.thread_id IN ("
    val startIdx = sql.indexOf(marker)
    if (startIdx < 0) return emptyList()
    val endIdx = sql.indexOf(')', startIdx + marker.length)
    if (endIdx < 0) return emptyList()
    val placeholderCount = sql.substring(startIdx + marker.length, endIdx).count { it == '?' }
    val args = collectBoundArgs(query)
    return (1..placeholderCount).mapNotNull { idx -> (args.getOrNull(idx) as? Number)?.toLong() }
}

internal fun extractSimFilterTriple(query: SupportSQLiteQuery): Triple<Int?, Boolean, List<Int>> {
    val sql = query.sql
    val marker = "m.sim_slot = ?"
    val markerIdx = sql.indexOf(marker)
    if (markerIdx < 0) {
        return Triple(null, false, emptyList())
    }
    val argStart = sql.substring(0, markerIdx).count { it == '?' }
    val args = collectBoundArgs(query)
    val simSlot = (args.getOrNull(argStart) as? Number)?.toInt()
    val subMarker = "m.subscription_id IN ("
    val subStart = sql.indexOf(subMarker, markerIdx)
    if (subStart < 0) {
        return Triple(simSlot, false, emptyList())
    }
    val subEnd = sql.indexOf(')', subStart + subMarker.length)
    val subCount = sql.substring(subStart + subMarker.length, subEnd).count { it == '?' }
    val subIds =
        (1..subCount).mapNotNull { offset ->
            (args.getOrNull(argStart + offset) as? Number)?.toInt()
        }
    return Triple(simSlot, subIds.isNotEmpty(), subIds)
}

internal fun extractThreadCursorArgs(query: SupportSQLiteQuery): Triple<Long, Long?, Long> {
    val args = collectBoundArgs(query)
    val threadId = (args.getOrNull(1) as? Number)?.toLong() ?: -1L
    val sql = query.sql
    val hasCursor = sql.contains("AND (m.timestamp_millis < ?") || sql.contains("AND (m.timestamp_millis > ?")
    if (!hasCursor) {
        val defaultId = if (sql.contains("ORDER BY m.timestamp_millis ASC")) Long.MIN_VALUE else Long.MAX_VALUE
        return Triple(threadId, null, defaultId)
    }
    val cursorTimestamp = (args.getOrNull(args.size - 4) as? Number)?.toLong()
    val cursorMetaId = (args.getOrNull(args.size - 2) as? Number)?.toLong() ?: Long.MAX_VALUE
    return Triple(threadId, cursorTimestamp, cursorMetaId)
}
