package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteException
import androidx.core.database.getIntOrNull
import androidx.core.database.getLongOrNull
import androidx.core.database.getStringOrNull
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.transaction
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.withLock

fun interface ArchiveViewerOpenHelperFactoryProvider {
    fun createFactory(rawKeyBytes: ByteArray): SupportSQLiteOpenHelper.Factory
}

object SqlCipherArchiveViewerFactoryProvider : ArchiveViewerOpenHelperFactoryProvider {
    private val nativeLibraryLoaded = AtomicBoolean(false)

    override fun createFactory(rawKeyBytes: ByteArray): SupportSQLiteOpenHelper.Factory {
        if (nativeLibraryLoaded.compareAndSet(false, true)) {
            System.loadLibrary("sqlcipher")
        }
        return SupportOpenHelperFactory(rawKeyBytes)
    }
}

/**
 * Ephemeral encrypted SQLCipher database with FTS5 full-text search index stored in app-private
 * cache and protected by a per-session random in-memory 256-bit key.
 *
 * Strictly read-only with respect to live Telephony and primary Room tables. Closing this store
 * closes SQLite, zeroes the in-memory 256-bit key, and immediately deletes the database file along
 * with its `-wal`, `-shm`, and `-journal` sidecars.
 */
@Suppress("TooManyFunctions")
class EphemeralArchiveViewerStore private constructor(
    val databaseFile: File,
    private val helper: SupportSQLiteOpenHelper,
    private val sessionKeyBytes: ByteArray,
    private val ftsEnabled: Boolean,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val resourcesClosed = AtomicBoolean(false)
    private val lifecycleLock = ReentrantReadWriteLock()
    private val uncachedPreviewMediaKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var summariesDirty: Boolean = false

    val isClosed: Boolean
        get() = closed.get()

    internal val dbFile: File
        get() = databaseFile

    internal fun isKeyZeroizedForTesting(): Boolean = sessionKeyBytes.all { it == 0.toByte() }

    internal fun insertMessageBatch(rows: List<ArchiveMessageInsertRow>) {
        if (rows.isEmpty()) return
        withOpenWriteLock {
            val db = helper.writableDatabase
            db.transaction {
                val messageStmt = db.compileStatement(INSERT_MESSAGE_SQL)
                val ftsStmt = if (ftsEnabled) db.compileStatement(INSERT_FTS_SQL) else null
                val mediaRefStmt = db.compileStatement(INSERT_MEDIA_REF_SQL)
                try {
                    rows.forEach { row -> insertSingleMessageRow(messageStmt, ftsStmt, mediaRefStmt, row) }
                } finally {
                    messageStmt.close()
                    ftsStmt?.close()
                    mediaRefStmt.close()
                }
            }
            summariesDirty = true
        }
    }

    private fun insertSingleMessageRow(
        messageStmt: androidx.sqlite.db.SupportSQLiteStatement,
        ftsStmt: androidx.sqlite.db.SupportSQLiteStatement?,
        mediaRefStmt: androidx.sqlite.db.SupportSQLiteStatement,
        row: ArchiveMessageInsertRow,
    ) {
        messageStmt.clearBindings()
        messageStmt.bindString(COL_CONV_KEY, row.conversationKey)
        messageStmt.bindString(COL_SENDER_LABEL, row.senderLabel)
        messageStmt.bindString(COL_SENDER_ADDRESS, row.senderAddress)
        messageStmt.bindLong(COL_TIMESTAMP_MS, row.timestampEpochMs)
        messageStmt.bindLong(COL_IS_INCOMING, if (row.isIncoming) 1L else 0L)
        messageStmt.bindString(COL_PROTOCOL, row.protocol.dbValue)
        messageStmt.bindString(COL_BODY, row.body)
        if (row.subject != null) messageStmt.bindString(COL_SUBJECT, row.subject) else messageStmt.bindNull(COL_SUBJECT)
        if (row.simSlot != null) messageStmt.bindLong(COL_SIM_SLOT, row.simSlot.toLong()) else messageStmt.bindNull(COL_SIM_SLOT)
        if (row.simLabel != null) messageStmt.bindString(COL_SIM_LABEL, row.simLabel) else messageStmt.bindNull(COL_SIM_LABEL)
        messageStmt.bindString(COL_STORAGE_SCOPE, row.storageScope.dbValue)
        messageStmt.bindString(COL_ATTACHMENTS_JSON, encodeAttachments(row.attachments))
        messageStmt.bindLong(COL_ATTACHMENT_COUNT, row.attachments.size.toLong())
        val rowId = messageStmt.executeInsert()
        if (rowId > 0L) {
            if (ftsStmt != null) {
                ftsStmt.clearBindings()
                ftsStmt.bindLong(FTS_COL_ROWID, rowId)
                ftsStmt.bindString(FTS_COL_SENDER_LABEL, row.senderLabel)
                ftsStmt.bindString(FTS_COL_SENDER_ADDRESS, row.senderAddress)
                ftsStmt.bindString(FTS_COL_BODY, row.body)
                ftsStmt.executeInsert()
            }
            for (attachment in row.attachments) {
                val mediaKey = attachment.previewMediaKey?.takeIf { it.isNotBlank() } ?: continue
                mediaRefStmt.clearBindings()
                mediaRefStmt.bindString(MEDIA_REF_COL_KEY, mediaKey)
                mediaRefStmt.bindLong(MEDIA_REF_COL_MESSAGE_ID, rowId)
                mediaRefStmt.executeInsert()
            }
        }
    }

    internal fun markConversationsAsVault(conversationKeys: Set<String>) {
        if (conversationKeys.isEmpty()) return
        withOpenWriteLock {
            val db = helper.writableDatabase
            db.transaction {
                val stmt = db.compileStatement(MARK_CONV_VAULT_SQL)
                try {
                    for (key in conversationKeys) {
                        stmt.clearBindings()
                        stmt.bindString(1, key)
                        stmt.executeUpdateDelete()
                    }
                } finally {
                    stmt.close()
                }
            }
            summariesDirty = true
        }
    }

    internal fun markAllConversationsAsVault() {
        withOpenWriteLock {
            val db = helper.writableDatabase
            db.transaction {
                val stmt = db.compileStatement(MARK_ALL_CONV_VAULT_SQL)
                try {
                    stmt.executeUpdateDelete()
                } finally {
                    stmt.close()
                }
            }
            summariesDirty = true
        }
    }

    internal fun putMediaPreviewBlob(
        mediaKey: String,
        contentType: String,
        previewBytes: ByteArray,
    ) {
        if (mediaKey.isBlank() || previewBytes.isEmpty()) return
        putMediaPreviewBlobBatch(
            listOf(
                ArchiveMediaBlob(
                    mediaKey = mediaKey,
                    contentType = contentType,
                    previewBytes = previewBytes,
                ),
            ),
        )
    }

    internal fun putMediaPreviewBlobBatch(blobs: List<ArchiveMediaBlob>) {
        if (blobs.isEmpty()) return
        withOpenWriteLock {
            val db = helper.writableDatabase
            db.transaction {
                val stmt = db.compileStatement(INSERT_MEDIA_BLOB_SQL)
                try {
                    for (blob in blobs) {
                        if (blob.mediaKey.isBlank() || blob.previewBytes.isEmpty()) continue
                        stmt.clearBindings()
                        stmt.bindString(MEDIA_COL_KEY, blob.mediaKey)
                        stmt.bindString(MEDIA_COL_CONTENT_TYPE, blob.contentType)
                        stmt.bindBlob(MEDIA_COL_PREVIEW_BYTES, blob.previewBytes)
                        stmt.executeInsert()
                        uncachedPreviewMediaKeys.remove(blob.mediaKey)
                    }
                } finally {
                    stmt.close()
                }
            }
        }
    }

    fun getMediaPreviewBlob(
        mediaKey: String,
        includeProtected: Boolean = false,
    ): ArchiveMediaBlob? =
        if (mediaKey.isBlank()) {
            null
        } else {
            withOpenReadLock { ArchiveMediaBlobQueries.queryMediaPreviewBlob(helper.readableDatabase, mediaKey, includeProtected) }
        }

    internal fun isMediaKeyProtectedOnly(mediaKey: String): Boolean =
        if (mediaKey.isBlank()) {
            false
        } else {
            try {
                withOpenReadLock { ArchiveMediaBlobQueries.queryIsMediaKeyProtectedOnly(helper.readableDatabase, mediaKey) }
            } catch (_: IllegalStateException) {
                false
            }
        }

    internal fun queryProtectedOnlyMediaKeys(): Set<String> =
        withOpenReadLock {
            ArchiveMediaBlobQueries.queryProtectedOnlyMediaKeys(helper.readableDatabase)
        }

    internal fun stripUncachedPreviewMediaKeys(uncachedKeys: Set<String>) {
        if (uncachedKeys.isEmpty()) return
        withOpenReadLock {
            uncachedPreviewMediaKeys.addAll(uncachedKeys)
        }
    }

    fun getStats(includeProtected: Boolean): ArchiveViewerStats =
        withFreshSummariesReadLock {
            val db = helper.readableDatabase
            db.query(SELECT_ARCHIVE_STATS_SQL).use { cursor ->
                if (!cursor.moveToFirst()) {
                    ArchiveViewerStats(
                        totalConversations = 0,
                        totalMessages = 0,
                        protectedMessageCount = 0,
                    )
                } else {
                    ArchiveViewerStats(
                        totalConversations = if (includeProtected) cursor.getInt(2) else cursor.getInt(0),
                        totalMessages = if (includeProtected) cursor.getInt(3) else cursor.getInt(1),
                        protectedMessageCount = cursor.getInt(4),
                    )
                }
            }
        }

    fun buildUnlockedRestorePreview(basePreview: RestoreArchivePreview): RestoreArchivePreview =
        withFreshSummariesReadLock {
            val db = helper.readableDatabase
            val messageAggregates = queryUnlockedMessageAggregates(db)
            val conversations = queryUnlockedConversationSummaries(db)
            basePreview.copy(
                smsCount = messageAggregates.smsCount,
                mmsCount = messageAggregates.mmsCount,
                attachmentCount = messageAggregates.attachmentCount,
                vaultAndTrashCount = messageAggregates.protectedCount,
                protectedVaultCount = messageAggregates.protectedCount,
                includesProtectedVault = messageAggregates.protectedCount > 0,
                conversations = conversations,
                earliestTimestampEpochMs = messageAggregates.earliestTimestampEpochMs,
                latestTimestampEpochMs = messageAggregates.latestTimestampEpochMs,
            )
        }

    private data class UnlockedMessageAggregates(
        val smsCount: Int,
        val mmsCount: Int,
        val protectedCount: Int,
        val attachmentCount: Int,
        val earliestTimestampEpochMs: Long?,
        val latestTimestampEpochMs: Long?,
    )

    private fun queryUnlockedMessageAggregates(db: SupportSQLiteDatabase): UnlockedMessageAggregates =
        db.query(SELECT_UNLOCKED_PREVIEW_AGGREGATES_SQL).use { cursor ->
            if (!cursor.moveToFirst()) {
                UnlockedMessageAggregates(
                    smsCount = 0,
                    mmsCount = 0,
                    protectedCount = 0,
                    attachmentCount = 0,
                    earliestTimestampEpochMs = null,
                    latestTimestampEpochMs = null,
                )
            } else {
                UnlockedMessageAggregates(
                    smsCount = cursor.getInt(0),
                    mmsCount = cursor.getInt(1),
                    protectedCount = cursor.getInt(2),
                    attachmentCount = cursor.getInt(3),
                    earliestTimestampEpochMs = cursor.getLongOrNull(4),
                    latestTimestampEpochMs = cursor.getLongOrNull(5),
                )
            }
        }

    private fun queryUnlockedConversationSummaries(db: SupportSQLiteDatabase): List<RestoreConversationSummary> {
        val summaries = mutableListOf<RestoreConversationSummary>()
        db
            .query(
                SELECT_UNLOCKED_PREVIEW_CONVERSATIONS_SQL,
                arrayOf(RestoreConversationKeyNormalizer.MAX_CONVERSATION_SUMMARIES),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    summaries += readRestoreConversationSummaryRow(cursor)
                }
            }
        return summaries
    }

    private fun readRestoreConversationSummaryRow(cursor: Cursor): RestoreConversationSummary {
        val convKey = cursor.getString(0)
        val senderLabel = cursor.getString(1)
        val body = cursor.getString(5)
        val subject = cursor.getStringOrNull(6)
        return RestoreConversationSummary(
            conversationKey = convKey,
            displayLabel = senderLabel.ifBlank { convKey },
            messageCount = cursor.getInt(2),
            earliestTimestampEpochMs = cursor.getLong(3),
            latestTimestampEpochMs = cursor.getLong(4),
            latestSnippet = RestoreConversationKeyNormalizer.truncateSnippet(body.ifBlank { subject.orEmpty() }),
            isProtected = cursor.getInt(7) == 1,
        )
    }

    fun getConversationsPage(
        includeProtected: Boolean,
        offset: Int = 0,
        limit: Int = DEFAULT_CONVERSATION_PAGE_SIZE,
    ): ArchiveViewerPage<ArchiveViewerConversation> =
        withFreshSummariesReadLock {
            val safeOffset = offset.coerceAtLeast(0)
            val safeLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
            val db = helper.readableDatabase
            val totalCountSql =
                if (includeProtected) {
                    SELECT_UNLOCKED_TOTAL_CONVERSATIONS_SQL
                } else {
                    SELECT_LOCKED_TOTAL_CONVERSATIONS_SQL
                }
            val totalCount = queryScalarInt(db, totalCountSql)
            val scopeFlag = if (includeProtected) 1 else 0

            val items = mutableListOf<ArchiveViewerConversation>()
            db.query(SELECT_CONVERSATIONS_PAGE_SQL, arrayOf<Any>(scopeFlag, safeLimit + 1, safeOffset)).use { cursor ->
                while (cursor.moveToNext()) {
                    items += readConversationRow(cursor)
                }
            }
            val hasMore = items.size > safeLimit
            val pageItems = if (hasMore) items.take(safeLimit) else items
            ArchiveViewerPage(
                items = pageItems,
                hasMore = hasMore,
                nextOffset = safeOffset + pageItems.size,
                totalCount = totalCount,
            )
        }

    private fun readConversationRow(cursor: Cursor): ArchiveViewerConversation {
        val convKey = cursor.getString(0)
        val senderLabel = cursor.getString(1)
        val body = cursor.getString(5)
        val subject = cursor.getStringOrNull(6)
        return ArchiveViewerConversation(
            conversationKey = convKey,
            displayLabel = senderLabel.ifBlank { convKey },
            senderAddress = cursor.getString(2),
            messageCount = cursor.getInt(3),
            latestTimestampEpochMs = cursor.getLong(4),
            latestSnippet = RestoreConversationKeyNormalizer.truncateSnippet(body.ifBlank { subject.orEmpty() }),
            hasVaultMessages = cursor.getInt(7) == 1,
            hasTrashMessages = cursor.getInt(8) == 1,
        )
    }

    fun getMessagesPage(
        conversationKey: String,
        includeProtected: Boolean,
        offset: Int = 0,
        limit: Int = DEFAULT_MESSAGE_PAGE_SIZE,
    ): ArchiveViewerPage<ArchiveViewerMessage> =
        withOpenReadLock {
            val safeOffset = offset.coerceAtLeast(0)
            val safeLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
            val db = helper.readableDatabase
            val scopeClause = scopeWhereClause(includeProtected)

            val totalCount =
                db
                    .query(
                        "SELECT COUNT(*) FROM viewer_messages WHERE conversation_key = ? AND $scopeClause",
                        arrayOf(conversationKey),
                    ).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getInt(0) else 0
                    }

            val sql =
                """
                SELECT
                    id,
                    conversation_key,
                    sender_label,
                    sender_address,
                    timestamp_ms,
                    is_incoming,
                    protocol,
                    body,
                    subject,
                    sim_slot,
                    sim_label,
                    storage_scope,
                    attachments_json
                FROM viewer_messages
                WHERE conversation_key = ?
                  AND $scopeClause
                ORDER BY timestamp_ms ASC, id ASC
                LIMIT ? OFFSET ?
                """.trimIndent()

            val items = mutableListOf<ArchiveViewerMessage>()
            db.query(sql, arrayOf<Any>(conversationKey, safeLimit + 1, safeOffset)).use { cursor ->
                while (cursor.moveToNext()) {
                    items += readMessageRow(cursor, uncachedPreviewMediaKeys)
                }
            }
            val hasMore = items.size > safeLimit
            val pageItems = if (hasMore) items.take(safeLimit) else items
            ArchiveViewerPage(
                items = pageItems,
                hasMore = hasMore,
                nextOffset = safeOffset + pageItems.size,
                totalCount = totalCount,
            )
        }

    internal fun readConversationMessagesBatch(
        conversationKey: String,
        includeProtected: Boolean,
        afterTimestampMs: Long?,
        afterId: Long,
        limit: Int,
    ): List<ArchiveViewerMessage> =
        withOpenReadLock {
            queryConversationMessagesBatch(
                db = helper.readableDatabase,
                conversationKey = conversationKey,
                includeProtected = includeProtected,
                afterTimestampMs = afterTimestampMs,
                afterId = afterId,
                limit = limit,
                uncachedPreviewMediaKeys = uncachedPreviewMediaKeys,
            )
        }

    fun searchMessages(
        query: String,
        includeProtected: Boolean,
        offset: Int = 0,
        limit: Int = DEFAULT_SEARCH_PAGE_SIZE,
    ): ArchiveViewerPage<ArchiveViewerSearchHit> =
        withOpenReadLock {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                return@withOpenReadLock ArchiveViewerPage(
                    items = emptyList(),
                    hasMore = false,
                    nextOffset = 0,
                    totalCount = 0,
                )
            }
            val safeOffset = offset.coerceAtLeast(0)
            val safeLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
            val db = helper.readableDatabase
            val scopeClause = scopeWhereClause(includeProtected, tableAlias = "m.")
            val terms = extractSearchTerms(trimmed)
            if (terms.isEmpty()) {
                return@withOpenReadLock ArchiveViewerPage(
                    items = emptyList(),
                    hasMore = false,
                    nextOffset = 0,
                    totalCount = 0,
                )
            }

            val ftsQuery = buildFts5MatchQuery(terms)
            val request =
                SearchPageRequest(
                    rawQuery = trimmed,
                    ftsQuery = ftsQuery,
                    terms = terms,
                    scopeClause = scopeClause,
                    offset = safeOffset,
                    limit = safeLimit,
                )
            if (ftsEnabled && ftsQuery.isNotEmpty()) {
                executeFtsSearch(db, request)
            } else {
                executeLikeFallbackSearch(db, request)
            }
        }

    private data class SearchPageRequest(
        val rawQuery: String,
        val ftsQuery: String,
        val terms: List<String>,
        val scopeClause: String,
        val offset: Int,
        val limit: Int,
    )

    private fun executeFtsSearch(
        db: SupportSQLiteDatabase,
        request: SearchPageRequest,
    ): ArchiveViewerPage<ArchiveViewerSearchHit> {
        val countSql =
            """
            SELECT COUNT(*)
            FROM viewer_messages_fts f
            INNER JOIN viewer_messages m ON m.id = f.rowid
            WHERE viewer_messages_fts MATCH ?
              AND ${request.scopeClause}
            """.trimIndent()
        val totalCount =
            db.query(countSql, arrayOf(request.ftsQuery)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }

        val querySql =
            """
            SELECT
                m.id,
                m.conversation_key,
                m.sender_label,
                m.sender_address,
                m.timestamp_ms,
                m.body,
                m.storage_scope
            FROM viewer_messages_fts f
            INNER JOIN viewer_messages m ON m.id = f.rowid
            WHERE viewer_messages_fts MATCH ?
              AND ${request.scopeClause}
            ORDER BY m.timestamp_ms DESC, m.id DESC
            LIMIT ? OFFSET ?
            """.trimIndent()

        val hits = mutableListOf<ArchiveViewerSearchHit>()
        db.query(querySql, arrayOf<Any>(request.ftsQuery, request.limit + 1, request.offset)).use { cursor ->
            while (cursor.moveToNext()) {
                hits += readSearchHitRow(cursor, request.terms)
            }
        }
        return buildSearchPage(hits, request.offset, request.limit, totalCount)
    }

    private fun executeLikeFallbackSearch(
        db: SupportSQLiteDatabase,
        request: SearchPageRequest,
    ): ArchiveViewerPage<ArchiveViewerSearchHit> {
        val (combinedTermClause, termArgs) = buildLikeClauses(request.terms.ifEmpty { listOf(request.rawQuery) })
        val countSql =
            "SELECT COUNT(*) FROM viewer_messages m WHERE ${request.scopeClause} AND $combinedTermClause"
        val totalCount =
            db.query(countSql, termArgs.toTypedArray()).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }

        val querySql =
            """
            SELECT m.id, m.conversation_key, m.sender_label, m.sender_address, m.timestamp_ms, m.body, m.storage_scope
            FROM viewer_messages m
            WHERE ${request.scopeClause}
              AND $combinedTermClause
            ORDER BY m.timestamp_ms DESC, m.id DESC
            LIMIT ? OFFSET ?
            """.trimIndent()
        val queryArgs =
            ArrayList<Any>(termArgs.size + 2).apply {
                addAll(termArgs)
                add(request.limit + 1)
                add(request.offset)
            }
        val hits = mutableListOf<ArchiveViewerSearchHit>()
        db.query(querySql, queryArgs.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                hits += readSearchHitRow(cursor, request.terms)
            }
        }
        return buildSearchPage(hits, request.offset, request.limit, totalCount)
    }

    fun markClosed() {
        closed.set(true)
    }

    override fun close() {
        closed.set(true)
        if (!resourcesClosed.compareAndSet(false, true)) return
        lifecycleLock.writeLock().withLock {
            try {
                uncachedPreviewMediaKeys.clear()
                helper.close()
            } finally {
                SecretMemory.zeroize(sessionKeyBytes)
                BackupArchiveViewerCacheCleaner.deleteDatabaseFiles(databaseFile)
            }
        }
    }

    internal fun explainQueryPlanForTesting(
        sql: String,
        bindArgs: Array<Any> = emptyArray(),
    ): List<String> =
        withFreshSummariesReadLock {
            val db = helper.readableDatabase
            val details = mutableListOf<String>()
            db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
                val detailColumn = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
                while (cursor.moveToNext()) {
                    details += cursor.getString(detailColumn)
                }
            }
            details
        }

    private fun rebuildSummariesLocked(db: SupportSQLiteDatabase) {
        db.transaction {
            db.execSQL(DELETE_CONVERSATION_SUMMARIES_SQL)
            db.execSQL(POPULATE_LOCKED_CONVERSATION_SUMMARIES_SQL)
            db.execSQL(POPULATE_UNLOCKED_CONVERSATION_SUMMARIES_SQL)
            db.execSQL(REPLACE_ARCHIVE_STATS_SQL)
        }
    }

    private inline fun <T> withOpenReadLock(block: () -> T): T {
        checkNotClosed()
        return lifecycleLock.readLock().withLock {
            checkNotClosed()
            block()
        }
    }

    private inline fun <T> withOpenWriteLock(block: () -> T): T {
        checkNotClosed()
        return lifecycleLock.writeLock().withLock {
            checkNotClosed()
            block()
        }
    }

    private inline fun <T> withFreshSummariesReadLock(block: () -> T): T {
        checkNotClosed()
        lifecycleLock.readLock().lock()
        var fastPathCompleted = false
        try {
            checkNotClosed()
            if (!summariesDirty) {
                fastPathCompleted = true
                return block()
            }
        } finally {
            lifecycleLock.readLock().unlock()
        }

        if (fastPathCompleted) {
            error("Unreachable")
        }

        lifecycleLock.writeLock().lock()
        var readLockAcquired = false
        try {
            checkNotClosed()
            if (summariesDirty) {
                rebuildSummariesLocked(helper.writableDatabase)
                summariesDirty = false
            }
            lifecycleLock.readLock().lock()
            readLockAcquired = true
        } finally {
            lifecycleLock.writeLock().unlock()
        }
        return try {
            checkNotClosed()
            block()
        } finally {
            if (readLockAcquired) {
                lifecycleLock.readLock().unlock()
            }
        }
    }

    private fun checkNotClosed() {
        check(!closed.get()) { "EphemeralArchiveViewerStore has already been closed" }
    }

    companion object {
        private const val DB_VERSION = 1
        private const val KEY_BYTES_LENGTH = 32
        const val DEFAULT_CONVERSATION_PAGE_SIZE = 50
        const val DEFAULT_MESSAGE_PAGE_SIZE = 60
        const val DEFAULT_SEARCH_PAGE_SIZE = 40
        const val DEFAULT_EXPORT_BATCH_SIZE = 100
        internal const val MAX_PAGE_SIZE = 200

        private const val COL_CONV_KEY = 1
        private const val COL_SENDER_LABEL = 2
        private const val COL_SENDER_ADDRESS = 3
        private const val COL_TIMESTAMP_MS = 4
        private const val COL_IS_INCOMING = 5
        private const val COL_PROTOCOL = 6
        private const val COL_BODY = 7
        private const val COL_SUBJECT = 8
        private const val COL_SIM_SLOT = 9
        private const val COL_SIM_LABEL = 10
        private const val COL_STORAGE_SCOPE = 11
        private const val COL_ATTACHMENTS_JSON = 12
        private const val COL_ATTACHMENT_COUNT = 13

        private const val FTS_COL_ROWID = 1
        private const val FTS_COL_SENDER_LABEL = 2
        private const val FTS_COL_SENDER_ADDRESS = 3
        private const val FTS_COL_BODY = 4

        private const val MEDIA_COL_KEY = 1
        private const val MEDIA_COL_CONTENT_TYPE = 2
        private const val MEDIA_COL_PREVIEW_BYTES = 3

        private const val MEDIA_REF_COL_KEY = 1
        private const val MEDIA_REF_COL_MESSAGE_ID = 2

        private const val CREATE_MESSAGES_TABLE_SQL =
            """
            CREATE TABLE viewer_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                conversation_key TEXT NOT NULL,
                sender_label TEXT NOT NULL,
                sender_address TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                is_incoming INTEGER NOT NULL,
                protocol TEXT NOT NULL,
                body TEXT NOT NULL,
                subject TEXT,
                sim_slot INTEGER,
                sim_label TEXT,
                storage_scope TEXT NOT NULL,
                attachments_json TEXT NOT NULL,
                attachment_count INTEGER NOT NULL DEFAULT 0
            )
            """

        private const val CREATE_CONV_TIME_INDEX_SQL =
            """
            CREATE INDEX idx_viewer_messages_conv_time
            ON viewer_messages (conversation_key, timestamp_ms, id)
            """

        private const val CREATE_SCOPE_CONV_TIME_INDEX_SQL =
            """
            CREATE INDEX idx_viewer_messages_scope_conv_time
            ON viewer_messages (storage_scope, conversation_key, timestamp_ms DESC, id DESC)
            """

        private const val CREATE_CONVERSATION_SUMMARIES_TABLE_SQL =
            """
            CREATE TABLE viewer_conversation_summaries (
                include_protected INTEGER NOT NULL,
                conversation_key TEXT NOT NULL,
                sender_label TEXT NOT NULL,
                sender_label_lower TEXT NOT NULL,
                sender_address TEXT NOT NULL,
                message_count INTEGER NOT NULL,
                earliest_ts INTEGER NOT NULL,
                latest_ts INTEGER NOT NULL,
                body TEXT NOT NULL,
                subject TEXT,
                has_vault INTEGER NOT NULL,
                has_trash INTEGER NOT NULL,
                has_protected INTEGER NOT NULL,
                PRIMARY KEY (include_protected, conversation_key)
            )
            """

        private const val CREATE_CONV_SUMMARIES_PAGE_INDEX_SQL =
            """
            CREATE INDEX idx_viewer_conv_summaries_page
            ON viewer_conversation_summaries (include_protected, latest_ts DESC, conversation_key ASC)
            """

        private const val CREATE_CONV_SUMMARIES_PREVIEW_INDEX_SQL =
            """
            CREATE INDEX idx_viewer_conv_summaries_preview
            ON viewer_conversation_summaries (include_protected, latest_ts DESC, sender_label_lower ASC, conversation_key ASC)
            """

        private const val INSERT_MESSAGE_SQL =
            """
            INSERT INTO viewer_messages (
                conversation_key,
                sender_label,
                sender_address,
                timestamp_ms,
                is_incoming,
                protocol,
                body,
                subject,
                sim_slot,
                sim_label,
                storage_scope,
                attachments_json,
                attachment_count
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """

        private const val INSERT_FTS_SQL =
            """
            INSERT INTO viewer_messages_fts (rowid, sender_label, sender_address, body)
            VALUES (?, ?, ?, ?)
            """

        private const val MARK_CONV_VAULT_SQL =
            """
            UPDATE viewer_messages
            SET storage_scope = 'VAULT'
            WHERE conversation_key = ?
              AND storage_scope = 'INBOX'
            """

        private const val MARK_ALL_CONV_VAULT_SQL =
            """
            UPDATE viewer_messages
            SET storage_scope = 'VAULT'
            WHERE storage_scope = 'INBOX'
            """

        private const val DELETE_CONVERSATION_SUMMARIES_SQL =
            "DELETE FROM viewer_conversation_summaries"

        internal const val SELECT_ARCHIVE_STATS_SQL =
            """
            SELECT
                locked_total_conversations,
                locked_total_messages,
                unlocked_total_conversations,
                unlocked_total_messages,
                protected_message_count
            FROM viewer_archive_stats
            WHERE id = 1
            """

        internal const val SELECT_LOCKED_TOTAL_CONVERSATIONS_SQL =
            "SELECT locked_total_conversations FROM viewer_archive_stats WHERE id = 1"

        internal const val SELECT_UNLOCKED_TOTAL_CONVERSATIONS_SQL =
            "SELECT unlocked_total_conversations FROM viewer_archive_stats WHERE id = 1"

        internal const val SELECT_CONVERSATIONS_PAGE_SQL =
            """
            SELECT
                conversation_key,
                sender_label,
                sender_address,
                message_count,
                latest_ts,
                body,
                subject,
                has_vault,
                has_trash
            FROM viewer_conversation_summaries
            WHERE include_protected = ?
            ORDER BY latest_ts DESC, conversation_key ASC
            LIMIT ? OFFSET ?
            """

        internal const val SELECT_UNLOCKED_PREVIEW_AGGREGATES_SQL =
            """
            SELECT
                unlocked_sms_count,
                unlocked_mms_count,
                protected_message_count,
                unlocked_attachment_count,
                unlocked_earliest_ts,
                unlocked_latest_ts
            FROM viewer_archive_stats
            WHERE id = 1
            """

        internal const val SELECT_UNLOCKED_PREVIEW_CONVERSATIONS_SQL =
            """
            SELECT
                conversation_key,
                sender_label,
                message_count,
                earliest_ts,
                latest_ts,
                body,
                subject,
                has_protected
            FROM viewer_conversation_summaries
            WHERE include_protected = 1
            ORDER BY latest_ts DESC, sender_label_lower ASC, conversation_key ASC
            LIMIT ?
            """

        private val SEARCH_WHITESPACE_REGEX = Regex("\\s+")
        private val SEARCH_PUNCTUATION_REGEX = Regex("[\"'()*^:]")

        fun open(
            context: Context,
            cacheRoot: File = context.cacheDir,
            factoryProvider: ArchiveViewerOpenHelperFactoryProvider = SqlCipherArchiveViewerFactoryProvider,
        ): EphemeralArchiveViewerStore {
            val dbFile = BackupArchiveViewerCacheCleaner.newEphemeralDatabaseFile(cacheRoot)
            val keyBytes = ByteArray(KEY_BYTES_LENGTH).also { SecureRandom().nextBytes(it) }
            val ftsFlag = AtomicBoolean(false)
            val callback =
                object : SupportSQLiteOpenHelper.Callback(DB_VERSION) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(CREATE_MESSAGES_TABLE_SQL)
                        db.execSQL(CREATE_CONV_TIME_INDEX_SQL)
                        db.execSQL(CREATE_SCOPE_CONV_TIME_INDEX_SQL)
                        db.execSQL(CREATE_CONVERSATION_SUMMARIES_TABLE_SQL)
                        db.execSQL(CREATE_CONV_SUMMARIES_PAGE_INDEX_SQL)
                        db.execSQL(CREATE_CONV_SUMMARIES_PREVIEW_INDEX_SQL)
                        db.execSQL(CREATE_ARCHIVE_STATS_TABLE_SQL)
                        db.execSQL(INIT_ARCHIVE_STATS_ROW_SQL)
                        db.execSQL(CREATE_MEDIA_BLOBS_TABLE_SQL)
                        db.execSQL(CREATE_MEDIA_REFS_TABLE_SQL)
                        try {
                            db.execSQL(CREATE_FTS5_TABLE_SQL)
                            ftsFlag.set(true)
                        } catch (_: SQLiteException) {
                            ftsFlag.set(false)
                        }
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                }

            var helper: SupportSQLiteOpenHelper? = null
            var opened = false
            try {
                val factory = factoryProvider.createFactory(keyBytes)
                val config =
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbFile.absolutePath)
                        .callback(callback)
                        .build()
                helper = factory.create(config)
                // Force database creation so schema & FTS5 availability are established immediately.
                helper.writableDatabase
                return EphemeralArchiveViewerStore(
                    databaseFile = dbFile,
                    helper = helper,
                    sessionKeyBytes = keyBytes,
                    ftsEnabled = ftsFlag.get(),
                ).also { opened = true }
            } finally {
                if (!opened) {
                    runCatching { helper?.close() }
                    SecretMemory.zeroize(keyBytes)
                    BackupArchiveViewerCacheCleaner.deleteDatabaseFiles(dbFile)
                }
            }
        }

        internal fun extractSearchTerms(query: String): List<String> =
            query
                .trim()
                .split(SEARCH_WHITESPACE_REGEX)
                .map { token -> token.replace(SEARCH_PUNCTUATION_REGEX, "").trim() }
                .filter { it.isNotEmpty() }
                .distinct()

        internal fun buildFts5MatchQuery(terms: List<String>): String = terms.joinToString(separator = " ") { token -> "\"$token\"*" }

        internal fun findMatchRanges(
            text: String,
            terms: List<String>,
        ): List<IntRange> {
            if (text.isEmpty() || terms.isEmpty()) return emptyList()
            val lowerText = text.lowercase(Locale.ROOT)
            val ranges = mutableListOf<IntRange>()
            for (term in terms) {
                val lowerTerm = term.lowercase(Locale.ROOT)
                if (lowerTerm.isEmpty()) continue
                var startIdx = 0
                while (startIdx < lowerText.length) {
                    val found = lowerText.indexOf(lowerTerm, startIndex = startIdx)
                    if (found < 0) break
                    ranges += found until (found + lowerTerm.length)
                    startIdx = found + lowerTerm.length
                }
            }
            if (ranges.size <= 1) return ranges
            val sorted = ranges.sortedBy { it.first }
            val merged = mutableListOf<IntRange>()
            var current = sorted.first()
            for (i in 1 until sorted.size) {
                val next = sorted[i]
                if (next.first <= current.last + 1) {
                    current = current.first..maxOf(current.last, next.last)
                } else {
                    merged += current
                    current = next
                }
            }
            merged += current
            return merged
        }
    }
}

