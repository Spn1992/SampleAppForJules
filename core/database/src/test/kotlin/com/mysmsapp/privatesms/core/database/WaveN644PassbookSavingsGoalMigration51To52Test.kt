package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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
class WaveN644PassbookSavingsGoalMigration51To52Test {
    private val dbName = "wave_n644_migration_51_52_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_51_52 creates savings goal tables and indices, preserves v51 data, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion51Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Existing v51 tables and rows are preserved
                val reports = migratedDb.trai1909ReportDao().getAll()
                assertEquals(listOf("rep-v51-1"), reports.map { it.reportId })

                // New tables are usable immediately
                val dao = migratedDb.passbookSavingsGoalDao()
                val goal =
                    PassbookSavingsGoalEntity(
                        goalId = "goal-emergency",
                        name = "Emergency Fund",
                        targetAmountPaise = 10_000_000L,
                        currencyCode = "INR",
                        targetDateEpochMillis = 1_820_000_000_000L,
                        note = "6 months runway",
                        isArchived = false,
                        createdAtEpochMillis = 1_796_000_000_000L,
                        updatedAtEpochMillis = 1_796_000_000_000L,
                    )
                val contribution =
                    PassbookSavingsGoalContributionEntity(
                        contributionId = "contrib-1",
                        goalId = "goal-emergency",
                        amountPaise = 2_500_000L,
                        note = "Initial deposit",
                        occurredAtEpochMillis = 1_796_100_000_000L,
                        createdAtEpochMillis = 1_796_100_000_000L,
                        updatedAtEpochMillis = 1_796_100_000_000L,
                    )
                dao.upsertGoal(goal)
                dao.upsertContribution(contribution)

                assertEquals(listOf("goal-emergency"), dao.getAllGoalsSnapshot().map { it.goalId })
                assertEquals(listOf("contrib-1"), dao.getAllContributionsSnapshot().map { it.contributionId })

                // Re-running MIGRATION_51_52 must be idempotent and preserve rows
                DatabaseMigrations.MIGRATION_51_52.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(listOf("goal-emergency"), dao.getAllGoalsSnapshot().map { it.goalId })
                assertEquals(listOf("contrib-1"), dao.getAllContributionsSnapshot().map { it.contributionId })

                // Verify all expected indices exist
                val goalIndices = readIndexNames(migratedDb, "passbook_savings_goals")
                assertTrue("index_passbook_savings_goals_is_archived_updated_at_epoch_millis" in goalIndices)
                assertTrue("index_passbook_savings_goals_target_date_epoch_millis" in goalIndices)

                val contribIndices = readIndexNames(migratedDb, "passbook_savings_goal_contributions")
                assertTrue("index_passbook_savings_goal_contributions_goal_id_occurred_at_epoch_millis" in contribIndices)
                assertTrue("index_passbook_savings_goal_contributions_updated_at_epoch_millis" in contribIndices)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `deleting a savings goal cascades cleanly to its contributions without leaving orphaned rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookSavingsGoalDao()
                val goal1 =
                    PassbookSavingsGoalEntity(
                        goalId = "goal-1",
                        name = "Trip",
                        targetAmountPaise = 5_000_000L,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    )
                val goal2 =
                    PassbookSavingsGoalEntity(
                        goalId = "goal-2",
                        name = "Laptop",
                        targetAmountPaise = 8_000_000L,
                        createdAtEpochMillis = 2_000L,
                        updatedAtEpochMillis = 2_000L,
                    )
                dao.upsertGoals(listOf(goal1, goal2))
                dao.upsertContributions(
                    listOf(
                        PassbookSavingsGoalContributionEntity(
                            contributionId = "c-1a",
                            goalId = "goal-1",
                            amountPaise = 1_000_000L,
                            occurredAtEpochMillis = 1_100L,
                            createdAtEpochMillis = 1_100L,
                            updatedAtEpochMillis = 1_100L,
                        ),
                        PassbookSavingsGoalContributionEntity(
                            contributionId = "c-1b",
                            goalId = "goal-1",
                            amountPaise = -200_000L,
                            occurredAtEpochMillis = 1_200L,
                            createdAtEpochMillis = 1_200L,
                            updatedAtEpochMillis = 1_200L,
                        ),
                        PassbookSavingsGoalContributionEntity(
                            contributionId = "c-2a",
                            goalId = "goal-2",
                            amountPaise = 500_000L,
                            occurredAtEpochMillis = 2_100L,
                            createdAtEpochMillis = 2_100L,
                            updatedAtEpochMillis = 2_100L,
                        ),
                    ),
                )

                assertEquals(3, dao.observeAllContributions().first().size)

                dao.deleteGoalById("goal-1")

                assertEquals(listOf("goal-2"), dao.getAllGoalsSnapshot().map { it.goalId })
                assertEquals(emptyList<String>(), dao.getContributionsForGoal("goal-1").map { it.contributionId })
                assertEquals(listOf("c-2a"), dao.getAllContributionsSnapshot().map { it.contributionId })
            } finally {
                db.close()
            }
        }

    private fun readIndexNames(
        db: PrivateSmsDatabase,
        tableName: String,
    ): Set<String> {
        val indexNames = mutableSetOf<String>()
        db.openHelper.readableDatabase
            .query("PRAGMA index_list(`$tableName`)")
            .use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0) indexNames += cursor.getString(nameIdx)
                }
            }
        return indexNames
    }

    private fun seedVersion51Database(context: Context) {
        val pre52Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 51 }
        val v51Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(51) {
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
                            pre52Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `trai_1909_reports` (
                                    `report_id`, `sender_address`, `normalized_sender`,
                                    `complaint_excerpt`, `dispatched_payload`, `status`,
                                    `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'rep-v51-1', 'VM-SPAMCO-P', 'VM-SPAMCO-P',
                                    'Loan offer', 'Loan offer, VM-SPAMCO-P', 'QUEUED',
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
        FrameworkSQLiteOpenHelperFactory().create(v51Config).use { helper ->
            helper.writableDatabase
        }
    }
}
