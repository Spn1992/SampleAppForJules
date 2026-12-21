package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FinancialTransaction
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
class WaveN48CurrencyMigrationTest {
    private val dbName = "wave_n48_migration_24_25_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_24_25 adds currencyCode column defaulting existing rows to INR and persists foreign currencies`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion24Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val snapshot = migratedDb.passbookDao().getTransactionsSnapshot()
                assertEquals(1, snapshot.size)
                val legacy = snapshot.first()
                assertEquals("txn-v24-legacy", legacy.id)
                assertEquals(FinancialTransaction.DEFAULT_CURRENCY_CODE, legacy.currencyCode)
                assertEquals("INR", legacy.toDomain().currencyCode)
                assertTrue(legacy.toDomain().isInr)

                // Verify idempotency: running MIGRATION_24_25 again does not fail
                DatabaseMigrations.MIGRATION_24_25.migrate(migratedDb.openHelper.writableDatabase)

                verifyForeignCurrencyRoundTrip(migratedDb, legacy)
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion24Database(context: Context) {
        val pre25Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 24 }
        val v24Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(24) {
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
                            pre25Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `financial_transactions` (
                                    `id`, `sourceSmsId`, `pairedSourceSmsId`, `accountId`, `counterpartyAccountId`,
                                    `institution`, `accountKind`, `last4`, `counterpartyLast4`, `state`,
                                    `mandateStatus`, `supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`,
                                    `rrn`, `merchantRaw`, `merchantNormalized`, `merchantDisplayName`, `amountPaise`,
                                    `maxMandateCapPaise`, `scheduledDebitEpochMillis`, `occurredAtEpochMillis`,
                                    `paymentRail`, `direction`, `reportedBalanceAfterPaise`, `availableLimitAfterPaise`,
                                    `confidence`, `userOverridden`, `createdAt`, `updatedAt`
                                ) VALUES (
                                    'txn-v24-legacy', 'sms-v24-legacy', NULL, 'bank_hdfc_1234', NULL,
                                    'HDFC Bank', 'BANK_ACCOUNT', '1234', NULL, 'POSTED_EXPENSE',
                                    'NONE', NULL, NULL, NULL,
                                    '412345678901', 'SWIGGY', 'swiggy', 'Swiggy', 45000,
                                    NULL, NULL, 1710000000000,
                                    'UPI', 'DEBIT', NULL, NULL,
                                    0.95, 0, 1710000000000, 1710000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v24Config).use { helper ->
            helper.writableDatabase.close()
        }
    }

    private suspend fun verifyForeignCurrencyRoundTrip(
        migratedDb: PrivateSmsDatabase,
        legacy: FinancialTransactionEntity,
    ) {
        migratedDb.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms-v25-usd",
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI",
                    timestampEpochMillis = 1_710_000_001_000L,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = 1_710_000_001_000L,
                    updatedAt = 1_710_000_001_000L,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-v25-jpy",
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "JPY 1500 spent on HDFC Bank Card XX1234 at TOKYO RAIL",
                    timestampEpochMillis = 1_710_000_002_000L,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = 1_710_000_002_000L,
                    updatedAt = 1_710_000_002_000L,
                ),
            ),
        )
        val usdEntity =
            legacy.copy(
                id = "txn-v25-usd",
                sourceSmsId = "sms-v25-usd",
                merchantRaw = "OPENAI",
                merchantNormalized = "openai",
                merchantDisplayName = "OpenAI",
                amountPaise = 2000L,
                currencyCode = "USD",
            )
        val jpyEntity =
            legacy.copy(
                id = "txn-v25-jpy",
                sourceSmsId = "sms-v25-jpy",
                merchantRaw = "TOKYO RAIL",
                merchantNormalized = "tokyo rail",
                merchantDisplayName = "Tokyo Rail",
                amountPaise = 1500L,
                currencyCode = "JPY",
            )
        migratedDb.passbookDao().upsertTransactions(listOf(usdEntity, jpyEntity))

        val allById = migratedDb.passbookDao().getTransactionsSnapshot().associateBy { it.id }
        val usd = allById["txn-v25-usd"]
        val jpy = allById["txn-v25-jpy"]
        assertNotNull(usd)
        assertNotNull(jpy)
        assertEquals("USD", usd!!.toDomain().currencyCode)
        assertFalse(usd.toDomain().isInr)
        assertEquals("JPY", jpy!!.toDomain().currencyCode)
        assertEquals(1500L, jpy.toDomain().amountPaise)
        assertFalse(jpy.toDomain().isInr)
    }
}