private val attachmentsJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

private fun buildLikeClauses(effectiveTerms: List<String>): Pair<String, List<Any>> {
    val termClauses = mutableListOf<String>()
    val termArgs = mutableListOf<Any>()
    for (term in effectiveTerms) {
        val escaped = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val likePattern = "%$escaped%"
        termClauses += "(m.body LIKE ? ESCAPE '\\' OR m.sender_label LIKE ? ESCAPE '\\' OR m.sender_address LIKE ? ESCAPE '\\')"
        termArgs += likePattern
        termArgs += likePattern
        termArgs += likePattern
    }
    return termClauses.joinToString(" AND ") to termArgs
}

private fun buildSearchPage(
    hits: List<ArchiveViewerSearchHit>,
    offset: Int,
    limit: Int,
    totalCount: Int,
): ArchiveViewerPage<ArchiveViewerSearchHit> {
    val hasMore = hits.size > limit
    val pageItems = if (hasMore) hits.take(limit) else hits
    return ArchiveViewerPage(
        items = pageItems,
        hasMore = hasMore,
        nextOffset = offset + pageItems.size,
        totalCount = totalCount,
    )
}

private fun scopeWhereClause(
    includeProtected: Boolean,
    tableAlias: String = "",
): String =
    if (includeProtected) {
        "1 = 1"
    } else {
        "${tableAlias}storage_scope = '${ArchiveMessageScope.INBOX.dbValue}'"
    }

