package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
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
class CompositeHotQueryIndexesMigration44To45Test {
    private val dbName = "composite_hot_query_indexes_migration_44_45_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun migration44To45_createsCompositeIndexesNormalizesOverridesIsIdempotentAndOptimizesQueryPlans() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            val now = 1_840_000_000_000L
            seedVersion44Database(context, now)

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

                // Verify idempotency: running MIGRATION_44_45 a second time must succeed cleanly.
                DatabaseMigrations.MIGRATION_44_45.migrate(sqliteDb)

                // Verify all four new composite indexes exist and pre-existing indexes are preserved.
                val keywordIndexes = readIndexNames(sqliteDb, "keyword_sorting_rules")
                assertTrue(
                    "Expected $KEYWORD_COMPOSITE_INDEX in $keywordIndexes",
                    KEYWORD_COMPOSITE_INDEX in keywordIndexes,
                )
                assertTrue("index_keyword_sorting_rules_is_enabled" in keywordIndexes)
                assertTrue("index_keyword_sorting_rules_updated_at_epoch_ms" in keywordIndexes)
                assertTrue("index_keyword_sorting_rules_custom_folder_name" in keywordIndexes)

                val moveRuleIndexes = readIndexNames(sqliteDb, "scoped_move_rules")
                assertTrue(
                    "Expected $MOVE_RULE_COMPOSITE_INDEX in $moveRuleIndexes",
                    MOVE_RULE_COMPOSITE_INDEX in moveRuleIndexes,
                )
                assertTrue("index_scoped_move_rules_normalizedSender" in moveRuleIndexes)
                assertTrue(
                    "index_scoped_move_rules_normalizedSender_scope_scopedCompositeKey" in moveRuleIndexes,
                )

                val overrideIndexes = readIndexNames(sqliteDb, "single_message_overrides")
                assertTrue(
                    "Expected $OVERRIDE_COMPOSITE_INDEX in $overrideIndexes",
                    OVERRIDE_COMPOSITE_INDEX in overrideIndexes,
                )

                val messageMetaIndexes = readIndexNames(sqliteDb, "message_meta")
                assertTrue(
                    "Expected $MESSAGE_META_COMPOSITE_INDEX in $messageMetaIndexes",
                    MESSAGE_META_COMPOSITE_INDEX in messageMetaIndexes,
                )
                assertTrue("index_message_meta_thread_id_storage_state" in messageMetaIndexes)
                assertTrue("index_message_meta_storage_state_timestamp_millis" in messageMetaIndexes)

                // Verify preserved data, mixed-case normalization, and exact query results.
                val enabledKeywordRules = migratedDb.keywordSortingRuleDao().getEnabledSnapshot()
                assertEquals(
                    listOf("kw-high-new", "kw-high-old", "kw-low"),
                    enabledKeywordRules.map { it.ruleId },
                )

                val senderRules = migratedDb.scopedMoveRuleDao().getRulesForSender("HDFCBK")
                assertEquals(
                    listOf("smr-hdfc-2", "smr-hdfc-1"),
                    senderRules.map { it.ruleId },
                )

                val multiSenderRules =
                    migratedDb.scopedMoveRuleDao().getRulesForSenders(listOf("HDFCBK", "ICICIB"))
                assertEquals(
                    listOf("smr-icici-1", "smr-hdfc-2", "smr-hdfc-1"),
                    multiSenderRules.map { it.ruleId },
                )

                val allOverrides =
                    migratedDb
                        .singleMessageOverrideDao()
                        .getAllOverrides()
                        .associate { it.messageId to it.targetCategory }
                assertEquals(
                    mapOf(
                        "msg-spam-upper" to "SPAM",
                        "msg-spam-lower" to "SPAM",
                        "msg-spam-mixed" to "SPAM",
                        "msg-txn-lower" to "TRANSACTIONS",
                        "msg-personal-mixed" to "PERSONAL",
                    ),
                    allOverrides,
                )
                assertEquals(
                    setOf("msg-txn-lower", "msg-personal-mixed"),
                    migratedDb.singleMessageOverrideDao().getNonSpamMessageIds().toSet(),
                )

                val vaultedThreadIds = migratedDb.vaultTrashDao().getDistinctVaultOwnedThreadIds()
                assertEquals(setOf(101L, 202L), vaultedThreadIds.toSet())

