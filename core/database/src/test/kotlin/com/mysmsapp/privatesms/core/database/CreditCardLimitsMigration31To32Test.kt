package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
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
class CreditCardLimitsMigration31To32Test {
    private val dbName = "credit_card_migration_31_32_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_31_32 backfills cycleTotalSpendPaise, is idempotent, and round-trips CREDIT_CARD config`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion31Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val dao = migratedDb.passbookDao()
                val legacyAccounts = dao.getAccountsSnapshot()
                val legacyRuPay = legacyAccounts.firstOrNull { it.accountId == "rupay_sbi_9012" }
                assertNotNull(legacyRuPay)
                assertEquals(420_000L, legacyRuPay!!.cycleUpiSpendPaise)
                assertEquals(420_000L, legacyRuPay.cycleTotalSpendPaise)
                assertNull(legacyRuPay.totalCreditLimitPaise)
                assertNull(legacyRuPay.billingCycleDay)

                // Verify idempotency: running MIGRATION_31_32 a second time must not fail
                DatabaseMigrations.MIGRATION_31_32.migrate(migratedDb.openHelper.writableDatabase)

                val now = 1_800_000_000_000L
                val standardCard =
                    FinancialAccountEntity(
                        accountId = "credit_card_hdfc_credit_card_4821",
                        institution = "HDFC Credit Card",
                        displayName = "HDFC Credit Card ··4821",
                        accountKind = AccountKind.CREDIT_CARD,
                        last4 = "4821",
                        reportedBalancePaise = null,
                        availableCreditLimitPaise = 12_500_000L,
                        totalCreditLimitPaise = 15_000_000L,
                        cycleUpiSpendPaise = 0L,
                        cycleTotalSpendPaise = 2_500_000L,
                        billingCycleDay = 15,
                        lastSmsTimestampMillis = now,
                        lastSmsId = "sms_cc_4821",
                        createdAt = now,
                        updatedAt = now,
                    )
                dao.upsertAccounts(listOf(standardCard))

                val loaded = dao.getAccountsSnapshot().first { it.accountId == standardCard.accountId }
                assertEquals(AccountKind.CREDIT_CARD, loaded.accountKind)
                assertEquals(15_000_000L, loaded.totalCreditLimitPaise)
                assertEquals(2_500_000L, loaded.cycleTotalSpendPaise)
                assertEquals(15, loaded.billingCycleDay)

                // Verify explicit DAO update and clearing
                dao.updateAccountCreditCardConfig(
                    accountId = standardCard.accountId,
                    totalCreditLimitPaise = 20_000_000L,
                    billingCycleDay = 22,
                    updatedAt = now + 1000L,
                )
                val updated = dao.getAccountsSnapshot().first { it.accountId == standardCard.accountId }
                assertEquals(20_000_000L, updated.totalCreditLimitPaise)
                assertEquals(22, updated.billingCycleDay)

                dao.updateAccountCreditCardConfig(
                    accountId = standardCard.accountId,
                    totalCreditLimitPaise = null,
                    billingCycleDay = null,
                    updatedAt = now + 2000L,
                )
                val cleared = dao.getAccountsSnapshot().first { it.accountId == standardCard.accountId }
                assertNull(cleared.totalCreditLimitPaise)
                assertNull(cleared.billingCycleDay)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion31Database(context: Context) {
        val pre32Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 31 }
        val v31Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(31) {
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
                                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
                            )
                            pre32Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `financial_accounts` (
                                    `accountId`, `institution`, `displayName`, `accountKind`, `last4`,
                                    `reportedBalancePaise`, `availableCreditLimitPaise`, `cycleUpiSpendPaise`,
                                    `lastSmsTimestampMillis`, `lastSmsId`, `createdAt`, `updatedAt`
                                ) VALUES (
                                    'rupay_sbi_9012', 'SBI RuPay Card', 'SBI RuPay Card ··9012', 'RUPAY_CREDIT_CARD', '9012',
                                    NULL, 9600000, 420000, 1799000000000, 'sms_legacy_9012', 1799000000000, 1799000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v31Config).use { helper ->
            helper.writableDatabase.version
        }
    }
}