private fun queryScalarInt(
    db: SupportSQLiteDatabase,
    sql: String,
): Int =
    db.query(sql).use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else 0
    }

private fun encodeAttachments(attachments: List<ArchiveAttachmentMetadata>): String =
    if (attachments.isEmpty()) "[]" else attachmentsJson.encodeToString(attachments)

private fun decodeAttachments(raw: String): List<ArchiveAttachmentMetadata> =
    if (raw.isBlank() || raw == "[]") {
        emptyList()
    } else {
        runCatching { attachmentsJson.decodeFromString<List<ArchiveAttachmentMetadata>>(raw) }
            .getOrDefault(emptyList())
    }

private fun readMessageRow(
    cursor: Cursor,
    uncachedPreviewMediaKeys: Set<String>,
): ArchiveViewerMessage {
    val decodedAttachments = decodeAttachments(cursor.getString(12))
    val filteredAttachments =
        if (uncachedPreviewMediaKeys.isEmpty() || decodedAttachments.isEmpty()) {
            decodedAttachments
        } else {
            decodedAttachments.map { attachment ->
                if (attachment.previewMediaKey != null && attachment.previewMediaKey in uncachedPreviewMediaKeys) {
                    attachment.copy(previewMediaKey = null)
                } else {
                    attachment
                }
            }
        }
    return ArchiveViewerMessage(
        id = cursor.getLong(0),
        conversationKey = cursor.getString(1),
        senderLabel = cursor.getString(2),
        senderAddress = cursor.getString(3),
        timestampEpochMs = cursor.getLong(4),
        isIncoming = cursor.getInt(5) == 1,
        protocol = ArchiveMessageProtocol.fromDbValue(cursor.getString(6)),
        body = cursor.getString(7),
        subject = cursor.getStringOrNull(8),
        simSlot = cursor.getIntOrNull(9),
        simLabel = cursor.getStringOrNull(10),
        storageScope = ArchiveMessageScope.fromDbValue(cursor.getString(11)),
        attachments = filteredAttachments,
    )
}

