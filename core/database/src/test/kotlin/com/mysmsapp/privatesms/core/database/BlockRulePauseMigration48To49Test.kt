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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BlockRulePauseMigration48To49Test {
    private val dbName = "block_rule_pause_migration_48_49_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_48_49 adds is_enabled defaulting to 1 without data loss and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion48Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.blockRuleDao()
                val rule = dao.getRuleById("rule-v48-sender")
                assertNotNull(rule)
                assertEquals("SENDER", rule?.ruleType)
                assertEquals("+18005550199", rule?.pattern)
                assertTrue(rule?.isEnabled == true)

                // Verify idempotency: re-running MIGRATION_48_49 must succeed cleanly
                DatabaseMigrations.MIGRATION_48_49.migrate(migratedDb.openHelper.writableDatabase)

                // Verify updateRuleEnabled toggles is_enabled in place
                val updatedRows =
                    dao.updateRuleEnabled(
                        ruleId = "rule-v48-sender",
                        isEnabled = false,
                        updatedAtEpochMillis = 1_796_300_000_000L,
                    )
                assertEquals(1, updatedRows)
                val pausedRule = dao.getRuleById("rule-v48-sender")
                assertNotNull(pausedRule)
                assertFalse(pausedRule!!.isEnabled)
                assertEquals(1_796_300_000_000L, pausedRule.updatedAtEpochMillis)

                // Verify updateRulePattern preserves is_enabled and created_at_epoch_millis
                val patternRows =
                    dao.updateRulePattern(
                        ruleId = "rule-v48-sender",
                        ruleType = "KEYWORD",
                        pattern = "free loan",
                        normalizedPattern = "free loan",
                        updatedAtEpochMillis = 1_796_400_000_000L,
                    )
                assertEquals(1, patternRows)
                val editedRule = dao.getRuleById("rule-v48-sender")
                assertNotNull(editedRule)
                assertEquals("KEYWORD", editedRule!!.ruleType)
                assertEquals("free loan", editedRule.pattern)
                assertFalse(editedRule.isEnabled)
                assertEquals(1_796_000_000_000L, editedRule.createdAtEpochMillis)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `BlockRuleMatcher compileRules skips paused rules and matches enabled rules identically`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.blockRuleDao()
                val matcher = BlockRuleMatcher(dao)
                val activeRule =
                    BlockRuleEntity(
                        ruleId = "rule-active",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+18005550111",
                        normalizedPattern = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, "+18005550111"),
                        createdAtEpochMillis = 1_796_000_000_000L,
                        updatedAtEpochMillis = 1_796_000_000_000L,
                        isEnabled = true,
                    )
                val pausedRule =
                    BlockRuleEntity(
                        ruleId = "rule-paused",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "urgent lottery",
                        normalizedPattern = BlockRuleMatcher.normalizePattern(BlockRuleType.KEYWORD, "urgent lottery"),
                        createdAtEpochMillis = 1_796_000_000_100L,
                        updatedAtEpochMillis = 1_796_000_000_100L,
                        isEnabled = false,
                    )
                val rules = listOf(activeRule, pausedRule)

                // Active rule matches; paused rule does not match
                assertEquals(
                    "rule-active",
                    matcher.findMatchingRule(rules, "+18005550111", "Hello", isSavedContact = false)?.ruleId,
                )
                assertNull(
                    matcher.findMatchingRule(rules, "+18005550222", "You won an urgent lottery prize", isSavedContact = false),
                )

                // Resuming the paused rule updates compiled cache immediately
                val resumedRules = listOf(activeRule, pausedRule.copy(isEnabled = true))
                assertEquals(
                    "rule-paused",
                    matcher
                        .findMatchingRule(
                            resumedRules,
                            "+18005550222",
                            "You won an urgent lottery prize",
                            isSavedContact = false,
                        )?.ruleId,
                )
            } finally {
                db.close()
            }
        }

    private fun seedVersion48Database(context: Context) {
        val pre49Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 48 }
        val v48Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(48) {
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
                            pre49Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `block_rules` (
                                    `rule_id`, `rule_type`, `pattern`, `normalized_pattern`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'rule-v48-sender', 'SENDER', '+18005550199', '+18005550199',
                                    1796000000000, 1796000000000
                                )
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
        FrameworkSQLiteOpenHelperFactory().create(v48Config).use { helper ->
            helper.writableDatabase
        }
    }
}
