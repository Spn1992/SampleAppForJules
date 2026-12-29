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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class PassbookGoalLinksAndLiabilityAprMigration67To68Test {
    private val dbName = "passbook_goal_links_liability_apr_migration_67_68_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_67_68 creates goal links table, adds manual account APR columns, is idempotent, and preserves existing rows`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            val seedHelper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(67) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    db.execSQL(
                                        """
                                        CREATE TABLE IF NOT EXISTS `passbook_savings_goals` (
                                            `goal_id` TEXT NOT NULL,
                                            `name` TEXT NOT NULL,
                                            `target_amount_paise` INTEGER NOT NULL,
                                            `currency_code` TEXT NOT NULL DEFAULT 'INR',
                                            `target_date_epoch_millis` INTEGER,
                                            `note` TEXT,
                                            `is_archived` INTEGER NOT NULL DEFAULT 0,
                                            `created_at_epoch_millis` INTEGER NOT NULL,
                                            `updated_at_epoch_millis` INTEGER NOT NULL,
                                            PRIMARY KEY(`goal_id`)
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        CREATE TABLE IF NOT EXISTS `passbook_savings_goal_contributions` (
                                            `contribution_id` TEXT NOT NULL,
                                            `goal_id` TEXT NOT NULL,
                                            `amount_paise` INTEGER NOT NULL,
                                            `note` TEXT,
                                            `occurred_at_epoch_millis` INTEGER NOT NULL,
                                            `created_at_epoch_millis` INTEGER NOT NULL,
                                            `updated_at_epoch_millis` INTEGER NOT NULL,
                                            PRIMARY KEY(`contribution_id`),
                                            FOREIGN KEY(`goal_id`) REFERENCES `passbook_savings_goals`(`goal_id`)
                                                ON UPDATE NO ACTION ON DELETE CASCADE
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        CREATE TABLE IF NOT EXISTS `passbook_manual_accounts` (
                                            `account_id` TEXT NOT NULL,
                                            `name` TEXT NOT NULL,
                                            `side` TEXT NOT NULL,
                                            `category` TEXT NOT NULL,
                                            `current_balance_paise` INTEGER NOT NULL,
                                            `currency_code` TEXT NOT NULL DEFAULT 'INR',
                                            `note` TEXT,
                                            `is_hidden` INTEGER NOT NULL DEFAULT 0,
                                            `created_at_epoch_millis` INTEGER NOT NULL,
                                            `updated_at_epoch_millis` INTEGER NOT NULL,
                                            PRIMARY KEY(`account_id`)
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        "INSERT INTO `passbook_savings_goals` VALUES " +
                                            "('goal_1', 'Emergency Fund', 10000000, 'INR', NULL, 'Seeded', 0, 1000, 2000)",
                                    )
                                    db.execSQL(
                                        "INSERT INTO `passbook_savings_goal_contributions` VALUES " +
                                            "('contrib_1', 'goal_1', 2500000, 'Initial', 1500, 1500, 1500)",
                                    )
                                    db.execSQL(
                                        "INSERT INTO `passbook_manual_accounts` VALUES " +
                                            "('loan_1', 'Home Loan', 'LIABILITY', 'HOME_LOAN', 50000000, 'INR', 'HDFC', 0, 1000, 2000)",
                                    )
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
                DatabaseMigrations.MIGRATION_67_68.migrate(rawDb)
                DatabaseMigrations.MIGRATION_67_68.migrate(rawDb)

                // Existing savings goal and contribution preserved
                rawDb.query("SELECT `name`, `target_amount_paise` FROM `passbook_savings_goals` WHERE `goal_id` = 'goal_1'").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Emergency Fund", cursor.getString(0))
                    assertEquals(10_000_000L, cursor.getLong(1))
                }
                rawDb
                    .query(
                        "SELECT `amount_paise` FROM `passbook_savings_goal_contributions` " +
                            "WHERE `contribution_id` = 'contrib_1'",
                    ).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals(2_500_000L, cursor.getLong(0))
                    }

                // Existing manual account preserved with null apr_bps and minimum_monthly_payment_paise
                rawDb
                    .query(
                        "SELECT `name`, `current_balance_paise`, `apr_bps`, `minimum_monthly_payment_paise` " +
                            "FROM `passbook_manual_accounts` WHERE `account_id` = 'loan_1'",
                    ).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals("Home Loan", cursor.getString(0))
                        assertEquals(50_000_000L, cursor.getLong(1))
                        assertTrue(cursor.isNull(2))
                        assertTrue(cursor.isNull(3))
                    }

                // Verify goal link indices exist
                val indices = mutableSetOf<String>()
                rawDb.query("PRAGMA index_list(`passbook_savings_goal_links`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        indices += cursor.getString(nameIdx)
                    }
                }
                assertTrue("index_passbook_savings_goal_links_goal_id_link_type_target_id" in indices)
                assertTrue("index_passbook_savings_goal_links_link_type_target_id" in indices)
                assertTrue("index_passbook_savings_goal_links_updated_at_epoch_millis" in indices)
            } finally {
                rawDb.close()
                seedHelper.close()
            }

            // Verify Room v68 DAO CRUD + ON DELETE CASCADE
            val inMemoryDb =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val goalDao = inMemoryDb.passbookSavingsGoalDao()
                val goal =
                    PassbookSavingsGoalEntity(
                        goalId = "goal_cascade",
                        name = "Vacation",
                        targetAmountPaise = 20_000_000L,
                        currencyCode = "INR",
                        createdAtEpochMillis = 1000L,
                        updatedAtEpochMillis = 1000L,
                    )
                val link =
                    PassbookSavingsGoalLinkEntity(
                        linkId = "link_1",
                        goalId = "goal_cascade",
                        linkType = "SMS_ACCOUNT",
                        targetId = "acct_hdfc_1234",
                        allocationCapPaise = 5_000_000L,
                        allocationPercentBps = 5000,
                        createdAtEpochMillis = 1000L,
                        updatedAtEpochMillis = 1000L,
                    )
                goalDao.upsertGoalWithLinks(goal = goal, links = listOf(link))
                assertEquals(1, goalDao.observeAllLinks().first().size)
                assertEquals(5_000_000L, goalDao.getLinksByGoalIds(listOf("goal_cascade")).first().allocationCapPaise)

                // Deleting parent goal must cascade and delete child link rows
                goalDao.deleteGoalById("goal_cascade")
                assertTrue(goalDao.getAllLinksSnapshot().isEmpty())

                // Verify manual account APR & minimum payment persistence
                val netWorthDao = inMemoryDb.passbookNetWorthDao()
                netWorthDao.upsertManualAccount(
                    PassbookManualAccountEntity(
                        accountId = "loan_apr",
                        name = "Car Loan",
                        side = "LIABILITY",
                        category = "CAR_LOAN",
                        currentBalancePaise = 30_000_000L,
                        currencyCode = "INR",
                        aprBps = 925,
                        minimumMonthlyPaymentPaise = 850_000L,
                        createdAtEpochMillis = 1000L,
                        updatedAtEpochMillis = 1000L,
                    ),
                )
                netWorthDao.upsertManualAccount(
                    PassbookManualAccountEntity(
                        accountId = "fd_asset",
                        name = "SBI FD",
                        side = "ASSET",
                        category = "FIXED_DEPOSIT",
                        currentBalancePaise = 10_000_000L,
                        currencyCode = "INR",
                        aprBps = null,
                        minimumMonthlyPaymentPaise = null,
                        createdAtEpochMillis = 1000L,
                        updatedAtEpochMillis = 1000L,
                    ),
                )
                val rows = netWorthDao.getAllManualAccountsSnapshot().associateBy { it.accountId }
                assertEquals(925, rows["loan_apr"]?.aprBps)
                assertEquals(850_000L, rows["loan_apr"]?.minimumMonthlyPaymentPaise)
                assertNull(rows["fd_asset"]?.aprBps)
                assertNull(rows["fd_asset"]?.minimumMonthlyPaymentPaise)
            } finally {
                inMemoryDb.close()
            }
        }
}
