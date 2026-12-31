package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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
class WaveN1251PinnedSqlIndexesMigration74To75Test {
    private val dbName = "wave_n1251_migration_74_75_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_74_75 creates covering indexes, preserves rows, is idempotent, and satisfies query plans`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion74Database(context, dbName)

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
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }

                assertV75IndexesInstalled(sqliteDb)
                assertPreservedRowsAndOrdering(migratedDb)

                // Re-running MIGRATION_74_75 must be idempotent and preserve all rows and indexes.
                DatabaseMigrations.MIGRATION_74_75.migrate(sqliteDb)
                assertV75IndexesInstalled(sqliteDb)
                assertPreservedRowsAndOrdering(migratedDb)

                assertPinnedQueryPlansOptimized(sqliteDb)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `benchmark compares pinned message queries at 10000 messages and 20 pins before and after v75`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedBenchmarkDataset(sqliteDb, threadId = 42L, messageCount = 10_000, pinCount = 20)

                val visibleSql = toPositionalSql(VISIBLE_PINNED_MESSAGE_SQL)
                val visibleWithExcludedSql = toPositionalSql(VISIBLE_PINNED_MESSAGE_WITH_EXCLUDED_ADDRESSES_SQL)
                val visibleArgs = arrayOf<Any>(42L, 42L, 42L)
                val visibleWithExcludedArgs = arrayOf<Any>(42L, 42L, 42L, 1, 42L, "+15559990001")

                val postFixVisibleIds = readStringColumn(sqliteDb, visibleSql, visibleArgs, "message_id")
                val postFixExcludedIds =
                    readStringColumn(sqliteDb, visibleWithExcludedSql, visibleWithExcludedArgs, "message_id")
                assertEquals(20, postFixVisibleIds.size)
                assertEquals(postFixVisibleIds, postFixExcludedIds)

                val postFixVisibleMicros = measureQueryMicros(sqliteDb, iterations = 11, visibleSql, visibleArgs)
                val postFixExcludedMicros =
                    measureQueryMicros(sqliteDb, iterations = 11, visibleWithExcludedSql, visibleWithExcludedArgs)

                // Revert to v74 indexes and unhoisted correlated SQL on the exact same dataset.
                REVERT_TO_V74_INDEX_SQL.forEach(sqliteDb::execSQL)
                val preFixVisibleArgs = arrayOf<Any>(42L)
                val preFixExcludedArgs = arrayOf<Any>(42L, 1, "+15559990001")

                val preFixVisibleIds = readStringColumn(sqliteDb, LEGACY_VISIBLE_SQL, preFixVisibleArgs, "message_id")
                val preFixExcludedIds =
                    readStringColumn(sqliteDb, LEGACY_VISIBLE_WITH_EXCLUDED_SQL, preFixExcludedArgs, "message_id")
                assertEquals(postFixVisibleIds, preFixVisibleIds)
                assertEquals(postFixExcludedIds, preFixExcludedIds)

                val preFixVisibleMicros =
                    measureQueryMicros(sqliteDb, iterations = 5, LEGACY_VISIBLE_SQL, preFixVisibleArgs)
                val preFixExcludedMicros =
                    measureQueryMicros(sqliteDb, iterations = 5, LEGACY_VISIBLE_WITH_EXCLUDED_SQL, preFixExcludedArgs)

                println(
                    "Wave N1251 Pinned SQL Benchmark (10,000 messages, 20 pins, median/p95 us): " +
                        "observePinnedMessages pre=$preFixVisibleMicros -> post=$postFixVisibleMicros | " +
                        "observeVisiblePinnedMessages pre=$preFixExcludedMicros -> post=$postFixExcludedMicros",
                )
                assertTrue(
                    "Expected post-fix observePinnedMessages median (${postFixVisibleMicros.first} us) < 4000 us",
                    postFixVisibleMicros.first < 4_000L,
                )
                assertTrue(
                    "Expected post-fix observeVisiblePinnedMessages median (${postFixExcludedMicros.first} us) < 4000 us",
                    postFixExcludedMicros.first < 4_000L,
                )
            } finally {
                db.close()
            }
        }
}

private fun assertV75IndexesInstalled(db: SupportSQLiteDatabase) {
    val metaIndexes = readIndexNames(db, "message_meta")
    assertTrue(
        "Expected $MESSAGE_META_THREAD_ADDR_INDEX in $metaIndexes",
        MESSAGE_META_THREAD_ADDR_INDEX in metaIndexes,
    )

    val pinnedIndexes = readIndexNames(db, "pinned_messages")
    assertFalse(
        "Expected legacy index $LEGACY_PINNED_INDEX dropped: $pinnedIndexes",
        LEGACY_PINNED_INDEX in pinnedIndexes,
    )
    assertTrue(
        "Expected $NEW_PINNED_INDEX in $pinnedIndexes",
        NEW_PINNED_INDEX in pinnedIndexes,
    )
}

