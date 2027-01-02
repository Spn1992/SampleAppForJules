package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1425FtsSearchSqlBuilderTest {
    @Test
    fun `default FTS queries scan message_search_fts first and omit inactive correlated subqueries`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedFtsParityDataset(sqliteDb)
                val defaultSpec = FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = false)
                val queries =
                    listOf(
                        FtsSearchSqlBuilder.buildMetadataPageQuery(defaultSpec, FtsSearchPageCursor(isAsc = false)),
                        FtsSearchSqlBuilder.buildMetadataPageQuery(defaultSpec, FtsSearchPageCursor(isAsc = true)),
                        FtsSearchSqlBuilder.buildWithBodyPageQuery(defaultSpec, FtsSearchPageCursor(isAsc = false)),
                        FtsSearchSqlBuilder.buildGroupedPageQuery(defaultSpec, FtsSearchPageCursor(isAsc = false)),
                        FtsSearchSqlBuilder.buildThreadWithBodyPageQuery(10L, defaultSpec, FtsSearchPageCursor(isAsc = false)),
                        FtsSearchSqlBuilder.buildThreadsBatchWithBodyQuery(listOf(10L, 20L), defaultSpec, isAsc = false, limit = 50),
                    )
                for (query in queries) {
                    assertDefaultQueryOmitsInactivePredicates(sqliteDb, query)
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun `grouped FTS queries evaluate thread_triage_state and vaulted_thread_rule thread checks after GROUP BY`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedFtsParityDataset(sqliteDb)

                for (archiveMode in listOf(
                    BoundedMessageQueryDao.ARCHIVE_FILTER_ACTIVE_ONLY,
                    BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS,
                )) {
                    for (isAsc in listOf(false, true)) {
                        val query =
                            FtsSearchSqlBuilder.buildGroupedPageQuery(
                                spec =
                                    FtsSearchQuerySpec(
                                        ftsQuery = "payment",
                                        excludeVaultedRows = true,
                                        archiveFilterMode = archiveMode,
                                    ),
                                cursor = FtsSearchPageCursor(isAsc = isAsc, limit = 20),
                            )
                        assertGroupedPlanPlacesThreadSubqueriesAfterGroupBy(sqliteDb, query)
                    }
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun `dynamic FTS queries match static DAO queries across filters, archive modes, vault rules, and pagination`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                seedFtsParityDataset(db.openHelper.writableDatabase)
                val dao = db.boundedMessageQueryDao()

                assertUngroupedParity(dao)
                assertGroupedParity(dao)
                assertThreadScopedAndBatchParity(dao)
            } finally {
                db.close()
            }
        }
}

private fun assertDefaultQueryOmitsInactivePredicates(
    db: SupportSQLiteDatabase,
    query: SimpleSQLiteQuery,
) {
    val sql = query.sql
    assertFalse("Unexpected single_message_overrides in $sql", sql.contains("single_message_overrides"))
    assertFalse("Unexpected classification_audit_records in $sql", sql.contains("classification_audit_records"))
    assertFalse("Unexpected starred_messages in $sql", sql.contains("starred_messages"))
    assertFalse("Unexpected thread_triage_state in $sql", sql.contains("thread_triage_state"))
    assertFalse("Unexpected vaulted_thread_rule in $sql", sql.contains("vaulted_thread_rule"))
    assertFalse("Unexpected LIKE in $sql", sql.contains("LIKE"))

    val planLines = explainFtsPlan(db, query)
    val joined = planLines.joinToString("\n")
    assertTrue("Expected message_search_fts first in:\n$joined", planLines.first().contains("VIRTUAL TABLE INDEX", ignoreCase = true))
    assertFalse("Unexpected CORRELATED SCALAR SUBQUERY in default plan:\n$joined", joined.contains("CORRELATED SCALAR SUBQUERY"))
}