private fun readSearchHitRow(
    cursor: Cursor,
    terms: List<String>,
): ArchiveViewerSearchHit {
    val senderLabel = cursor.getString(2)
    val body = cursor.getString(5)
    return ArchiveViewerSearchHit(
        messageId = cursor.getLong(0),
        conversationKey = cursor.getString(1),
        senderLabel = senderLabel,
        senderAddress = cursor.getString(3),
        timestampEpochMs = cursor.getLong(4),
        body = body,
        storageScope = ArchiveMessageScope.fromDbValue(cursor.getString(6)),
        senderMatchRanges = EphemeralArchiveViewerStore.findMatchRanges(senderLabel, terms),
        bodyMatchRanges = EphemeralArchiveViewerStore.findMatchRanges(body, terms),
    )
}

private const val CREATE_ARCHIVE_STATS_TABLE_SQL =
    """
    CREATE TABLE viewer_archive_stats (
        id INTEGER PRIMARY KEY CHECK (id = 1),
        locked_total_conversations INTEGER NOT NULL,
        locked_total_messages INTEGER NOT NULL,
        unlocked_total_conversations INTEGER NOT NULL,
        unlocked_total_messages INTEGER NOT NULL,
        protected_message_count INTEGER NOT NULL,
        unlocked_sms_count INTEGER NOT NULL,
        unlocked_mms_count INTEGER NOT NULL,
        unlocked_attachment_count INTEGER NOT NULL,
        unlocked_earliest_ts INTEGER,
        unlocked_latest_ts INTEGER
    )
    """

