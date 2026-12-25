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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN648BudgetRolloverMigration53To54Test {
    private val dbName = "wave_n648_migration_53_54_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Suppress("LongMethod")
    @Test
    fun `MIGRATION_53_54 adds rollover columns with NONE default, preserves v53 rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion53Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.passbookMonthlyBudgetDao()
                val snapshot = dao.getAllSnapshot()
                assertEquals(2, snapshot.size)

                val recurringRow =
                    snapshot.firstOrNull {
                        it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL &&
                            it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                    }
                assertNotNull(recurringRow)
                assertEquals(250_000L, recurringRow?.limitPaise)
                assertEquals("WARNING_80", recurringRow?.dismissedAlertLevel)
                assertEquals("2026-11", recurringRow?.dismissedYearMonth)
                assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE, recurringRow?.rolloverPolicy)
                assertNull(recurringRow?.rolloverStartYearMonth)

                val categoryOverrideRow =
                    snapshot.firstOrNull {
                        it.scopeKey == PassbookMonthlyBudgetEntity.categoryScopeKey("TRAVEL") &&
                            it.yearMonth == "2026-12"
                    }
                assertNotNull(categoryOverrideRow)
                assertEquals(120_000L, categoryOverrideRow?.limitPaise)
                assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_NONE, categoryOverrideRow?.rolloverPolicy)
                assertNull(categoryOverrideRow?.rolloverStartYearMonth)

                // Re-running MIGRATION_53_54 must be idempotent
                DatabaseMigrations.MIGRATION_53_54.migrate(migratedDb.openHelper.writableDatabase)

                // Upserting new rollover settings persists cleanly
                dao.upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey("TRAVEL"),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = 1_796_200_000_000L,
                        dismissedYearMonth = null,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY,
                        rolloverStartYearMonth = "2026-10",
                    ),
                )
                dao.upsert(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey("SHOPPING"),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 80_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = 1_796_200_000_000L,
                        dismissedYearMonth = null,
                        rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT,
                        rolloverStartYearMonth = "2026-09",
                    ),
                )

                val bounded = dao.getForYearMonthsAndRecurring(listOf("2026-10", "2026-11", "2026-12"))
                val travelRecurring =
                    bounded.first {
                        it.scopeKey == PassbookMonthlyBudgetEntity.categoryScopeKey("TRAVEL") &&
                            it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                    }
                assertEquals(PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY, travelRecurring.rolloverPolicy)
                assertEquals("2026-10", travelRecurring.rolloverStartYearMonth)

                val shoppingRecurring =
                    bounded.first {
                        it.scopeKey == PassbookMonthlyBudgetEntity.categoryScopeKey("SHOPPING") &&
                            it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                    }
                assertEquals(
                    PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_AND_DEFICIT,
                    shoppingRecurring.rolloverPolicy,
                )
                assertEquals("2026-09", shoppingRecurring.rolloverStartYearMonth)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion53Database(context: Context) {
        val pre54Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 53 }
        val v53Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(53) {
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
                            pre54Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_monthly_budgets` (
                                    `scope_key`, `year_month`, `limit_paise`,
                                    `dismissed_alert_level`, `updated_at_epoch_millis`,
                                    `dismissed_year_month`
                                ) VALUES
                                    ('OVERALL', '', 250000, 'WARNING_80', 1796000000000, '2026-11'),
                                    ('CATEGORY:TRAVEL', '2026-12', 120000, NULL, 1796000000000, NULL)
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
        FrameworkSQLiteOpenHelperFactory().create(v53Config).use { helper ->
            helper.writableDatabase
        }
    }
}