private fun assertGroupedPlanPlacesThreadSubqueriesAfterGroupBy(
    db: SupportSQLiteDatabase,
    query: SimpleSQLiteQuery,
) {
    val sql = query.sql
    val groupByIdx = sql.indexOf("GROUP BY m.thread_id")
    val havingIdx = sql.indexOf("HAVING ")
    assertTrue("Expected GROUP BY before HAVING in $sql", groupByIdx in 1 until havingIdx)
    val wherePart = sql.substring(0, groupByIdx)
    val havingPart = sql.substring(havingIdx)
    assertFalse("thread_triage_state should not be in WHERE: $wherePart", wherePart.contains("thread_triage_state"))
    assertFalse("vtr.thread_id should not be in WHERE: $wherePart", wherePart.contains("vtr.thread_id"))
    assertTrue("normalized_address_key should remain in WHERE: $wherePart", wherePart.contains("vtr.normalized_address_key"))
    assertTrue("thread_triage_state should be in HAVING: $havingPart", havingPart.contains("thread_triage_state"))
    assertTrue("vtr.thread_id should be in HAVING: $havingPart", havingPart.contains("vtr.thread_id"))

    val planLines = explainFtsPlan(db, query)
    val joined = planLines.joinToString("\n")
    val groupByLine = planLines.indexOfFirst { it.contains("USE TEMP B-TREE FOR GROUP BY", ignoreCase = true) }
    val triageLine = planLines.indexOfFirst { it.contains("thread_triage_state", ignoreCase = true) }
    val vaultThreadLine =
        planLines.indexOfLast { it.contains("vaulted_thread_rule", ignoreCase = true) }
    assertTrue("Expected USE TEMP B-TREE FOR GROUP BY in:\n$joined", groupByLine >= 0)
    assertTrue("Expected thread_triage_state after GROUP BY in:\n$joined", triageLine > groupByLine)
    assertTrue("Expected vaulted_thread_rule thread check after GROUP BY in:\n$joined", vaultThreadLine > groupByLine)
}

private fun explainFtsPlan(
    db: SupportSQLiteDatabase,
    query: SimpleSQLiteQuery,
): List<String> =
    buildList {
        val explainQuery =
            object : androidx.sqlite.db.SupportSQLiteQuery {
                override val sql: String = "EXPLAIN QUERY PLAN ${query.sql}"
                override val argCount: Int = query.argCount

                override fun bindTo(statement: androidx.sqlite.db.SupportSQLiteProgram) {
                    query.bindTo(statement)
                }
            }
        db.query(explainQuery).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                add(if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1))
            }
        }
    }

private suspend fun assertUngroupedParity(dao: BoundedMessageQueryDao) {
    val specs =
        listOf(
            FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = true),
            FtsSearchQuerySpec(
                ftsQuery = "payment",
                excludeVaultedRows = true,
                archiveFilterMode = BoundedMessageQueryDao.ARCHIVE_FILTER_ACTIVE_ONLY,
            ),
            FtsSearchQuerySpec(
                ftsQuery = "payment",
                excludeVaultedRows = true,
                archiveFilterMode = BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_THREAD_IDS,
                archivedThreadIds = listOf(20L),
            ),
            FtsSearchQuerySpec(
                ftsQuery = "payment",
                excludeVaultedRows = true,
                archiveFilterMode = BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS,
            ),
            FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = true, category = "FINANCE", starredOnly = true),
            FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = true, customFolderName = "Bills", amountOnly = true),
            FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = true, simSlot = 2, unreadOnly = true, linksOnly = true),
        )
    for (spec in specs) {
        for (isAsc in listOf(false, true)) {
            assertUngroupedMetadataParity(dao, spec, isAsc)
            assertUngroupedWithBodyParity(dao, spec, isAsc)
        }
    }
}