private const val INIT_ARCHIVE_STATS_ROW_SQL =
    """
    INSERT INTO viewer_archive_stats (
        id,
        locked_total_conversations,
        locked_total_messages,
        unlocked_total_conversations,
        unlocked_total_messages,
        protected_message_count,
        unlocked_sms_count,
        unlocked_mms_count,
        unlocked_attachment_count,
        unlocked_earliest_ts,
        unlocked_latest_ts
    ) VALUES (1, 0, 0, 0, 0, 0, 0, 0, 0, NULL, NULL)
    """

private const val CREATE_FTS5_TABLE_SQL =
    """
    CREATE VIRTUAL TABLE viewer_messages_fts USING fts5(
        sender_label,
        sender_address,
        body,
        content='viewer_messages',
        content_rowid='id',
        tokenize='unicode61'
    )
    """

private const val CREATE_MEDIA_BLOBS_TABLE_SQL =
    """
    CREATE TABLE archive_media_blobs (
        media_key TEXT PRIMARY KEY NOT NULL,
        content_type TEXT NOT NULL,
        preview_bytes BLOB NOT NULL
    )
    """

private const val CREATE_MEDIA_REFS_TABLE_SQL =
    """
    CREATE TABLE viewer_media_refs (
        media_key TEXT NOT NULL,
        message_id INTEGER NOT NULL,
        PRIMARY KEY (media_key, message_id)
    )
    """

