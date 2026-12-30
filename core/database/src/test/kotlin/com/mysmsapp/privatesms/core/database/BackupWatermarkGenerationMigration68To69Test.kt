package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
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
class BackupWatermarkGenerationMigration68To69Test {
    private val dbName = "backup_watermark_generation_migration_68_69_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `fresh in-memory databases seed all categories and install all triggers`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val bareDb =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                assertAllCategoriesSeededAndTriggersInstalled(bareDb)
                assertCategoryTriggersFireOnInsertUpdateDelete(bareDb)
            } finally {
                bareDb.close()
            }

            val helperDb = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                assertAllCategoriesSeededAndTriggersInstalled(helperDb)
                assertCategoryTriggersFireOnInsertUpdateDelete(helperDb)
            } finally {
                helperDb.close()
            }
        }

    @Test
    fun `MIGRATION_68_69 upgrades v68 database cleanly, is idempotent, and installs working triggers`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)
            seedV1Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                assertEquals("v68-preserved", migratedDb.appMetadataDao().getByKey("install_id")?.metadataValue)
                assertAllCategoriesSeededAndTriggersInstalled(migratedDb)
                assertMigration68To69IsIdempotent(migratedDb)
                assertCategoryTriggersFireOnInsertUpdateDelete(migratedDb)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedV1Database(context: Context) {
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqliteDb ->
            sqliteDb.version = 1
            sqliteDb.execSQL(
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
            sqliteDb.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                    "ON `app_metadata` (`updated_at_epoch_millis`)",
            )
            sqliteDb.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            sqliteDb.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) " +
                    "VALUES(42, '3fab0d6bf1afad28469d04cc8596228a')",
            )
            sqliteDb.execSQL(
                """
                INSERT INTO `app_metadata` (`metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`)
                VALUES ('install_id', 'v68-preserved', 1700000000000, 1700000005000)
                """.trimIndent(),
            )
        }
    }

    private suspend fun assertMigration68To69IsIdempotent(migratedDb: PrivateSmsDatabase) {
        val writableDb = migratedDb.openHelper.writableDatabase
        migratedDb.blockRuleDao().upsertRule(
            BlockRuleEntity("blk_idem", "SENDER", "+15551", "+15551", 1000L, 1000L),
        )
        val rulesGenBeforeRerun = migratedDb.backupWatermarkGenerationDao().getGeneration(BackupWatermarkCategory.RULES)
        assertTrue("Expected positive rules generation before idempotent re-run", (rulesGenBeforeRerun ?: 0L) > 0L)

        DatabaseMigrations.MIGRATION_68_69.migrate(writableDb)
        assertEquals(
            "Re-running MIGRATION_68_69 must preserve existing generation counter",
            rulesGenBeforeRerun,
            migratedDb.backupWatermarkGenerationDao().getGeneration(BackupWatermarkCategory.RULES),
        )
    }

    @Test
    fun `triggers self-heal if clearAllTables removes seeded generation rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                db.clearAllTables()
                assertTrue(db.backupWatermarkGenerationDao().getAllGenerations().isEmpty())

                db.blockRuleDao().upsertRule(
                    BlockRuleEntity("blk_heal", "SENDER", "+15552", "+15552", 1000L, 1000L),
                )
                assertEquals(1L, db.backupWatermarkGenerationDao().getGeneration(BackupWatermarkCategory.RULES))
            } finally {
                db.close()
            }
        }

    private suspend fun assertAllCategoriesSeededAndTriggersInstalled(db: PrivateSmsDatabase) {
        val rows = db.backupWatermarkGenerationDao().getAllGenerations()
        assertEquals(BackupWatermarkCategory.ALL.sorted(), rows.map { it.category })
        assertTrue("All initial generations must be >= 0", rows.all { it.generation >= 0L })

        val installedTriggers = queryInstalledTriggerNames(db.openHelper.readableDatabase)
        val expectedTriggers = BackupWatermarkTriggerSchema.expectedTriggerNames()
        val missing = expectedTriggers - installedTriggers
        assertTrue("Missing SQLite triggers: $missing", missing.isEmpty())
    }

    private suspend fun assertCategoryTriggersFireOnInsertUpdateDelete(db: PrivateSmsDatabase) {
        val dao = db.backupWatermarkGenerationDao()
        assertRulesTriggersFire(db, dao)
        assertOtherCategoryTriggersFire(db, dao)
    }

    private suspend fun assertRulesTriggersFire(
        db: PrivateSmsDatabase,
        dao: BackupWatermarkGenerationDao,
    ) {
        val rules0 = dao.getGeneration(BackupWatermarkCategory.RULES) ?: 0L
        db.blockRuleDao().upsertRule(BlockRuleEntity("blk_1", "SENDER", "+1999", "+1999", 1000L, 1000L))
        val rules1 = dao.getGeneration(BackupWatermarkCategory.RULES) ?: 0L
        assertTrue("block_rules INSERT must increment rules ($rules0 -> $rules1)", rules1 > rules0)

        db.customFolderDao().upsertFolder(CustomFolderEntity("fld_1", "Work", "work", 1000L, 1000L))
        val rules2 = dao.getGeneration(BackupWatermarkCategory.RULES) ?: 0L
        assertTrue("custom_folders INSERT must increment rules ($rules1 -> $rules2)", rules2 > rules1)

        db.openHelper.writableDatabase.execSQL(
            "UPDATE `custom_folders` SET `display_name` = 'Office' WHERE `folder_id` = 'fld_1'",
        )
        val rules3 = dao.getGeneration(BackupWatermarkCategory.RULES) ?: 0L
        assertTrue("custom_folders UPDATE must increment rules ($rules2 -> $rules3)", rules3 > rules2)

        db.openHelper.writableDatabase.execSQL("DELETE FROM `custom_folders` WHERE `folder_id` = 'fld_1'")
        val rules4 = dao.getGeneration(BackupWatermarkCategory.RULES) ?: 0L
        assertTrue("custom_folders DELETE must increment rules ($rules3 -> $rules4)", rules4 > rules3)
    }

    private suspend fun assertOtherCategoryTriggersFire(
        db: PrivateSmsDatabase,
        dao: BackupWatermarkGenerationDao,
    ) {
        assertIncrements(dao, BackupWatermarkCategory.APP_METADATA, "app_metadata INSERT") {
            db.appMetadataDao().upsert(AppMetadataEntity("k1", "v1", 1000L, 1000L))
        }
        assertIncrements(dao, BackupWatermarkCategory.APP_METADATA, "app_metadata UPDATE") {
            db.appMetadataDao().upsert(AppMetadataEntity("k1", "v2", 1000L, 1000L))
        }
        assertIncrements(dao, BackupWatermarkCategory.CONVERSATION_METADATA, "thread_triage_state INSERT") {
            db.threadTriageStateDao().upsert(ThreadTriageStateEntity("thread_1", isPinned = true, updatedAtMillis = 1000L))
        }
        assertIncrements(dao, BackupWatermarkCategory.REMINDERS, "reminders INSERT") {
            db.reminderScheduleDao().upsertReminder(
                ReminderEntity(
                    "rem_1",
                    null,
                    "BILL",
                    "Power",
                    eventEpochMillis = 2000L,
                    status = "ACTIVE",
                    createdAtEpochMillis = 1000L,
                    updatedAtEpochMillis = 1000L,
                ),
            )
        }
        assertIncrements(dao, BackupWatermarkCategory.VAULT_TRASH, "vaulted_thread_rule INSERT") {
            db.vaultTrashDao().upsertVaultedThread(VaultedThreadEntity(42L, "+155500042", 1000L))
        }
    }

    private suspend fun assertIncrements(
        dao: BackupWatermarkGenerationDao,
        category: String,
        label: String,
        mutation: suspend () -> Unit,
    ) {
        val before = dao.getGeneration(category) ?: 0L
        mutation()
        val after = dao.getGeneration(category) ?: 0L
        assertTrue("$label must increment $category ($before -> $after)", after > before)
    }

    private fun queryInstalledTriggerNames(db: SupportSQLiteDatabase): Set<String> {
        val names = mutableSetOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").use { cursor ->
            while (cursor.moveToNext()) {
                names += cursor.getString(0)
            }
        }
        return names
    }
}