private suspend fun assertUngroupedMetadataParity(
    dao: BoundedMessageQueryDao,
    spec: FtsSearchQuerySpec,
    isAsc: Boolean,
) {
    val cursor = FtsSearchPageCursor(isAsc = isAsc, limit = 50)
    val dynamicMeta = dao.searchProviderBackedFtsMetadataRaw(FtsSearchSqlBuilder.buildMetadataPageQuery(spec, cursor))
    val staticMeta =
        if (isAsc) {
            dao.searchProviderBackedFtsPageAsc(
                ftsQuery = spec.ftsQuery,
                simSlot = spec.simSlot,
                unreadOnly = spec.unreadOnly,
                category = spec.category,
                customFolderName = spec.customFolderName,
                starredOnly = spec.starredOnly,
                archiveFilterMode = spec.archiveFilterMode,
                archivedThreadIds = spec.archivedThreadIds,
                limit = 50,
            )
        } else {
            dao.searchProviderBackedFtsPage(
                ftsQuery = spec.ftsQuery,
                simSlot = spec.simSlot,
                unreadOnly = spec.unreadOnly,
                category = spec.category,
                customFolderName = spec.customFolderName,
                starredOnly = spec.starredOnly,
                archiveFilterMode = spec.archiveFilterMode,
                archivedThreadIds = spec.archivedThreadIds,
                limit = 50,
            )
        }
    assertEquals("Metadata parity mismatch for $spec (isAsc=$isAsc)", staticMeta, dynamicMeta)
}

private suspend fun assertUngroupedWithBodyParity(
    dao: BoundedMessageQueryDao,
    spec: FtsSearchQuerySpec,
    isAsc: Boolean,
) {
    val cursor = FtsSearchPageCursor(isAsc = isAsc, limit = 50)
    val dynamicBody = dao.searchProviderBackedFtsWithBodyRaw(FtsSearchSqlBuilder.buildWithBodyPageQuery(spec, cursor))
    val staticBody =
        if (isAsc) {
            dao.searchProviderBackedFtsWithBodyPageAsc(
                ftsQuery = spec.ftsQuery,
                simSlot = spec.simSlot,
                unreadOnly = spec.unreadOnly,
                amountOnly = spec.amountOnly,
                linksOnly = spec.linksOnly,
                category = spec.category,
                customFolderName = spec.customFolderName,
                starredOnly = spec.starredOnly,
                archiveFilterMode = spec.archiveFilterMode,
                archivedThreadIds = spec.archivedThreadIds,
                limit = 50,
            )
        } else {
            dao.searchProviderBackedFtsWithBodyPage(
                ftsQuery = spec.ftsQuery,
                simSlot = spec.simSlot,
                unreadOnly = spec.unreadOnly,
                amountOnly = spec.amountOnly,
                linksOnly = spec.linksOnly,
                category = spec.category,
                customFolderName = spec.customFolderName,
                starredOnly = spec.starredOnly,
                archiveFilterMode = spec.archiveFilterMode,
                archivedThreadIds = spec.archivedThreadIds,
                limit = 50,
            )
        }
    assertEquals("WithBody parity mismatch for $spec (isAsc=$isAsc)", staticBody, dynamicBody)
}

private suspend fun assertGroupedParity(dao: BoundedMessageQueryDao) {
    val specs =
        listOf(
            FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = true),
            FtsSearchQuerySpec(
                ftsQuery = "payment",
                excludeVaultedRows = true,
                archiveFilterMode = BoundedMessageQueryDao.ARCHIVE_FILTER_ACTIVE_ONLY,
            ),
            FtsSearchQuerySpec(
                ftsQuery = "payment",
                excludeVaultedRows = true,
                archiveFilterMode = BoundedMessageQueryDao.ARCHIVE_FILTER_ARCHIVED_ONLY_EXISTS,
            ),
            FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = true, category = "FINANCE"),
        )
    for (spec in specs) {
        for (isAsc in listOf(false, true)) {
            assertGroupedSpecParity(dao, spec, isAsc)
        }
    }
}