private const val INSERT_MEDIA_REF_SQL =
    """
    INSERT OR IGNORE INTO viewer_media_refs (
        media_key,
        message_id
    ) VALUES (?, ?)
    """

private const val INSERT_MEDIA_BLOB_SQL =
    """
    INSERT OR REPLACE INTO archive_media_blobs (
        media_key,
        content_type,
        preview_bytes
    ) VALUES (?, ?, ?)
    """

private const val SELECT_MEDIA_BLOB_SQL =
    """
    SELECT
        b.content_type,
        b.preview_bytes,
        CASE
            WHEN EXISTS (
                SELECT 1
                FROM viewer_media_refs r
                INNER JOIN viewer_messages m ON m.id = r.message_id
                WHERE r.media_key = b.media_key
                  AND m.storage_scope = 'INBOX'
            ) OR NOT EXISTS (
                SELECT 1
                FROM viewer_media_refs r
                WHERE r.media_key = b.media_key
            ) THEN 0
            ELSE 1
        END AS is_protected_only
    FROM archive_media_blobs b
    WHERE b.media_key = ?
    """

private const val SELECT_MEDIA_KEY_PROTECTED_ONLY_SQL =
    """
    SELECT
        CASE
            WHEN EXISTS (
                SELECT 1
                FROM viewer_media_refs r
                INNER JOIN viewer_messages m ON m.id = r.message_id
                WHERE r.media_key = ?
                  AND m.storage_scope = 'INBOX'
            ) OR NOT EXISTS (
                SELECT 1
                FROM viewer_media_refs r
                WHERE r.media_key = ?
            ) THEN 0
            ELSE 1
        END AS is_protected_only
    """