private suspend fun assertPreservedRowsAndOrdering(db: PrivateSmsDatabase) {
    val pinnedDao = db.pinnedMessageDao()
    val threadPins = pinnedDao.getPinnedMessages(42L)
    assertEquals(
        listOf("sms:103", "sms:101", "sms:102"),
        threadPins.map { it.messageId },
    )
    assertEquals("Newest pin", threadPins[0].previewText)
    assertEquals("Tied A", threadPins[1].previewText)
    assertEquals("Tied B", threadPins[2].previewText)

    val metas =
        db.vaultTrashDao().findByProviderMessages(
            protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.SMS,
            providerMessageIds = listOf(101L, 102L, 103L),
        )
    assertEquals(3, metas.size)
}

private fun assertPinnedQueryPlansOptimized(db: SupportSQLiteDatabase) {
    val visiblePlan =
        explainQueryPlan(
            db = db,
            sql = toPositionalSql(VISIBLE_PINNED_MESSAGE_SQL),
            bindArgs = arrayOf(42L, 42L, 42L),
        )
    assertPlanOptimized("VISIBLE_PINNED_MESSAGE_SQL", visiblePlan)

    val excludedPlan =
        explainQueryPlan(
            db = db,
            sql = toPositionalSql(VISIBLE_PINNED_MESSAGE_WITH_EXCLUDED_ADDRESSES_SQL),
            bindArgs = arrayOf(42L, 42L, 42L, 1, 42L, "+15559990001"),
        )
    assertPlanOptimized("VISIBLE_PINNED_MESSAGE_WITH_EXCLUDED_ADDRESSES_SQL", excludedPlan)
}

private fun assertPlanOptimized(
    label: String,
    lines: List<String>,
) {
    val joined = lines.joinToString("\n")
    assertTrue(
        "Expected $label to use $NEW_PINNED_INDEX, got:\n$joined",
        joined.contains(NEW_PINNED_INDEX, ignoreCase = true),
    )
    assertTrue(
        "Expected $label to use COVERING INDEX $MESSAGE_META_THREAD_ADDR_INDEX, got:\n$joined",
        joined.contains("COVERING INDEX $MESSAGE_META_THREAD_ADDR_INDEX", ignoreCase = true),
    )
    assertFalse(
        "Expected no USE TEMP B-TREE for $label, got:\n$joined",
        joined.contains("USE TEMP B-TREE", ignoreCase = true),
    )
    // Verify message_meta is evaluated inside non-correlated SCALAR SUBQUERY, never a CORRELATED SCALAR SUBQUERY.
    var insideCorrelatedSubquery = false
    for (line in lines) {
        if (line.contains("CORRELATED SCALAR SUBQUERY", ignoreCase = true)) {
            insideCorrelatedSubquery = true
        } else if (line.contains("SCALAR SUBQUERY", ignoreCase = true)) {
            insideCorrelatedSubquery = false
        }
        assertFalse(
            "Expected message_meta not to run inside CORRELATED SCALAR SUBQUERY for $label, got:\n$joined",
            insideCorrelatedSubquery && line.contains("message_meta", ignoreCase = true),
        )
    }
}

private fun explainQueryPlan(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
): List<String> =
    buildList {
        db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                add(if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1))
            }
        }
    }

private fun toPositionalSql(roomSql: String): String =
    roomSql
        .replace(":threadId", "?")
        .replace(":hasExcludedVaultAddresses", "?")
        .replace(":excludedVaultAddresses", "?")

private fun readIndexNames(
    db: SupportSQLiteDatabase,
    tableName: String,
): Set<String> =
    buildSet {
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) add(cursor.getString(nameIdx))
            }
        }
    }

private fun seedVersion74Database(
    context: Context,
    dbName: String,
) {
    val pre75Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 74 }
    val v74Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(74) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(SEED_APP_METADATA_TABLE_SQL)
                        db.execSQL(SEED_APP_METADATA_INDEX_SQL)
                        pre75Migrations.forEach { it.migrate(db) }
                        db.execSQL(SEED_V74_MESSAGE_META_SQL)
                        db.execSQL(SEED_V74_PINNED_MESSAGES_SQL)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build()
    FrameworkSQLiteOpenHelperFactory().create(v74Config).use { helper ->
        helper.writableDatabase
    }
}

