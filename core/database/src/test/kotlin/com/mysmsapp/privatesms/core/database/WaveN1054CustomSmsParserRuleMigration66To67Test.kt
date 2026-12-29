package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.flow.first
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
@Suppress("LongMethod")
class WaveN1054CustomSmsParserRuleMigration66To67Test {
    private val dbName = "wave_n1054_migration_66_67_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_66_67 creates custom_sms_parser_rules table and indices, is idempotent, and supports repository CRUD`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            // Seed a minimal v66 database using a fresh Room v67 schema then downgrading metadata to v66
            val seedHelper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(66) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    db.execSQL("CREATE TABLE IF NOT EXISTS `_sentinel_v66` (`id` INTEGER PRIMARY KEY)")
                                    db.execSQL("INSERT INTO `_sentinel_v66` (`id`) VALUES (1)")
                                }

                                override fun onUpgrade(
                                    db: SupportSQLiteDatabase,
                                    oldVersion: Int,
                                    newVersion: Int,
                                ) = Unit
                            },
                        ).build(),
                )
            val rawDb = seedHelper.writableDatabase
            try {
                // Execute MIGRATION_66_67 directly on the v66 database
                DatabaseMigrations.MIGRATION_66_67.migrate(rawDb)

                // Re-running MIGRATION_66_67 must be idempotent
                DatabaseMigrations.MIGRATION_66_67.migrate(rawDb)

                // Verify sentinel row preserved and custom_sms_parser_rules table + indices exist
                rawDb.query("SELECT COUNT(*) FROM `_sentinel_v66`").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(1, cursor.getInt(0))
                }

                val indices = mutableSetOf<String>()
                rawDb.query("PRAGMA index_list(`custom_sms_parser_rules`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        indices += cursor.getString(nameIdx)
                    }
                }
                assertTrue(
                    "Expected enabled/updated_at index in $indices",
                    "index_custom_sms_parser_rules_enabled_updated_at_epoch_millis" in indices,
                )
                assertTrue(
                    "Expected sender_match_mode/sender_pattern index in $indices",
                    "index_custom_sms_parser_rules_sender_match_mode_sender_pattern" in indices,
                )
            } finally {
                rawDb.close()
                seedHelper.close()
            }

            // Verify full Room v67 DAO & CustomSmsParserRuleRepository CRUD + engine sync
            val inMemoryDb =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val engine = PassbookLedgerEngine()
                val repository =
                    CustomSmsParserRuleRepository(
                        dao = inMemoryDb.customSmsParserRuleDao(),
                        ledgerEngine = engine,
                        scopedInboxRepository = null,
                    )

                val rule =
                    CustomSmsParserRule(
                        ruleId = "rule-n1054-1",
                        senderPattern = "AX-KARNCO-S",
                        senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                        debitKeywords = listOf("settled", "deducted"),
                        creditKeywords = listOf("refunded"),
                        customCurrencyTokens = listOf("PTS"),
                        amountTokenIndex = 0,
                        accountKind = AccountKind.BANK_ACCOUNT,
                        enabled = true,
                        createdAtEpochMillis = 1_700_000_000_000L,
                        updatedAtEpochMillis = 1_700_000_000_000L,
                    )

                val saveResult = repository.saveRule(rule, triggerBackfill = false)
                assertTrue(saveResult is CustomSmsParserRuleSaveResult.Saved)
                assertTrue(engine.hasActiveCustomSmsRules())
                assertTrue(engine.matchesAnyCustomSmsRuleSender("AX-KARNCO-S"))

                val observed = repository.observeAllRules().first()
                assertEquals(1, observed.size)
                assertEquals("rule-n1054-1", observed.first().ruleId)
                assertEquals(listOf("settled", "deducted"), observed.first().debitKeywords)
                assertEquals(listOf("PTS"), observed.first().customCurrencyTokens)

                repository.setRuleEnabled("rule-n1054-1", enabled = false, triggerBackfill = false)
                assertFalse(engine.hasActiveCustomSmsRules())
                assertFalse(repository.getAllRulesSnapshot().first().enabled)

                repository.deleteRule("rule-n1054-1", triggerBackfill = false)
                assertTrue(repository.getAllRulesSnapshot().isEmpty())
            } finally {
                inMemoryDb.close()
            }
        }
}