                // Verify EXPLAIN QUERY PLAN for all five queries.
                assertIndexedWithoutTempBTree(
                    db = sqliteDb,
                    label = "getEnabledSnapshot",
                    sql =
                        "SELECT * FROM keyword_sorting_rules " +
                            "WHERE is_enabled = 1 ORDER BY priority DESC, updated_at_epoch_ms DESC",
                    bindArgs = emptyArray(),
                    expectedIndex = KEYWORD_COMPOSITE_INDEX,
                )

                assertIndexedWithoutTempBTree(
                    db = sqliteDb,
                    label = "getRulesForSender",
                    sql =
                        "SELECT * FROM scoped_move_rules " +
                            "WHERE normalizedSender = ? ORDER BY updatedAtEpochMs DESC",
                    bindArgs = arrayOf("HDFCBK"),
                    expectedIndex = MOVE_RULE_COMPOSITE_INDEX,
                )

                // Multi-sender IN (...) may merge-sort globally across sender ranges with a temp B-tree,
                // and SQLite may pick either the composite or narrower single-column normalizedSender index
                // for the IN seek; verify it performs an indexed SEARCH with no full table SCAN.
                val multiSenderPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "SELECT * FROM scoped_move_rules " +
                            "WHERE normalizedSender IN (?, ?) ORDER BY updatedAtEpochMs DESC",
                        arrayOf("HDFCBK", "ICICIB"),
                    )
                val multiSenderPlanText = multiSenderPlan.joinToString(" | ")
                assertTrue(
                    "Expected getRulesForSendersRaw to perform an indexed SEARCH on normalizedSender, " +
                        "got: $multiSenderPlanText",
                    multiSenderPlan.any { line ->
                        line.contains("SEARCH", ignoreCase = true) &&
                            (
                                line.contains("USING INDEX $MOVE_RULE_COMPOSITE_INDEX", ignoreCase = true) ||
                                    line.contains(
                                        "USING INDEX index_scoped_move_rules_normalizedSender",
                                        ignoreCase = true,
                                    )
                            )
                    },
                )
                assertFalse(
                    "Expected no full table SCAN for getRulesForSendersRaw, got: $multiSenderPlanText",
                    multiSenderPlan.any { it.contains("SCAN", ignoreCase = true) },
                )

                val nonSpamPlan =
                    assertIndexedWithoutTempBTree(
                        db = sqliteDb,
                        label = "getNonSpamMessageIds",
                        sql =
                            "SELECT messageId FROM single_message_overrides " +
                                "WHERE targetCategory < 'SPAM' OR targetCategory > 'SPAM'",
                        bindArgs = emptyArray(),
                        expectedIndex = OVERRIDE_COMPOSITE_INDEX,
                    )
                assertFalse(
                    "Expected no SCAN single_message_overrides, got: ${nonSpamPlan.joinToString(" | ")}",
                    nonSpamPlan.any { it.contains("SCAN single_message_overrides", ignoreCase = true) },
                )

                assertIndexedWithoutTempBTree(
                    db = sqliteDb,
                    label = "getDistinctVaultOwnedThreadIds",
                    sql =
                        "SELECT DISTINCT thread_id FROM message_meta " +
                            "WHERE storage_state = 'VAULT_OWNED'",
                    bindArgs = emptyArray(),
                    expectedIndex = MESSAGE_META_COMPOSITE_INDEX,
                )
            } finally {
                migratedDb.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun benchmark_comparesHotQueriesBeforeAndAfterCompositeIndexesAcrossThousandsOfRows() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val baseTime = 1_840_000_000_000L
                val rowCount = 3_000
                seedBenchmarkKeywordRules(db, baseTime, rowCount)
                seedBenchmarkMoveRules(db, baseTime, rowCount)
                seedBenchmarkOverrides(db, baseTime, rowCount)
                seedBenchmarkMessageMetas(db, baseTime, rowCount)

                val sqliteDb = db.openHelper.writableDatabase
                val iterations = 20

                val indexedKeywordIds = db.keywordSortingRuleDao().getEnabledSnapshot().map { it.ruleId }
                val indexedSenderIds = db.scopedMoveRuleDao().getRulesForSender("SENDER_001").map { it.ruleId }
                val indexedNonSpamIds = db.singleMessageOverrideDao().getNonSpamMessageIds().toSet()
                val indexedVaultThreads = db.vaultTrashDao().getDistinctVaultOwnedThreadIds().toSet()

                val afterKeyword = measureQuery(sqliteDb, iterations, SQL_GET_ENABLED_KEYWORDS)
                val afterSender = measureQuery(sqliteDb, iterations, SQL_GET_RULES_FOR_SENDER, arrayOf("SENDER_001"))
                val afterNonSpam = measureQuery(sqliteDb, iterations, SQL_GET_NON_SPAM_V45)
                val afterVaultThreads = measureQuery(sqliteDb, iterations, SQL_GET_VAULT_THREADS)

                // Drop the four v45 composite indexes to simulate schema v44 on the exact same dataset.
                sqliteDb.execSQL("DROP INDEX IF EXISTS `$KEYWORD_COMPOSITE_INDEX`")
                sqliteDb.execSQL("DROP INDEX IF EXISTS `$MOVE_RULE_COMPOSITE_INDEX`")
                sqliteDb.execSQL("DROP INDEX IF EXISTS `$OVERRIDE_COMPOSITE_INDEX`")
                sqliteDb.execSQL("DROP INDEX IF EXISTS `$MESSAGE_META_COMPOSITE_INDEX`")

                assertEquals(
                    readStringColumn(sqliteDb, SQL_GET_ENABLED_KEYWORDS, column = "rule_id"),
                    indexedKeywordIds,
                )
                assertEquals(
                    readStringColumn(sqliteDb, SQL_GET_RULES_FOR_SENDER, arrayOf("SENDER_001"), column = "ruleId"),
                    indexedSenderIds,
                )
                assertEquals(
                    readStringColumn(sqliteDb, SQL_GET_NON_SPAM_V44, column = "messageId").toSet(),
                    indexedNonSpamIds,
                )
                assertEquals(
                    readLongColumn(sqliteDb, SQL_GET_VAULT_THREADS, column = "thread_id").toSet(),
                    indexedVaultThreads,
                )

                val beforeKeyword = measureQuery(sqliteDb, iterations, SQL_GET_ENABLED_KEYWORDS)
                val beforeSender = measureQuery(sqliteDb, iterations, SQL_GET_RULES_FOR_SENDER, arrayOf("SENDER_001"))
                val beforeNonSpam = measureQuery(sqliteDb, iterations, SQL_GET_NON_SPAM_V44)
                val beforeVaultThreadsTiming = measureQuery(sqliteDb, iterations, SQL_GET_VAULT_THREADS)

                println(
                    "Room v45 Composite Index Benchmark ($rowCount rows/table, median/p95 us over $iterations runs): " +
                        "getEnabledSnapshot v44=${beforeKeyword.first}/${beforeKeyword.second} -> " +
                        "v45=${afterKeyword.first}/${afterKeyword.second} | " +
                        "getRulesForSender v44=${beforeSender.first}/${beforeSender.second} -> " +
                        "v45=${afterSender.first}/${afterSender.second} | " +
                        "getNonSpamMessageIds v44=${beforeNonSpam.first}/${beforeNonSpam.second} -> " +
                        "v45=${afterNonSpam.first}/${afterNonSpam.second} | " +
                        "getDistinctVaultOwnedThreadIds " +
                        "v44=${beforeVaultThreadsTiming.first}/${beforeVaultThreadsTiming.second} -> " +
                        "v45=${afterVaultThreads.first}/${afterVaultThreads.second}",
                )

                assertTrue(afterKeyword.first >= 0)
                assertTrue(afterSender.first >= 0)
                assertTrue(afterNonSpam.first >= 0)
                assertTrue(afterVaultThreads.first >= 0)
            } finally {
                db.close()
            }
        }

    private suspend fun seedBenchmarkKeywordRules(
        db: PrivateSmsDatabase,
        baseTime: Long,
        rowCount: Int,
    ) {
        val keywordRules =
            (1..rowCount).map { idx ->
                KeywordSortingRuleEntity(
                    ruleId = "bench-kw-$idx",
                    keyword = "keyword_$idx",
                    targetCategory = if (idx % 2 == 0) "PROMOTIONS" else "TRANSACTIONS",
                    customFolderName = null,
                    matchMode = "CONTAINS",
                    isEnabled = idx % 3 != 0,
                    priority = idx % 10,
                    createdAtEpochMs = baseTime + idx,
                    updatedAtEpochMs = baseTime + ((idx * 17) % rowCount),
                )
            }
        db.keywordSortingRuleDao().upsertAll(keywordRules)
    }

    private suspend fun seedBenchmarkMoveRules(
        db: PrivateSmsDatabase,
        baseTime: Long,
        rowCount: Int,
    ) {
        val moveRules =
            (1..rowCount).map { idx ->
                val sender = "SENDER_${(idx % 20).toString().padStart(3, '0')}"
                ScopedMoveRuleEntity(
                    ruleId = "bench-smr-$idx",
                    normalizedSender = sender,
                    displaySender = sender,
                    scope = "SIMILAR_MESSAGES",
                    targetCategory = "TRANSACTIONS",
                    customFolderName = null,
                    normalizedTemplateHash = "hash_$idx",
                    scopedCompositeKey = "$sender|hash_$idx",
                    intentLabelsCsv = "PAYMENT",
                    createdAtEpochMs = baseTime + idx,
                    updatedAtEpochMs = baseTime + ((idx * 31) % rowCount),
                )
            }
        db.scopedMoveRuleDao().upsertRulesInTransaction(moveRules)
    }

    private suspend fun seedBenchmarkOverrides(
        db: PrivateSmsDatabase,
        baseTime: Long,
        rowCount: Int,
    ) {
        val overrides =
            (1..rowCount).map { idx ->
                val category =
                    when {
                        idx % 4 != 0 -> "SPAM"
                        idx % 8 == 0 -> "TRANSACTIONS"
                        else -> "PERSONAL"
                    }
                SingleMessageOverrideEntity(
                    messageId = "bench-msg-$idx",
                    targetCategory = category,
                    customFolderName = null,
                    updatedAtEpochMs = baseTime + idx,
                )
            }
        db.singleMessageOverrideDao().upsertOverridesInTransaction(overrides)
    }

    private suspend fun seedBenchmarkMessageMetas(
        db: PrivateSmsDatabase,
        baseTime: Long,
        rowCount: Int,
    ) {
        val metas =
            (1..rowCount).map { idx ->
                val state =
                    when (idx % 5) {
                        0 -> MessageStorageState.VAULT_OWNED
                        1 -> MessageStorageState.TRASH_OWNED
                        else -> MessageStorageState.PROVIDER_BACKED
                    }
                MessageMetaEntity(
                    threadId = (idx % 120).toLong() + 1L,
                    address = "+91980000${(idx % 120).toString().padStart(4, '0')}",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = if (state == MessageStorageState.PROVIDER_BACKED) idx.toLong() else null,
                    storageState = state,
                    timestampMillis = baseTime + idx * 1_000L,
                    isRead = true,
                    displayTitle = "Sender $idx",
                    previewSummary = "Preview $idx",
                    createdAtMillis = baseTime + idx,
                    updatedAtMillis = baseTime + idx,
                )
            }
        db.withTransaction {
            val vaultTrashDao = db.vaultTrashDao()
            metas.forEach { vaultTrashDao.insertMessageMeta(it) }
        }
    }

    private fun measureQuery(
        db: SupportSQLiteDatabase,
        iterations: Int,
        sql: String,
        bindArgs: Array<Any> = emptyArray(),
    ): Pair<Long, Long> =
        measureMedianAndP95Micros(iterations) {
            db.query(sql, bindArgs).use { it.count }
        }

    private fun readStringColumn(
        db: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any> = emptyArray(),
        column: String,
    ): List<String> =
        db.query(sql, bindArgs).use { cursor ->
            buildList {
                val idx = cursor.getColumnIndexOrThrow(column)
                while (cursor.moveToNext()) add(cursor.getString(idx))
            }
        }

    private fun readLongColumn(
        db: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any> = emptyArray(),
        column: String,
    ): List<Long> =
        db.query(sql, bindArgs).use { cursor ->
            buildList {
                val idx = cursor.getColumnIndexOrThrow(column)
                while (cursor.moveToNext()) add(cursor.getLong(idx))
            }
        }

    @Suppress("LongMethod")
    private fun seedVersion44Database(
        context: Context,
        now: Long,
    ) {
        val pre45Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 44 }
        val v44Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(44) {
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
                            pre45Migrations.forEach { it.migrate(db) }

                            db.execSQL(
                                """
                                INSERT INTO `keyword_sorting_rules` (
                                    `rule_id`, `keyword`, `target_category`, `custom_folder_name`,
                                    `match_mode`, `is_enabled`, `priority`,
                                    `created_at_epoch_ms`, `updated_at_epoch_ms`
                                ) VALUES
                                    ('kw-low', 'sale', 'PROMOTIONS', NULL, 'CONTAINS', 1, 1, $now, ${now + 50}),
                                    ('kw-high-old', 'otp', 'TRANSACTIONS', NULL, 'CONTAINS', 1, 10, $now, ${now + 10}),
                                    ('kw-high-new', 'upi', 'TRANSACTIONS', NULL, 'CONTAINS', 1, 10, $now, ${now + 90}),
                                    ('kw-disabled', 'promo', 'SPAM', NULL, 'CONTAINS', 0, 99, $now, ${now + 100})
                                """.trimIndent(),
                            )

                            db.execSQL(
                                """
                                INSERT INTO `scoped_move_rules` (
                                    `ruleId`, `normalizedSender`, `displaySender`, `scope`,
                                    `targetCategory`, `customFolderName`, `normalizedTemplateHash`,
                                    `scopedCompositeKey`, `intentLabelsCsv`,
                                    `createdAtEpochMs`, `updatedAtEpochMs`
                                ) VALUES
                                    ('smr-hdfc-1', 'HDFCBK', 'AX-HDFCBK', 'SIMILAR_MESSAGES',
                                     'TRANSACTIONS', NULL, 'h1', 'k1', 'PAYMENT', $now, ${now + 10}),
                                    ('smr-hdfc-2', 'HDFCBK', 'AX-HDFCBK', 'ALL_NON_OTP',
                                     'PERSONAL', NULL, 'h2', 'k2', '', $now, ${now + 40}),
                                    ('smr-icici-1', 'ICICIB', 'AX-ICICIB', 'ALL_NON_OTP',
                                     'TRANSACTIONS', NULL, 'h3', 'k3', '', $now, ${now + 80}),
                                    ('smr-other-1', 'OTHER', 'AX-OTHER', 'ALL_NON_OTP',
                                     'PROMOTIONS', NULL, 'h4', 'k4', '', $now, ${now + 99})
                                """.trimIndent(),
                            )

                            db.execSQL(
                                """
                                INSERT INTO `single_message_overrides` (
                                    `messageId`, `targetCategory`, `customFolderName`, `updatedAtEpochMs`
                                ) VALUES
                                    ('msg-spam-upper', 'SPAM', NULL, $now),
                                    ('msg-spam-lower', 'spam', NULL, ${now + 1}),
                                    ('msg-spam-mixed', ' Spam ', NULL, ${now + 2}),
                                    ('msg-txn-lower', 'transactions', NULL, ${now + 3}),
                                    ('msg-personal-mixed', 'Personal', NULL, ${now + 4})
                                """.trimIndent(),
                            )

                            db.execSQL(
                                """
                                INSERT INTO `message_meta` (
                                    `thread_id`, `address`, `protocol`, `provider_message_id`,
                                    `storage_state`, `origin_before_trash`, `timestamp_millis`,
                                    `is_read`, `display_title`, `preview_summary`,
                                    `attachment_count`, `mms_photo_count`,
                                    `trashed_at_millis`, `purge_eligible_at_millis`,
                                    `created_at_millis`, `updated_at_millis`,
                                    `subscription_id`, `sim_slot`, `normalized_address`
                                ) VALUES
                                    (101, '+919820100101', 'SMS', NULL, 'VAULT_OWNED', NULL, $now,
                                     1, 'Vault 1a', 'Hidden', 0, 0, NULL, NULL, $now, $now, 1, 0, '+919820100101'),
                                    (101, '+919820100101', 'SMS', NULL, 'VAULT_OWNED', NULL, ${now + 1},
                                     1, 'Vault 1b', 'Hidden', 0, 0, NULL, NULL, $now, $now, 1, 0, '+919820100101'),
                                    (202, '+919820100202', 'SMS', NULL, 'VAULT_OWNED', NULL, ${now + 2},
                                     1, 'Vault 2', 'Hidden', 0, 0, NULL, NULL, $now, $now, 1, 0, '+919820100202'),
                                    (303, '+919820100303', 'SMS', 9001, 'PROVIDER_BACKED', NULL, ${now + 3},
                                     1, 'Inbox', 'Visible', 0, 0, NULL, NULL, $now, $now, 1, 0, '+919820100303'),
                                    (404, '+919820100404', 'SMS', NULL, 'TRASH_OWNED', 'PROVIDER_BACKED', ${now + 4},
                                     1, 'Trash', 'Trashed', 0, 0, $now, ${now + 100}, $now, $now, 1, 0, '+919820100404')
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v44Config).use { helper ->
            helper.writableDatabase
        }
    }

    private fun assertIndexedWithoutTempBTree(
        db: SupportSQLiteDatabase,
        label: String,
        sql: String,
        bindArgs: Array<Any>,
        expectedIndex: String,
    ): List<String> {
        val planLines = explainQueryPlan(db, sql, bindArgs)
        val joinedPlan = planLines.joinToString(" | ")
        assertTrue(
            "Expected $label to use index $expectedIndex, got: $joinedPlan",
            planLines.any { line ->
                line.contains("USING INDEX $expectedIndex", ignoreCase = true) ||
                    line.contains("USING COVERING INDEX $expectedIndex", ignoreCase = true)
            },
        )
        assertFalse(
            "Expected $label to avoid USE TEMP B-TREE, got: $joinedPlan",
            planLines.any { it.contains("USE TEMP B-TREE", ignoreCase = true) },
        )
        return planLines
    }

    private fun readIndexNames(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val result = LinkedHashSet<String>()
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) {
                    result += cursor.getString(nameIdx)
                }
            }
        }
        return result
    }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any>,
    ): List<String> {
        val lines = ArrayList<String>()
        db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            val fallbackIdx = if (detailIdx >= 0) detailIdx else cursor.columnCount - 1
            while (cursor.moveToNext()) {
                lines += cursor.getString(fallbackIdx)
            }
        }
        return lines
    }

    private fun measureMedianAndP95Micros(
        iterations: Int,
        block: () -> Unit,
    ): Pair<Long, Long> {
        repeat(3) { block() }
        val samples = LongArray(iterations)
        for (i in 0 until iterations) {
            val start = System.nanoTime()
            block()
            samples[i] = (System.nanoTime() - start) / 1_000L
        }
        samples.sort()
        val median = samples[iterations / 2]
        val p95 = samples[((iterations - 1) * 95) / 100]
        return median to p95
    }

    companion object {
        private const val KEYWORD_COMPOSITE_INDEX =
            "index_keyword_sorting_rules_is_enabled_priority_updated_at_epoch_ms"
        private const val MOVE_RULE_COMPOSITE_INDEX =
            "index_scoped_move_rules_normalizedSender_updatedAtEpochMs"
        private const val OVERRIDE_COMPOSITE_INDEX =
            "index_single_message_overrides_targetCategory_messageId"
        private const val MESSAGE_META_COMPOSITE_INDEX =
            "index_message_meta_storage_state_thread_id"

        private const val SQL_GET_ENABLED_KEYWORDS =
            "SELECT * FROM keyword_sorting_rules WHERE is_enabled = 1 ORDER BY priority DESC, updated_at_epoch_ms DESC"
        private const val SQL_GET_RULES_FOR_SENDER =
            "SELECT * FROM scoped_move_rules WHERE normalizedSender = ? ORDER BY updatedAtEpochMs DESC"
        private const val SQL_GET_NON_SPAM_V44 =
            "SELECT messageId FROM single_message_overrides WHERE UPPER(targetCategory) != 'SPAM'"
        private const val SQL_GET_NON_SPAM_V45 =
            "SELECT messageId FROM single_message_overrides WHERE targetCategory < 'SPAM' OR targetCategory > 'SPAM'"
        private const val SQL_GET_VAULT_THREADS =
            "SELECT DISTINCT thread_id FROM message_meta WHERE storage_state = 'VAULT_OWNED'"
    }
}