private fun seedBenchmarkDataset(
    db: SupportSQLiteDatabase,
    threadId: Long,
    messageCount: Int,
    pinCount: Int,
) {
    val baseTs = 1_800_000_000_000L
    db.beginTransaction()
    try {
        db.execSQL(
            "INSERT OR REPLACE INTO vaulted_thread_rule (thread_id, normalized_address_key, locked_at_millis) " +
                "VALUES (999999, '+15559999999', $baseTs)",
        )
        val metaStmt =
            db.compileStatement(
                "INSERT INTO message_meta (" +
                    "thread_id, address, protocol, provider_message_id, storage_state, timestamp_millis, " +
                    "is_read, display_title, preview_summary, attachment_count, mms_photo_count, " +
                    "created_at_millis, updated_at_millis, normalized_address" +
                    ") VALUES (?, ?, 'SMS', ?, 'PROVIDER_BACKED', ?, 1, ?, ?, 0, 0, ?, ?, ?)",
            )
        for (i in 1..messageCount) {
            val ts = baseTs + i.toLong() * 1_000L
            val addr = "+15550000042"
            metaStmt.clearBindings()
            metaStmt.bindLong(1, threadId)
            metaStmt.bindString(2, addr)
            metaStmt.bindLong(3, i.toLong())
            metaStmt.bindLong(4, ts)
            metaStmt.bindString(5, addr)
            metaStmt.bindString(6, "Message $i")
            metaStmt.bindLong(7, ts)
            metaStmt.bindLong(8, ts)
            metaStmt.bindString(9, addr)
            metaStmt.executeInsert()
        }

        val pinStmt =
            db.compileStatement(
                "INSERT INTO pinned_messages (" +
                    "thread_id, message_id, preview_text, message_timestamp_epoch_millis, pinned_at_epoch_millis" +
                    ") VALUES (?, ?, ?, ?, ?)",
            )
        for (i in 1..pinCount) {
            val ts = baseTs + i.toLong() * 10_000L
            pinStmt.clearBindings()
            pinStmt.bindLong(1, threadId)
            pinStmt.bindString(2, "sms:$i")
            pinStmt.bindString(3, "Pinned $i")
            pinStmt.bindLong(4, ts)
            pinStmt.bindLong(5, ts)
            pinStmt.executeInsert()
        }
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

private fun readStringColumn(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
    column: String,
): List<String> =
    buildList {
        db.query(sql, bindArgs).use { cursor ->
            val idx = cursor.getColumnIndexOrThrow(column)
            while (cursor.moveToNext()) {
                add(cursor.getString(idx))
            }
        }
    }

private fun measureQueryMicros(
    db: SupportSQLiteDatabase,
    iterations: Int,
    sql: String,
    bindArgs: Array<Any>,
): Pair<Long, Long> {
    db.query(sql, bindArgs).use { cursor ->
        while (cursor.moveToNext()) {
            // Warm up query plan cache.
        }
    }
    val samples =
        LongArray(iterations) {
            val start = System.nanoTime()
            db.query(sql, bindArgs).use { cursor ->
                while (cursor.moveToNext()) {
                    // Drain cursor.
                }
            }
            (System.nanoTime() - start) / 1_000L
        }
    samples.sort()
    val median = samples[samples.size / 2]
    val p95 = samples[((samples.size - 1) * 95) / 100]
    return median to p95
}

private const val MESSAGE_META_THREAD_ADDR_INDEX = "index_message_meta_thread_id_normalized_address"
private const val LEGACY_PINNED_INDEX = "index_pinned_messages_thread_id_pinned_at_epoch_millis"
private const val NEW_PINNED_INDEX = "index_pinned_messages_thread_id_pinned_at_epoch_millis_message_id"

private val REVERT_TO_V74_INDEX_SQL =
    listOf(
        "DROP INDEX IF EXISTS `$MESSAGE_META_THREAD_ADDR_INDEX`",
        "DROP INDEX IF EXISTS `$NEW_PINNED_INDEX`",
        "CREATE INDEX IF NOT EXISTS `$LEGACY_PINNED_INDEX` " +
            "ON `pinned_messages` (`thread_id`, `pinned_at_epoch_millis`)",
    )

private val LEGACY_VISIBLE_SQL =
    """
    SELECT pm.* FROM pinned_messages pm
    WHERE pm.thread_id = ?
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule vtr
          WHERE vtr.thread_id = pm.thread_id
      )
      AND NOT EXISTS (
          SELECT 1 FROM message_meta mm
          INNER JOIN vaulted_thread_rule vtr
              ON mm.normalized_address != ''
              AND vtr.normalized_address_key = mm.normalized_address
          WHERE mm.thread_id = pm.thread_id
      )
      AND NOT EXISTS (
          SELECT 1 FROM suppression_tombstone st
          WHERE st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
            AND st.protocol = CASE
                WHEN pm.message_id LIKE 'sms:%' THEN 'SMS'
                WHEN pm.message_id LIKE 'mms:%' THEN 'MMS'
            END
            AND st.suppressed_provider_id = CAST(SUBSTR(pm.message_id, 5) AS INTEGER)
            AND (
                (st.protocol = 'SMS' AND pm.message_id = 'sms:' || st.suppressed_provider_id)
                OR (st.protocol = 'MMS' AND pm.message_id = 'mms:' || st.suppressed_provider_id)
            )
      )
    ORDER BY pm.pinned_at_epoch_millis DESC, pm.message_id ASC
    """.trimIndent()

private val LEGACY_VISIBLE_WITH_EXCLUDED_SQL =
    """
    SELECT pm.* FROM pinned_messages pm
    WHERE pm.thread_id = ?
      AND NOT EXISTS (
          SELECT 1 FROM vaulted_thread_rule vtr
          WHERE vtr.thread_id = pm.thread_id
      )
      AND NOT EXISTS (
          SELECT 1 FROM message_meta mm
          INNER JOIN vaulted_thread_rule vtr
              ON mm.normalized_address != ''
              AND vtr.normalized_address_key = mm.normalized_address
          WHERE mm.thread_id = pm.thread_id
      )
      AND (
          ? = 0
          OR NOT EXISTS (
              SELECT 1 FROM message_meta mm
              WHERE mm.thread_id = pm.thread_id
                AND mm.normalized_address != ''
                AND mm.normalized_address IN (?)
          )
      )
      AND NOT EXISTS (
          SELECT 1 FROM suppression_tombstone st
          WHERE st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
            AND st.protocol = CASE
                WHEN pm.message_id LIKE 'sms:%' THEN 'SMS'
                WHEN pm.message_id LIKE 'mms:%' THEN 'MMS'
            END
            AND st.suppressed_provider_id = CAST(SUBSTR(pm.message_id, 5) AS INTEGER)
            AND (
                (st.protocol = 'SMS' AND pm.message_id = 'sms:' || st.suppressed_provider_id)
                OR (st.protocol = 'MMS' AND pm.message_id = 'mms:' || st.suppressed_provider_id)
            )
      )
    ORDER BY pm.pinned_at_epoch_millis DESC, pm.message_id ASC
    """.trimIndent()

private val SEED_APP_METADATA_TABLE_SQL =
    """
    CREATE TABLE IF NOT EXISTS `app_metadata` (
        `metadata_key` TEXT NOT NULL,
        `metadata_value` TEXT NOT NULL,
        `created_at_epoch_millis` INTEGER NOT NULL,
        `updated_at_epoch_millis` INTEGER NOT NULL,
        PRIMARY KEY(`metadata_key`)
    )
    """.trimIndent()

private const val SEED_APP_METADATA_INDEX_SQL =
    "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
        "ON `app_metadata` (`updated_at_epoch_millis`)"

private val SEED_V74_MESSAGE_META_SQL =
    """
    INSERT INTO `message_meta` (
        `thread_id`, `address`, `protocol`, `provider_message_id`, `storage_state`,
        `timestamp_millis`, `is_read`, `display_title`, `preview_summary`,
        `attachment_count`, `mms_photo_count`, `created_at_millis`, `updated_at_millis`,
        `normalized_address`
    ) VALUES
        (42, '+15550000042', 'SMS', 101, 'PROVIDER_BACKED', 1800000001000, 1, '+15550000042', 'Tied A', 0, 0, 1800000001000, 1800000001000, '+15550000042'),
        (42, '+15550000042', 'SMS', 102, 'PROVIDER_BACKED', 1800000002000, 1, '+15550000042', 'Tied B', 0, 0, 1800000002000, 1800000002000, '+15550000042'),
        (42, '+15550000042', 'SMS', 103, 'PROVIDER_BACKED', 1800000003000, 1, '+15550000042', 'Newest pin', 0, 0, 1800000003000, 1800000003000, '+15550000042')
    """.trimIndent()

private val SEED_V74_PINNED_MESSAGES_SQL =
    """
    INSERT INTO `pinned_messages` (
        `thread_id`, `message_id`, `preview_text`, `message_timestamp_epoch_millis`, `pinned_at_epoch_millis`
    ) VALUES
        (42, 'sms:102', 'Tied B', 1800000002000, 1800000010000),
        (42, 'sms:101', 'Tied A', 1800000001000, 1800000010000),
        (42, 'sms:103', 'Newest pin', 1800000003000, 1800000020000)
    """.trimIndent()