private suspend fun assertGroupedSpecParity(
    dao: BoundedMessageQueryDao,
    spec: FtsSearchQuerySpec,
    isAsc: Boolean,
) {
    val firstCursor = FtsSearchPageCursor(isAsc = isAsc, limit = 1)
    val page1Dynamic = dao.searchProviderBackedFtsGroupedRaw(FtsSearchSqlBuilder.buildGroupedPageQuery(spec, firstCursor))
    val page1Static = queryStaticGroupedPage(dao, spec, firstCursor)
    assertEquals("Grouped page 1 parity mismatch for $spec (isAsc=$isAsc)", page1Static, page1Dynamic)
    val last = page1Dynamic.lastOrNull() ?: return
    val secondCursor =
        FtsSearchPageCursor(
            isAsc = isAsc,
            cursorTimestampMillis = last.groupTimestampMillis,
            cursorId = last.representative.threadId,
            limit = 10,
        )
    val page2Dynamic = dao.searchProviderBackedFtsGroupedRaw(FtsSearchSqlBuilder.buildGroupedPageQuery(spec, secondCursor))
    val page2Static = queryStaticGroupedPage(dao, spec, secondCursor)
    assertEquals("Grouped page 2 parity mismatch for $spec (isAsc=$isAsc)", page2Static, page2Dynamic)
}

private suspend fun queryStaticGroupedPage(
    dao: BoundedMessageQueryDao,
    spec: FtsSearchQuerySpec,
    cursor: FtsSearchPageCursor,
): List<ProviderBackedConversationSearchRow> =
    if (cursor.isAsc) {
        dao.searchProviderBackedFtsGroupedPageAsc(
            ftsQuery = spec.ftsQuery,
            category = spec.category,
            archiveFilterMode = spec.archiveFilterMode,
            cursorTimestampMillis = cursor.cursorTimestampMillis,
            cursorThreadId = cursor.cursorId,
            limit = cursor.limit,
        )
    } else {
        dao.searchProviderBackedFtsGroupedPageDesc(
            ftsQuery = spec.ftsQuery,
            category = spec.category,
            archiveFilterMode = spec.archiveFilterMode,
            cursorTimestampMillis = cursor.cursorTimestampMillis,
            cursorThreadId = cursor.cursorId,
            limit = cursor.limit,
        )
    }

private suspend fun assertThreadScopedAndBatchParity(dao: BoundedMessageQueryDao) {
    val spec = FtsSearchQuerySpec(ftsQuery = "payment", excludeVaultedRows = true)
    for (isAsc in listOf(false, true)) {
        val dynamicThread =
            dao.searchProviderBackedThreadFtsWithBodyRaw(
                FtsSearchSqlBuilder.buildThreadWithBodyPageQuery(10L, spec, FtsSearchPageCursor(isAsc = isAsc, limit = 50)),
            )
        val staticThread =
            if (isAsc) {
                dao.searchProviderBackedThreadFtsWithBodyPageAsc(threadId = 10L, ftsQuery = "payment", limit = 50)
            } else {
                dao.searchProviderBackedThreadFtsWithBodyPageDesc(threadId = 10L, ftsQuery = "payment", limit = 50)
            }
        assertEquals("Thread FTS parity mismatch (isAsc=$isAsc)", staticThread, dynamicThread)

        val dynamicBatch =
            dao.searchProviderBackedThreadsFtsWithBodyRaw(
                FtsSearchSqlBuilder.buildThreadsBatchWithBodyQuery(listOf(10L, 20L, 40L), spec, isAsc = isAsc, limit = 50),
            )
        val staticBatch =
            if (isAsc) {
                dao.searchProviderBackedThreadsFtsWithBodyAsc(threadIds = listOf(10L, 20L, 40L), ftsQuery = "payment", limit = 50)
            } else {
                dao.searchProviderBackedThreadsFtsWithBodyDesc(threadIds = listOf(10L, 20L, 40L), ftsQuery = "payment", limit = 50)
            }
        assertEquals("Threads batch FTS parity mismatch (isAsc=$isAsc)", staticBatch, dynamicBatch)
    }
}

