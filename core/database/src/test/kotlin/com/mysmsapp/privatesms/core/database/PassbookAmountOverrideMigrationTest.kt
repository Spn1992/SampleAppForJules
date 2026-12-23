package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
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
class PassbookAmountOverrideMigrationTest {
    private val dbName = "passbook_amount_override_migration_40_41_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun migration40To41_addsNullableColumnsWithoutDataLossAndRoundTripsOverrides() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion40Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val passbookDao = migratedDb.passbookDao()
                val legacyTxn = passbookDao.getTransactionsSnapshot().firstOrNull { it.id == "txn-v40-legacy" }
                assertNotNull(legacyTxn)
                assertEquals(64_500L, legacyTxn?.amountPaise)
                assertNull(legacyTxn?.parsedAmountPaise)

                val legacyOverride = passbookDao.getOverridesSnapshot().firstOrNull { it.transactionId == "txn-v40-legacy" }
                assertNotNull(legacyOverride)
                assertEquals("Swiggy", legacyOverride?.overriddenMerchantName)
                assertNull(legacyOverride?.overriddenAmountPaise)

                // Verify idempotency: running MIGRATION_40_41 again must not fail
                DatabaseMigrations.MIGRATION_40_41.migrate(migratedDb.openHelper.writableDatabase)

                val updatedOverride =
                    UserTransactionOverrideEntity(
                        transactionId = "txn-v40-legacy",
                        overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                        overriddenMerchantName = "Swiggy Instamart",
                        overriddenAmountPaise = 49_500L,
                        updatedAtEpochMillis = 1_765_200_000_000L,
                    )
                passbookDao.upsertUserOverride(updatedOverride)

                val storedOverride = passbookDao.getOverridesSnapshot().first { it.transactionId == "txn-v40-legacy" }
                assertEquals(49_500L, storedOverride.overriddenAmountPaise)
                assertEquals(49_500L, storedOverride.toDomain().overriddenAmountPaise)

                val updatedTxn =
                    requireNotNull(legacyTxn).copy(
                        amountPaise = 49_500L,
                        parsedAmountPaise = 64_500L,
                    )
                passbookDao.upsertTransactions(listOf(updatedTxn))

                val storedTxn = passbookDao.getTransactionsSnapshot().first { it.id == "txn-v40-legacy" }
                assertEquals(49_500L, storedTxn.amountPaise)
                assertEquals(64_500L, storedTxn.parsedAmountPaise)
                assertEquals(64_500L, storedTxn.toDomain().parsedAmountPaise)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion40Database(context: Context) {
        val pre41Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 40 }
        val v40Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(40) {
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
                            pre41Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `sms_message_meta` (
                                    `smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`,
                                    `simSlot`, `category`, `createdAt`, `updatedAt`
                                ) VALUES (
                                    'sms-v40-1', 'AD-HDFCBK-T', 'Rs.645.00 debited to Swiggy', 1765000000000,
                                    0, 'FINANCE', 1765000000000, 1765000000000
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `financial_transactions` (
                                    `id`, `sourceSmsId`, `pairedSourceSmsId`, `accountId`, `counterpartyAccountId`,
                                    `institution`, `accountKind`, `last4`, `counterpartyLast4`, `state`,
                                    `mandateStatus`, `supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`, `rrn`,
                                    `merchantRaw`, `merchantNormalized`, `merchantDisplayName`, `amountPaise`,
                                    `maxMandateCapPaise`, `scheduledDebitEpochMillis`, `occurredAtEpochMillis`,
                                    `paymentRail`, `direction`, `reportedBalanceAfterPaise`, `availableLimitAfterPaise`,
                                    `confidence`, `userOverridden`, `createdAt`, `updatedAt`, `currencyCode`
                                ) VALUES (
                                    'txn-v40-legacy', 'sms-v40-1', NULL, 'hdfc_4821', NULL,
                                    'HDFC Bank', 'BANK_ACCOUNT', '4821', NULL, 'POSTED_EXPENSE',
                                    'NONE', NULL, NULL, NULL, NULL,
                                    'SWIGGY', 'swiggy', 'Swiggy', 64500,
                                    NULL, NULL, 1765000000000,
                                    'UPI', 'DEBIT', NULL, NULL,
                                    0.95, 0, 1765000000000, 1765000000000, 'INR'
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `user_transaction_overrides` (
                                    `transactionId`, `overriddenState`, `overriddenMerchantName`, `updatedAtEpochMillis`
                                ) VALUES (
                                    'txn-v40-legacy', 'POSTED_EXPENSE', 'Swiggy', 1765100000000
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
        FrameworkSQLiteOpenHelperFactory().create(v40Config).writableDatabase.close()
    }
}