private const val SELECT_PROTECTED_ONLY_MEDIA_KEYS_SQL =
    """
    SELECT r.media_key
    FROM viewer_media_refs r
    INNER JOIN viewer_messages m ON m.id = r.message_id
    GROUP BY r.media_key
    HAVING MAX(CASE WHEN m.storage_scope = 'INBOX' THEN 1 ELSE 0 END) = 0
    """

private object ArchiveMediaBlobQueries {
    fun queryMediaPreviewBlob(
        db: SupportSQLiteDatabase,
        mediaKey: String,
        includeProtected: Boolean,
    ): ArchiveMediaBlob? =
        db.query(SELECT_MEDIA_BLOB_SQL, arrayOf(mediaKey)).use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                val contentType = cursor.getString(0)
                val bytes = cursor.getBlob(1)
                val isProtectedOnly = cursor.getInt(2) == 1
                val isBlockedByLock = !includeProtected && isProtectedOnly
                if (isBlockedByLock || bytes == null || bytes.isEmpty()) {
                    null
                } else {
                    ArchiveMediaBlob(
                        mediaKey = mediaKey,
                        contentType = contentType,
                        previewBytes = bytes,
                        isProtectedOnly = isProtectedOnly,
                    )
                }
            }
        }

    fun queryIsMediaKeyProtectedOnly(
        db: SupportSQLiteDatabase,
        mediaKey: String,
    ): Boolean =
        db.query(SELECT_MEDIA_KEY_PROTECTED_ONLY_SQL, arrayOf(mediaKey, mediaKey)).use { cursor ->
            cursor.moveToFirst() && cursor.getInt(0) == 1
        }

    fun queryProtectedOnlyMediaKeys(db: SupportSQLiteDatabase): Set<String> {
        val protectedKeys = HashSet<String>()
        db.query(SELECT_PROTECTED_ONLY_MEDIA_KEYS_SQL).use { cursor ->
            while (cursor.moveToNext()) {
                val key = cursor.getString(0)
                if (!key.isNullOrBlank()) {
                    protectedKeys += key
                }
            }
        }
        return protectedKeys
    }
}

