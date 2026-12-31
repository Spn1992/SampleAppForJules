package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BackupWatermarkCustomSmsParserRulesMigration72To73Test {
    private val dbName = "backup_watermark_custom_sms_rules_migration_72_73_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_72_73 installs custom_sms_parser_rules triggers, is idempotent, and tracks CRUD under finance`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)
            seedPreWaveN1236Version72Database(context, dbName)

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
                assertNotNull(
                    "Existing custom_sms_parser_rules row must survive MIGRATION_72_73",
                    migratedDb.customSmsParserRuleDao().getById(EXISTING_RULE_ID),
                )
                assertEquals(
                    "MIGRATION_72_73 must preserve existing finance generation counter",
                    PRE_MIGRATION_FINANCE_GEN,
                    migratedDb.backupWatermarkGenerationDao().getGeneration(BackupWatermarkCategory.FINANCE),
                )
                assertCustomSmsRuleTriggersInstalled(sqliteDb)
                assertMigration72To73IsIdempotent(migratedDb)
                assertCustomSmsRuleMutationsIncrementOnlyFinance(migratedDb)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `custom_sms_parser_rules triggers self-heal after clearAllTables`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                db.clearAllTables()
                assertTrue(db.backupWatermarkGenerationDao().getAllGenerations().isEmpty())

                db.customSmsParserRuleDao().upsert(sampleRule("rule_self_heal", 1_750_000_000_000L))
                assertEquals(
                    1L,
                    db.backupWatermarkGenerationDao().getGeneration(BackupWatermarkCategory.FINANCE),
                )
            } finally {
                db.close()
            }
        }

    private suspend fun assertMigration72To73IsIdempotent(migratedDb: PrivateSmsDatabase) {
        val dao = migratedDb.backupWatermarkGenerationDao()
        val financeBefore = dao.getGeneration(BackupWatermarkCategory.FINANCE)
        DatabaseMigrations.MIGRATION_72_73.migrate(migratedDb.openHelper.writableDatabase)
        assertEquals(
            "Re-running MIGRATION_72_73 must preserve finance generation counter",
            financeBefore,
            dao.getGeneration(BackupWatermarkCategory.FINANCE),
        )
        assertCustomSmsRuleTriggersInstalled(migratedDb.openHelper.readableDatabase)
    }

    private suspend fun assertCustomSmsRuleMutationsIncrementOnlyFinance(db: PrivateSmsDatabase) {
        val genDao = db.backupWatermarkGenerationDao()
        val ruleDao = db.customSmsParserRuleDao()
        val rulesGenBefore = genDao.getGeneration(BackupWatermarkCategory.RULES) ?: 0L

        val gen0 = genDao.getGeneration(BackupWatermarkCategory.FINANCE) ?: 0L
        ruleDao.upsert(sampleRule("rule_new_1", 1_750_000_001_000L))
        val gen1 = genDao.getGeneration(BackupWatermarkCategory.FINANCE) ?: 0L
        assertTrue("INSERT on custom_sms_parser_rules must increment finance ($gen0 -> $gen1)", gen1 > gen0)

        ruleDao.setEnabled("rule_new_1", enabled = false, updatedAtEpochMillis = 1_750_000_002_000L)
        val gen2 = genDao.getGeneration(BackupWatermarkCategory.FINANCE) ?: 0L
        assertTrue("UPDATE on custom_sms_parser_rules must increment finance ($gen1 -> $gen2)", gen2 > gen1)

        ruleDao.deleteById("rule_new_1")
        val gen3 = genDao.getGeneration(BackupWatermarkCategory.FINANCE) ?: 0L
        assertTrue("DELETE on custom_sms_parser_rules must increment finance ($gen2 -> $gen3)", gen3 > gen2)

        assertEquals(
            "custom_sms_parser_rules mutations must not increment rules category",
            rulesGenBefore,
            genDao.getGeneration(BackupWatermarkCategory.RULES) ?: 0L,
        )
    }
}

private const val EXISTING_RULE_ID = "rule_v72_existing"
private const val PRE_MIGRATION_FINANCE_GEN = 5L
private const val CUSTOM_RULES_TABLE = "custom_sms_parser_rules"

private fun assertCustomSmsRuleTriggersInstalled(db: SupportSQLiteDatabase) {
    val installed = queryInstalledTriggers(db)
    val expectedForTable =
        listOf("ins", "upd", "del").map { eventCode ->
            BackupWatermarkTriggerSchema.triggerName(eventCode, CUSTOM_RULES_TABLE)
        }
    for (trgName in expectedForTable) {
        assertTrue("Expected trigger $trgName to be installed", trgName in installed)
    }
    val missing = BackupWatermarkTriggerSchema.expectedTriggerNames() - installed
    assertTrue("Missing SQLite triggers: $missing", missing.isEmpty())
}

private fun queryInstalledTriggers(db: SupportSQLiteDatabase): Set<String> =
    buildSet {
        db.query("SELECT name FROM sqlite_master WHERE type = 'trigger'").use { cursor ->
            while (cursor.moveToNext()) {
                add(cursor.getString(0))
            }
        }
    }

private fun sampleRule(
    ruleId: String,
    timestampMs: Long,
): CustomSmsParserRuleEntity =
    CustomSmsParserRuleEntity(
        ruleId = ruleId,
        senderPattern = "COOPBK*",
        senderMatchMode = "WILDCARD_GLOB",
        debitKeywordsJson = "[\"debited\"]",
        creditKeywordsJson = "[\"credited\"]",
        customCurrencyTokensJson = "[\"INR\"]",
        amountTokenIndex = null,
        accountKind = "BANK_ACCOUNT",
        enabled = true,
        createdAtEpochMillis = timestampMs,
        updatedAtEpochMillis = timestampMs,
    )

private fun seedPreWaveN1236Version72Database(
    context: Context,
    dbName: String,
) {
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
    }

    val pre73Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 72 }
    val config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(72) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) {
                        var current = oldVersion
                        while (current < newVersion) {
                            val next =
                                pre73Migrations.first { it.startVersion == current }
                            next.migrate(db)
                            current = next.endVersion
                        }
                    }
                },
            ).build()

    FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
        val db = helper.writableDatabase
        // Simulate a pre-Wave-N1236 v72 database where custom_sms_parser_rules triggers did not exist yet.
        for (eventCode in listOf("ins", "upd", "del")) {
            val trgName = BackupWatermarkTriggerSchema.triggerName(eventCode, CUSTOM_RULES_TABLE)
            db.execSQL("DROP TRIGGER IF EXISTS `$trgName`")
        }
        db.execSQL(
            """
            INSERT INTO `custom_sms_parser_rules` (
                `rule_id`, `sender_pattern`, `sender_match_mode`,
                `debit_keywords_json`, `credit_keywords_json`, `custom_currency_tokens_json`,
                `amount_token_index`, `account_kind`, `enabled`,
                `created_at_epoch_millis`, `updated_at_epoch_millis`
            ) VALUES (
                '$EXISTING_RULE_ID', 'LOCALBK*', 'WILDCARD_GLOB',
                '["debited"]', '["credited"]', '["INR"]',
                NULL, 'BANK_ACCOUNT', 1,
                1749000000000, 1749000000000
            )
            """.trimIndent(),
        )
        db.execSQL(
            "UPDATE `backup_watermark_generations` SET `generation` = $PRE_MIGRATION_FINANCE_GEN " +
                "WHERE `category` = '${BackupWatermarkCategory.FINANCE}'",
        )
    }
}
