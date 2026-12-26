@file:Suppress("LongMethod")

package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ThreadSearchIndexMigration58To59Test {
    private val dbName = "thread_search_index_migration_58_59_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun migration58To59_createsCompositeThreadIndexIsIdempotentAndOptimizesThreadQueryPlans() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            val baseTime = 1_850_000_000_000L
            seedVersion58Database(context, baseTime)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase

                // Verify idempotency: running MIGRATION_58_59 a second time must succeed cleanly.
                DatabaseMigrations.MIGRATION_58_59.migrate(sqliteDb)

                // Verify new composite index exists and pre-existing message_meta indexes are preserved.
                val messageMetaIndexes = readIndexNames(sqliteDb, "message_meta")
                assertTrue(
                    "Expected $THREAD_COMPOSITE_INDEX in $messageMetaIndexes",
                    THREAD_COMPOSITE_INDEX in messageMetaIndexes,
                )
                assertTrue("index_message_meta_storage_state_timestamp_millis" in messageMetaIndexes)
                assertTrue("index_message_meta_storage_state_thread_id" in messageMetaIndexes)
                assertTrue("index_message_meta_thread_id_storage_state" in messageMetaIndexes)
                assertTrue("index_message_meta_storage_state_is_outbound_timestamp_millis" in messageMetaIndexes)

                // Verify preserved data and exact query results for single-thread and batched multi-thread queries.
                val dao = migratedDb.boundedMessageQueryDao()
                val thread10Desc = dao.queryProviderBackedThreadFilteredWithBodyPageDesc(threadId = 10L)
                assertEquals(
                    listOf(baseTime + 3_000L, baseTime + 1_000L),
                    thread10Desc.map { it.meta.timestampMillis },
                )
                val thread10Asc = dao.queryProviderBackedThreadFilteredWithBodyPageAsc(threadId = 10L)
                assertEquals(
                    listOf(baseTime + 1_000L, baseTime + 3_000L),
                    thread10Asc.map { it.meta.timestampMillis },
                )

                val batchedDesc = dao.queryProviderBackedThreadsFilteredWithBodyDesc(threadIds = listOf(10L, 20L))
                assertEquals(
                    listOf(
                        20L to (baseTime + 4_000L),
                        20L to (baseTime + 2_000L),
                        10L to (baseTime + 3_000L),
                        10L to (baseTime + 1_000L),
                    ),
                    batchedDesc.map { it.meta.threadId to it.meta.timestampMillis },
                )

                val batchedAsc = dao.queryProviderBackedThreadsFilteredWithBodyAsc(threadIds = listOf(10L, 20L))
                assertEquals(
                    listOf(
                        10L to (baseTime + 1_000L),
                        10L to (baseTime + 3_000L),
                        20L to (baseTime + 2_000L),
                        20L to (baseTime + 4_000L),
                    ),
                    batchedAsc.map { it.meta.threadId to it.meta.timestampMillis },
                )

                val batchedFtsDesc =
                    dao.searchProviderBackedThreadsFtsWithBodyDesc(
                        threadIds = listOf(10L, 20L),
                        ftsQuery = "invoice",
                    )
                assertEquals(
                    listOf(
                        20L to (baseTime + 4_000L),
                        10L to (baseTime + 3_000L),
                    ),
                    batchedFtsDesc.map { it.meta.threadId to it.meta.timestampMillis },
                )

                val batchedFtsAsc =
                    dao.searchProviderBackedThreadsFtsWithBodyAsc(
                        threadIds = listOf(10L, 20L),
                        ftsQuery = "invoice",
                    )
                assertEquals(
                    listOf(
                        10L to (baseTime + 3_000L),
                        20L to (baseTime + 4_000L),
                    ),
                    batchedFtsAsc.map { it.meta.threadId to it.meta.timestampMillis },
                )

                // Verify EXPLAIN QUERY PLAN for single-thread DESC and ASC queries:
                // must use index_message_meta_storage_state_thread_id_timestamp_millis with no temp B-tree.
                assertThreadQueryUsesCompositeIndexWithoutTempBTree(
                    db = sqliteDb,
                    label = "QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_DESC_SQL",
                    sql =
                        bindThreadPlanSql(
                            sql = BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_DESC_SQL,
                            threadPredicateReplacement = "10",
                            cursorMessageMetaId = Long.MAX_VALUE,
                        ),
                )
                assertThreadQueryUsesCompositeIndexWithoutTempBTree(
                    db = sqliteDb,
                    label = "QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_ASC_SQL",
                    sql =
                        bindThreadPlanSql(
                            sql = BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_THREAD_FILTERED_WITH_BODY_PAGE_ASC_SQL,
                            threadPredicateReplacement = "10",
                            cursorMessageMetaId = Long.MIN_VALUE,
                        ),
                )

                // Verify EXPLAIN QUERY PLAN for batched multi-thread DESC and ASC queries:
                // must use index_message_meta_storage_state_thread_id_timestamp_millis with no temp B-tree.
                assertThreadQueryUsesCompositeIndexWithoutTempBTree(
                    db = sqliteDb,
                    label = "QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_DESC_SQL",
                    sql =
                        bindBatchedThreadsPlanSql(
                            sql = BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_DESC_SQL,
                            threadIdsSql = "10, 20",
                        ),
                )
                assertThreadQueryUsesCompositeIndexWithoutTempBTree(
                    db = sqliteDb,
                    label = "QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_ASC_SQL",
                    sql =
                        bindBatchedThreadsPlanSql(
                            sql = BoundedMessageQueryDao.QUERY_PROVIDER_BACKED_THREADS_FILTERED_WITH_BODY_ASC_SQL,
                            threadIdsSql = "10, 20",
                        ),
                )
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun batchedThreadQueries_chunkLargeThreadIdListsWithinSqliteBindParameterLimits() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val baseTime = 1_850_000_000_000L
                val totalThreads = 550
                for (i in 1..totalThreads) {
                    val threadId = i.toLong()
                    val ts = baseTime + i * 1_000L
                    val metaId =
                        db.vaultTrashDao().insertMessageMeta(
                            MessageMetaEntity(
                                threadId = threadId,
                                address = "+1555000${i.toString().padStart(4, '0')}",
                                protocol = MessageProtocol.SMS,
                                providerMessageId = threadId,
                                storageState = MessageStorageState.PROVIDER_BACKED,
                                timestampMillis = ts,
                                isRead = true,
                                displayTitle = "Sender $i",
                                previewSummary = "receipt $i",
                                createdAtMillis = ts,
                                updatedAtMillis = ts,
                            ),
                        )
                    db.vaultTrashDao().upsertFtsEntry(
                        MessageSearchFtsEntity(
                            rowId = metaId,
                            senderAddress = "+1555000${i.toString().padStart(4, '0')}",
                            displayTitle = "Sender $i",
                            searchableBody = "receipt $i",
                        ),
                    )
                }

                val allThreadIds = (1L..totalThreads.toLong()).toList()
                val dao = db.boundedMessageQueryDao()

                val descRows =
                    dao.queryProviderBackedThreadsFilteredWithBodyDesc(
                        threadIds = allThreadIds,
                        limit = 600,
                    )
                assertEquals(totalThreads, descRows.size)
                assertEquals(allThreadIds.reversed(), descRows.map { it.meta.threadId })

                val ascRows =
                    dao.queryProviderBackedThreadsFilteredWithBodyAsc(
                        threadIds = allThreadIds,
                        limit = 600,
                    )
                assertEquals(totalThreads, ascRows.size)
                assertEquals(allThreadIds, ascRows.map { it.meta.threadId })

                val ftsDescRows =
                    dao.searchProviderBackedThreadsFtsWithBodyDesc(
                        threadIds = allThreadIds,
                        ftsQuery = "receipt",
                        limit = 600,
                    )
                assertEquals(totalThreads, ftsDescRows.size)
                assertEquals(allThreadIds.reversed(), ftsDescRows.map { it.meta.threadId })

                val ftsAscLimited =
                    dao.searchProviderBackedThreadsFtsWithBodyAsc(
                        threadIds = allThreadIds,
                        ftsQuery = "receipt",
                        limit = 510,
                    )
                assertEquals(510, ftsAscLimited.size)
                assertEquals((1L..510L).toList(), ftsAscLimited.map { it.meta.threadId })
            } finally {
                db.close()
            }
        }

    private fun assertThreadQueryUsesCompositeIndexWithoutTempBTree(
        db: SupportSQLiteDatabase,
        label: String,
        sql: String,
    ) {
        val plan = explainQueryPlan(db, sql)
        val planText = plan.joinToString(" | ")
        assertTrue(
            "Expected $label to SEARCH message_meta using $THREAD_COMPOSITE_INDEX " +
                "on (storage_state=? AND thread_id=?), got: $planText",
            plan.any { line ->
                line.contains("SEARCH", ignoreCase = true) &&
                    line.contains(THREAD_COMPOSITE_INDEX, ignoreCase = true) &&
                    line.contains("storage_state=?", ignoreCase = true) &&
                    line.contains("thread_id=?", ignoreCase = true)
            },
        )
        assertFalse(
            "Expected no USE TEMP B-TREE for $label, got: $planText",
            plan.any { it.contains("TEMP B-TREE", ignoreCase = true) },
        )
        assertFalse(
            "Expected no full table SCAN message_meta for $label, got: $planText",
            plan.any { it.contains("SCAN m", ignoreCase = true) || it.contains("SCAN message_meta", ignoreCase = true) },
        )
    }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
    ): List<String> {
        val details = mutableListOf<String>()
        db.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql")).use { cursor ->
            val detailIndex = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                if (detailIndex >= 0) {
                    details += cursor.getString(detailIndex)
                }
            }
        }
        return details
    }

    private fun bindThreadPlanSql(
        sql: String,
        threadPredicateReplacement: String,
        cursorMessageMetaId: Long,
    ): String =
        sql
            .replace(":threadId", threadPredicateReplacement)
            .replace(":minTimestampMillis", "NULL")
            .replace(":maxTimestampMillis", "NULL")
            .replace(":simSlot", "NULL")
            .replace(":hasFallbackSubIds", "0")
            .replace(":fallbackSubIds", "-1")
            .replace(":attachmentsOnly", "0")
            .replace(":imagesOnly", "0")
            .replace(":unreadOnly", "0")
            .replace(":contactFilterPattern", "NULL")
            .replace(":isOutbound", "NULL")
            .replace(":amountOnly", "0")
            .replace(":linksOnly", "0")
            .replace(":category", "NULL")
            .replace(":customFolderName", "NULL")
            .replace(":starredOnly", "0")
            .replace(":cursorTimestampMillis", "NULL")
            .replace(":cursorMessageMetaId", cursorMessageMetaId.toString())
            .replace(":limit", "50")

    private fun bindBatchedThreadsPlanSql(
        sql: String,
        threadIdsSql: String,
    ): String =
        sql
            .replace(":threadIds", threadIdsSql)
            .replace(":minTimestampMillis", "NULL")
            .replace(":maxTimestampMillis", "NULL")
            .replace(":simSlot", "NULL")
            .replace(":hasFallbackSubIds", "0")
            .replace(":fallbackSubIds", "-1")
            .replace(":attachmentsOnly", "0")
            .replace(":imagesOnly", "0")
            .replace(":unreadOnly", "0")
            .replace(":contactFilterPattern", "NULL")
            .replace(":isOutbound", "NULL")
            .replace(":amountOnly", "0")
            .replace(":linksOnly", "0")
            .replace(":category", "NULL")
            .replace(":customFolderName", "NULL")
            .replace(":starredOnly", "0")
            .replace(":limit", "500")

    private fun readIndexNames(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val indexNames = mutableSetOf<String>()
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) indexNames += cursor.getString(nameIdx)
            }
        }
        return indexNames
    }

    private fun seedVersion58Database(
        context: Context,
        baseTime: Long,
    ) {
        val pre59Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 58 }
        val v58Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(58) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """
                                CREATE TABLE IF NOT EXISTS `app_metadata` (
                                    `metadata_key` TEXT NOT NULL,
                                    `metadata_value` TEXT NOT NULL,
                                    `created_at_epoch_millis` INTEGER NOT NULL,
                                    `updated_at_epoch_millis` INTEGER NOT NULL,
                                    PRIMARY KEY(`metadata_key`)
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                    "ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre59Migrations.forEach { it.migrate(db) }

                            insertV58Message(
                                db = db,
                                metaId = 1L,
                                threadId = 10L,
                                address = "+15551000010",
                                storageState = "PROVIDER_BACKED",
                                timestampMillis = baseTime + 1_000L,
                                body = "hello thread 10 first",
                            )
                            insertV58Message(
                                db = db,
                                metaId = 2L,
                                threadId = 20L,
                                address = "+15551000020",
                                storageState = "PROVIDER_BACKED",
                                timestampMillis = baseTime + 2_000L,
                                body = "hello thread 20 first",
                            )
                            insertV58Message(
                                db = db,
                                metaId = 3L,
                                threadId = 10L,
                                address = "+15551000010",
                                storageState = "PROVIDER_BACKED",
                                timestampMillis = baseTime + 3_000L,
                                body = "invoice for thread 10",
                            )
                            insertV58Message(
                                db = db,
                                metaId = 4L,
                                threadId = 20L,
                                address = "+15551000020",
                                storageState = "PROVIDER_BACKED",
                                timestampMillis = baseTime + 4_000L,
                                body = "invoice for thread 20",
                            )
                            // Vault-owned row in thread 10 must remain isolated from PROVIDER_BACKED queries.
                            insertV58Message(
                                db = db,
                                metaId = 5L,
                                threadId = 10L,
                                address = "+15551000010",
                                storageState = "VAULT_OWNED",
                                timestampMillis = baseTime + 5_000L,
                                body = "secret vaulted invoice",
                                includeInFts = false,
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()

        FrameworkSQLiteOpenHelperFactory().create(v58Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    @Suppress("LongParameterList")
    private fun insertV58Message(
        db: SupportSQLiteDatabase,
        metaId: Long,
        threadId: Long,
        address: String,
        storageState: String,
        timestampMillis: Long,
        body: String,
        includeInFts: Boolean = true,
    ) {
        db.execSQL(
            """
            INSERT INTO `message_meta` (
                `message_meta_id`, `thread_id`, `address`, `protocol`, `provider_message_id`,
                `storage_state`, `origin_before_trash`, `timestamp_millis`, `is_read`,
                `display_title`, `preview_summary`, `attachment_count`, `mms_photo_count`,
                `trashed_at_millis`, `purge_eligible_at_millis`, `created_at_millis`,
                `updated_at_millis`, `subscription_id`, `sim_slot`, `normalized_address`, `is_outbound`
            ) VALUES (
                ?, ?, ?, 'SMS', ?, ?, NULL, ?, 1, ?, ?, 0, 0, NULL, NULL, ?, ?, 1, 1, ?, 0
            )
            """.trimIndent(),
            arrayOf<Any?>(
                metaId,
                threadId,
                address,
                metaId,
                storageState,
                timestampMillis,
                address,
                body,
                timestampMillis,
                timestampMillis,
                address,
            ),
        )
        if (includeInFts) {
            db.execSQL(
                "INSERT INTO `message_search_fts` (`rowid`, `sender_address`, `display_title`, `searchable_body`) " +
                    "VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(metaId, address, address, body),
            )
        }
    }

    companion object {
        private const val THREAD_COMPOSITE_INDEX = "index_message_meta_storage_state_thread_id_timestamp_millis"
    }
}