private const val POPULATE_LOCKED_CONVERSATION_SUMMARIES_SQL =
    """
    INSERT INTO viewer_conversation_summaries (
        include_protected,
        conversation_key,
        sender_label,
        sender_label_lower,
        sender_address,
        message_count,
        earliest_ts,
        latest_ts,
        body,
        subject,
        has_vault,
        has_trash,
        has_protected
    )
    SELECT
        0,
        m.conversation_key,
        m.sender_label,
        LOWER(m.sender_label),
        m.sender_address,
        agg.msg_count,
        agg.earliest_ts,
        agg.latest_ts,
        m.body,
        m.subject,
        0,
        0,
        0
    FROM (
        SELECT
            conversation_key,
            COUNT(*) AS msg_count,
            COALESCE(MIN(CASE WHEN timestamp_ms > 0 THEN timestamp_ms END), MIN(timestamp_ms), 0) AS earliest_ts,
            COALESCE(MAX(timestamp_ms), 0) AS latest_ts
        FROM viewer_messages
        WHERE storage_scope = 'INBOX'
        GROUP BY conversation_key
    ) agg
    INNER JOIN viewer_messages m
        ON m.id = (
            SELECT id
            FROM viewer_messages
            WHERE conversation_key = agg.conversation_key
              AND storage_scope = 'INBOX'
            ORDER BY timestamp_ms DESC, id DESC
            LIMIT 1
        )
    """

private const val POPULATE_UNLOCKED_CONVERSATION_SUMMARIES_SQL =
    """
    INSERT INTO viewer_conversation_summaries (
        include_protected,
        conversation_key,
        sender_label,
        sender_label_lower,
        sender_address,
        message_count,
        earliest_ts,
        latest_ts,
        body,
        subject,
        has_vault,
        has_trash,
        has_protected
    )
    SELECT
        1,
        m.conversation_key,
        m.sender_label,
        LOWER(m.sender_label),
        m.sender_address,
        agg.msg_count,
        agg.earliest_ts,
        agg.latest_ts,
        m.body,
        m.subject,
        agg.has_vault,
        agg.has_trash,
        agg.has_protected
    FROM (
        SELECT
            conversation_key,
            COUNT(*) AS msg_count,
            COALESCE(MIN(CASE WHEN timestamp_ms > 0 THEN timestamp_ms END), MIN(timestamp_ms), 0) AS earliest_ts,
            COALESCE(MAX(timestamp_ms), 0) AS latest_ts,
            MAX(CASE WHEN storage_scope = 'VAULT' THEN 1 ELSE 0 END) AS has_vault,
            MAX(CASE WHEN storage_scope = 'TRASH' THEN 1 ELSE 0 END) AS has_trash,
            MAX(CASE WHEN storage_scope != 'INBOX' THEN 1 ELSE 0 END) AS has_protected
        FROM viewer_messages
        GROUP BY conversation_key
    ) agg
    INNER JOIN viewer_messages m
        ON m.id = (
            SELECT id
            FROM viewer_messages
            WHERE conversation_key = agg.conversation_key
            ORDER BY timestamp_ms DESC, id DESC
            LIMIT 1
        )
    """

private const val REPLACE_ARCHIVE_STATS_SQL =
    """
    INSERT OR REPLACE INTO viewer_archive_stats (
        id,
        locked_total_conversations,
        locked_total_messages,
        unlocked_total_conversations,
        unlocked_total_messages,
        protected_message_count,
        unlocked_sms_count,
        unlocked_mms_count,
        unlocked_attachment_count,
        unlocked_earliest_ts,
        unlocked_latest_ts
    )
    SELECT
        1,
        (SELECT COUNT(*) FROM viewer_conversation_summaries WHERE include_protected = 0),
        COALESCE(SUM(CASE WHEN storage_scope = 'INBOX' THEN 1 ELSE 0 END), 0),
        (SELECT COUNT(*) FROM viewer_conversation_summaries WHERE include_protected = 1),
        COUNT(*),
        COALESCE(SUM(CASE WHEN storage_scope != 'INBOX' THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN storage_scope = 'INBOX' AND protocol = 'SMS' THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(CASE WHEN storage_scope = 'INBOX' AND protocol = 'MMS' THEN 1 ELSE 0 END), 0),
        COALESCE(SUM(attachment_count), 0),
        MIN(CASE WHEN timestamp_ms > 0 THEN timestamp_ms END),
        MAX(CASE WHEN timestamp_ms > 0 THEN timestamp_ms END)
    FROM viewer_messages
    """

@Suppress("LongParameterList")
private fun queryConversationMessagesBatch(
    db: SupportSQLiteDatabase,
    conversationKey: String,
    includeProtected: Boolean,
    afterTimestampMs: Long?,
    afterId: Long,
    limit: Int,
    uncachedPreviewMediaKeys: Set<String>,
): List<ArchiveViewerMessage> {
    val scopeClause = scopeWhereClause(includeProtected)
    val keysetClause =
        if (afterTimestampMs != null) "AND (timestamp_ms > ? OR (timestamp_ms = ? AND id > ?))" else ""
    val sql =
        "SELECT id, conversation_key, sender_label, sender_address, timestamp_ms, " +
            "is_incoming, protocol, body, subject, sim_slot, sim_label, storage_scope, attachments_json " +
            "FROM viewer_messages WHERE conversation_key = ? AND $scopeClause $keysetClause " +
            "ORDER BY timestamp_ms ASC, id ASC LIMIT ?"
    val args: Array<Any> =
        if (afterTimestampMs != null) {
            arrayOf(conversationKey, afterTimestampMs, afterTimestampMs, afterId, limit)
        } else {
            arrayOf(conversationKey, limit)
        }
    val items = ArrayList<ArchiveViewerMessage>(limit)
    db.query(sql, args).use { cursor ->
        while (cursor.moveToNext()) {
            items += readMessageRow(cursor, uncachedPreviewMediaKeys)
        }
    }
    return items
}

fun EphemeralArchiveViewerStore.streamConversationMessages(
    conversationKey: String,
    includeProtected: Boolean,
    batchSize: Int = EphemeralArchiveViewerStore.DEFAULT_EXPORT_BATCH_SIZE,
): Flow<ArchiveViewerMessage> {
    val safeBatchSize = batchSize.coerceIn(1, EphemeralArchiveViewerStore.MAX_PAGE_SIZE)
    return flow {
        var lastTimestampMs: Long? = null
        var lastId = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val batch =
                readConversationMessagesBatch(
                    conversationKey = conversationKey,
                    includeProtected = includeProtected,
                    afterTimestampMs = lastTimestampMs,
                    afterId = lastId,
                    limit = safeBatchSize,
                )
            if (batch.isEmpty()) break
            for (message in batch) {
                currentCoroutineContext().ensureActive()
                emit(message)
            }
            val last = batch.last()
            lastTimestampMs = last.timestampEpochMs
            lastId = last.id
            if (batch.size < safeBatchSize) break
        }
    }
}
