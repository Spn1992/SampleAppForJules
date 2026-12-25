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
class WaveN597BudgetAlertDismissalMigration47To48Test {
    private val dbName = "wave_n597_migration_47_48_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_47_48 adds nullable dismissed_year_month without data loss and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion47Database(context)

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

                val recurringRow = snapshot.firstOrNull { it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH }
                assertNotNull(recurringRow)
                assertEquals(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, recurringRow?.scopeKey)
                assertEquals(200_000L, recurringRow?.limitPaise)
                assertEquals("WARNING_80", recurringRow?.dismissedAlertLevel)
                assertNull(recurringRow?.dismissedYearMonth)

                val overrideRow = snapshot.firstOrNull { it.yearMonth == "2026-11" }
                assertNotNull(overrideRow)
                assertEquals(150_000L, overrideRow?.limitPaise)
                assertEquals("EXCEEDED_100", overrideRow?.dismissedAlertLevel)
                assertNull(overrideRow?.dismissedYearMonth)

                // Verify idempotency: re-running MIGRATION_47_48 must succeed cleanly
                DatabaseMigrations.MIGRATION_47_48.migrate(migratedDb.openHelper.writableDatabase)

                // Verify updateDismissedAlertLevel persists dismissed_year_month
                dao.updateDismissedAlertLevel(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    dismissedAlertLevel = "EXCEEDED_100",
                    updatedAtEpochMillis = 1_796_200_000_000L,
                    dismissedYearMonth = "2026-12",
                )
                val updated =
                    dao.getAllSnapshot().first {
                        it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL &&
                            it.yearMonth == PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH
                    }
                assertEquals("EXCEEDED_100", updated.dismissedAlertLevel)
                assertEquals("2026-12", updated.dismissedYearMonth)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion47Database(context: Context) {
        val pre48Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 47 }
        val v47Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(47) {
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
                            pre48Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `passbook_monthly_budgets` (
                                    `scope_key`, `year_month`, `limit_paise`,
                                    `dismissed_alert_level`, `updated_at_epoch_millis`
                                ) VALUES
                                    ('OVERALL', '', 200000, 'WARNING_80', 1796000000000),
                                    ('OVERALL', '2026-11', 150000, 'EXCEEDED_100', 1796000000000)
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
        FrameworkSQLiteOpenHelperFactory().create(v47Config).use { helper ->
            helper.writableDatabase
        }
    }
}
