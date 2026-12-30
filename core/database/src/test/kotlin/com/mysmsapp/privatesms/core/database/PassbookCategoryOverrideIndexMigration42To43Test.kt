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
class PassbookCategoryOverrideIndexMigration42To43Test {
    private val dbName = "passbook_category_override_index_migration_42_43_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun migration42To43_createsCategoryNameIndexPreservesDataIsIdempotentAndUsesIndexPlan() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            val now = 1_830_000_000_000L
            seedVersion42Database(context, now)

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

                // Verify idempotency: running MIGRATION_42_43 twice must succeed cleanly.
                DatabaseMigrations.MIGRATION_42_43.migrate(sqliteDb)

                // Verify index exists in PRAGMA index_list.
                val indexes = readIndexNames(sqliteDb, "passbook_category_overrides")
                assertTrue(
                    "Expected $CATEGORY_NAME_INDEX in $indexes",
                    CATEGORY_NAME_INDEX in indexes,
                )

                // Verify EXPLAIN QUERY PLAN for deleteByCategoryName uses the category_name index.
                val planLines =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM passbook_category_overrides WHERE category_name = ?",
                        arrayOf("CUSTOM:goa_trip"),
                    )
                val joinedPlan = planLines.joinToString(" | ")
                assertTrue(
                    "Expected SEARCH ... USING [COVERING ]INDEX $CATEGORY_NAME_INDEX, got: $joinedPlan",
                    planLines.any { line ->
                        line.contains("SEARCH", ignoreCase = true) &&
                            line.contains(Regex("USING (COVERING )?INDEX $CATEGORY_NAME_INDEX", RegexOption.IGNORE_CASE))
                    },
                )
                assertFalse(
                    "Expected no full table SCAN, got: $joinedPlan",
                    planLines.any { it.contains("SCAN passbook_category_overrides", ignoreCase = true) },
                )

                // Verify existing rows survived intact and indexed deleteByCategoryName works.
                val dao = migratedDb.passbookCategoryOverrideDao()
                val beforeDelete = dao.getAllSnapshot().associate { it.transactionId to it.categoryName }
                assertEquals(
                    mapOf(
                        "txn-v42-1" to "CUSTOM:goa_trip",
                        "txn-v42-2" to "CUSTOM:goa_trip",
                        "txn-v42-3" to "FOOD_AND_DINING",
                    ),
                    beforeDelete,
                )

                dao.deleteByCategoryName("CUSTOM:goa_trip")
                val afterDelete = dao.getAllSnapshot().associate { it.transactionId to it.categoryName }
                assertEquals(mapOf("txn-v42-3" to "FOOD_AND_DINING"), afterDelete)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun passbookCategoryOverrideDao_chunkedDeleteAndApplyChangesHandleMoreThan999Ids() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookCategoryOverrideDao()
                val now = 1_830_000_000_000L
                val totalInitial = 1_250
                val initialEntities =
                    (1..totalInitial).map { idx ->
                        PassbookCategoryOverrideEntity(
                            transactionId = "txn-$idx",
                            categoryName = if (idx % 2 == 0) "TRAVEL" else "FOOD_AND_DINING",
                            updatedAtEpochMillis = now + idx,
                        )
                    }
                dao.applyChanges(toUpsert = initialEntities, toDelete = emptyList())
                assertEquals(totalInitial, dao.getAllSnapshot().size)

                // Delete 1,100 IDs (>999 SQLite bind-parameter limit) while upserting 5 rows atomically.
                val idsToDelete = (1..1_100).map { "txn-$it" } + listOf("txn-1", "txn-2")
                val entitiesToUpsert =
                    listOf(
                        PassbookCategoryOverrideEntity("txn-1101", "SHOPPING", now + 5_000L),
                        PassbookCategoryOverrideEntity("txn-new-1", "CUSTOM:weekend", now + 5_001L),
                    )
                dao.applyChanges(toUpsert = entitiesToUpsert, toDelete = idsToDelete)

                val remaining = dao.getAllSnapshot().associate { it.transactionId to it.categoryName }
                assertEquals(151, remaining.size)
                assertFalse("txn-1" in remaining)
                assertFalse("txn-1100" in remaining)
                assertEquals("SHOPPING", remaining["txn-1101"])
                assertEquals("CUSTOM:weekend", remaining["txn-new-1"])

                // Direct deleteByTransactionIds with >999 IDs also completes without bind-parameter errors.
                val bulkClearIds = (1..1_050).map { "txn-extra-$it" }
                dao.upsertAll(
                    bulkClearIds.mapIndexed { i, id ->
                        PassbookCategoryOverrideEntity(id, "BILLS", now + 10_000L + i)
                    },
                )
                assertEquals(151 + 1_050, dao.getAllSnapshot().size)

                dao.deleteByTransactionIds(bulkClearIds)
                assertEquals(151, dao.getAllSnapshot().size)
            } finally {
                db.close()
            }
        }

    private fun seedVersion42Database(
        context: Context,
        now: Long,
    ) {
        val pre43Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 42 }
        val v42Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(42) {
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
                            pre43Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_category_overrides` (
                                    `transaction_id`, `category_name`, `updated_at_epoch_millis`
                                ) VALUES
                                    ('txn-v42-1', 'CUSTOM:goa_trip', $now),
                                    ('txn-v42-2', 'CUSTOM:goa_trip', ${now + 1}),
                                    ('txn-v42-3', 'FOOD_AND_DINING', ${now + 2})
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
        FrameworkSQLiteOpenHelperFactory().create(v42Config).use { helper ->
            helper.writableDatabase
        }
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

    companion object {
        private const val CATEGORY_NAME_INDEX = "index_passbook_category_overrides_category_name"
    }
}
