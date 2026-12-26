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
class WaveN712PassbookNetWorthMigration56To57Test {
    private val dbName = "wave_n712_migration_56_57_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_56_57 creates net worth tables and indices, preserves v56 data, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion56Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Existing v56 rows remain intact
                val pref = migratedDb.conversationNotificationPreferenceDao().getByThreadKey("thread:v56")
                assertEquals("SHORT", pref?.vibrationPattern)

                val dao = migratedDb.passbookNetWorthDao()
                val manualAccount =
                    PassbookManualAccountEntity(
                        accountId = "manual-fd-1",
                        name = "SBI Tax Saver FD",
                        side = "ASSET",
                        category = "FIXED_DEPOSIT",
                        currentBalancePaise = 15_000_000L,
                        currencyCode = "INR",
                        note = "Matures 2029",
                        isHidden = false,
                        createdAtEpochMillis = 1_796_000_000_000L,
                        updatedAtEpochMillis = 1_796_000_000_000L,
                    )
                val snapshot =
                    PassbookNetWorthSnapshotEntity(
                        snapshotId = "nw_snapshot_2026-12",
                        monthKey = "2026-12",
                        liquidAssetsPaise = 5_000_000L,
                        manualAssetsPaise = 15_000_000L,
                        cardDuesPaise = 1_000_000L,
                        manualLiabilitiesPaise = 0L,
                        netWorthPaise = 19_000_000L,
                        capturedAtEpochMillis = 1_796_000_000_000L,
                    )
                dao.upsertManualAccount(manualAccount)
                dao.upsertSnapshot(snapshot)

                assertEquals(listOf("manual-fd-1"), dao.getAllManualAccountsSnapshot().map { it.accountId })
                assertEquals(listOf("2026-12"), dao.getAllSnapshotsSnapshot().map { it.monthKey })

                // Re-running MIGRATION_56_57 must be idempotent and preserve rows
                DatabaseMigrations.MIGRATION_56_57.migrate(migratedDb.openHelper.writableDatabase)
                assertEquals(listOf("manual-fd-1"), dao.observeAllManualAccounts().first().map { it.accountId })
                assertEquals(listOf("2026-12"), dao.observeAllSnapshots().first().map { it.monthKey })

                val accountIndices = readIndexNames(migratedDb, "passbook_manual_accounts")
                assertTrue("index_passbook_manual_accounts_is_hidden_side_updated_at_epoch_millis" in accountIndices)
                assertTrue("index_passbook_manual_accounts_updated_at_epoch_millis" in accountIndices)

                val snapshotIndices = readIndexNames(migratedDb, "passbook_net_worth_snapshots")
                assertTrue("index_passbook_net_worth_snapshots_month_key" in snapshotIndices)
                assertTrue("index_passbook_net_worth_snapshots_captured_at_epoch_millis" in snapshotIndices)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `clearAllTables wipes both passbook_manual_accounts and passbook_net_worth_snapshots cleanly`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookNetWorthDao()
                dao.upsertManualAccount(
                    PassbookManualAccountEntity(
                        accountId = "manual-loan-1",
                        name = "HDFC Home Loan",
                        side = "LIABILITY",
                        category = "HOME_LOAN",
                        currentBalancePaise = 450_000_000L,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    ),
                )
                dao.upsertSnapshot(
                    PassbookNetWorthSnapshotEntity(
                        snapshotId = "nw_snapshot_2026-11",
                        monthKey = "2026-11",
                        liquidAssetsPaise = 20_000_000L,
                        manualAssetsPaise = 0L,
                        cardDuesPaise = 500_000L,
                        manualLiabilitiesPaise = 450_000_000L,
                        netWorthPaise = -430_500_000L,
                        capturedAtEpochMillis = 1_000L,
                    ),
                )
                assertEquals(1, dao.getAllManualAccountsSnapshot().size)
                assertEquals(1, dao.getAllSnapshotsSnapshot().size)

                db.clearAllTables()

                assertTrue(dao.getAllManualAccountsSnapshot().isEmpty())
                assertTrue(dao.getAllSnapshotsSnapshot().isEmpty())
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

    private fun seedVersion56Database(context: Context) {
        val pre57Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 56 }
        val v56Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(56) {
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
                            pre57Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `conversation_notification_preferences` (
                                    `thread_key`, `alert_level`, `is_muted`, `sound_uri`,
                                    `vibration_enabled`, `bypass_dnd`, `custom_channel_id`,
                                    `updated_at_epoch_millis`, `muted_until_epoch_millis`, `vibration_pattern`
                                ) VALUES (
                                    'thread:v56', 'DEFAULT', 0, NULL,
                                    NULL, 0, NULL,
                                    1796000000000, NULL, 'SHORT'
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
        FrameworkSQLiteOpenHelperFactory().create(v56Config).use { helper ->
            helper.writableDatabase
        }
    }
}