private fun seedFtsParityDataset(db: SupportSQLiteDatabase) {
    val base = 1_800_000_000_000L
    // Thread 10: active thread with 2 public messages (one starred + FINANCE + Rs amount + Bills folder)
    insertFtsTestRow(db, 1L, 10L, 101L, "HDFCBK", "Payment Rs 500 due", base + 100L, simSlot = 1, isRead = true)
    insertFtsTestRow(db, 2L, 10L, 102L, "HDFCBK", "Payment link https://pay.example.com", base + 200L, simSlot = 2, isRead = false)
    // Thread 20: archived thread
    insertFtsTestRow(db, 3L, 20L, 201L, "ACME", "Archived payment notice", base + 300L, simSlot = 1, isRead = true)
    db.execSQL(
        "INSERT INTO thread_triage_state (thread_key, is_pinned, pinned_at_millis, is_starred, is_archived, is_muted, updated_at_millis) " +
            "VALUES ('thread:20', 0, 0, 0, 1, 0, ?)",
        arrayOf<Any>(base),
    )
    // Thread 30: vaulted thread
    insertFtsTestRow(db, 4L, 30L, 301L, "SECRET", "Vaulted thread payment", base + 400L, simSlot = 1, isRead = true)
    db.execSQL(
        "INSERT INTO vaulted_thread_rule (thread_id, normalized_address_key, locked_at_millis) " +
            "VALUES (30, 'SECRET', ?)",
        arrayOf<Any>(base),
    )
    // Thread 40: mixed thread with 1 public address and 1 vaulted address
    insertFtsTestRow(db, 5L, 40L, 401L, "PUBLIC40", "Mixed thread public payment", base + 500L, simSlot = 1, isRead = true)
    insertFtsTestRow(db, 6L, 40L, 402L, "VAULTADDR", "Mixed thread vaulted payment", base + 600L, simSlot = 1, isRead = true)
    db.execSQL(
        "INSERT INTO vaulted_thread_rule (thread_id, normalized_address_key, locked_at_millis) " +
            "VALUES (-1, 'VAULTADDR', ?)",
        arrayOf<Any>(base),
    )
    // Audit, override, and starred metadata
    db.execSQL(
        "INSERT INTO classification_audit_records (messageId, category, customFolderName, " +
            "labelsCsv, transactionScore, promotionScore, confidence, traiSuffix, traiPriorWeight, " +
            "winningRuleId, rulePackVersion, normalizedTemplateHash, phishingFlagged, " +
            "passbookEligible, visibleInAllMessages, evaluatedAtEpochMs) " +
            "VALUES ('sms:101', 'FINANCE', 'Bills', '', 0.9, 0.0, 0.99, '', 0.0, 'r1', 'v1', 'h1', 0, 1, 1, ?)",
        arrayOf<Any>(base),
    )
    db.execSQL(
        "INSERT INTO starred_messages (message_id, starred_at_epoch_millis) VALUES ('sms:101', ?)",
        arrayOf<Any>(base),
    )
}

@Suppress("LongParameterList")
private fun insertFtsTestRow(
    db: SupportSQLiteDatabase,
    metaId: Long,
    threadId: Long,
    providerId: Long,
    address: String,
    body: String,
    timestampMillis: Long,
    simSlot: Int,
    isRead: Boolean,
) {
    db.execSQL(
        "INSERT INTO message_meta (" +
            "message_meta_id, thread_id, address, protocol, provider_message_id, storage_state, " +
            "origin_before_trash, timestamp_millis, is_read, display_title, preview_summary, " +
            "attachment_count, mms_photo_count, trashed_at_millis, purge_eligible_at_millis, " +
            "created_at_millis, updated_at_millis, subscription_id, sim_slot, normalized_address, is_outbound" +
            ") VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, 0, 0, NULL, NULL, ?, ?, ?, ?, ?, 0)",
        arrayOf<Any>(
            metaId,
            threadId,
            address,
            MessageProtocol.SMS.name,
            providerId,
            MessageStorageState.PROVIDER_BACKED.name,
            timestampMillis,
            if (isRead) 1 else 0,
            address,
            body,
            timestampMillis,
            timestampMillis,
            simSlot,
            simSlot,
            address,
        ),
    )
    db.execSQL(
        "INSERT INTO message_search_fts (rowid, sender_address, display_title, searchable_body) VALUES (?, ?, ?, ?)",
        arrayOf<Any>(metaId, address, address, body),
    )
}
