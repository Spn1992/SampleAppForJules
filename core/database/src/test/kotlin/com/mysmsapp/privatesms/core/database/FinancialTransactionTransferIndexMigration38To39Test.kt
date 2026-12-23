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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class FinancialTransactionTransferIndexMigration38To39Test {
    private val migrationDbName = "financial_transaction_transfer_index_migration_38_39_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(migrationDbName)
    }

    @Test
    fun `MIGRATION_38_39 creates composite transfer indexes, preserves existing rows, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(migrationDbName)

            val now = 1_820_000_000_000L
            seedVersion38Database(context, now)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, migrationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify idempotency: running MIGRATION_38_39 twice succeeds cleanly.
                val sqliteDb = migratedDb.openHelper.writableDatabase
                DatabaseMigrations.MIGRATION_38_39.migrate(sqliteDb)

                // Verify both composite transfer indexes exist in PRAGMA index_list.
                val indexes = readIndexNames(sqliteDb, "financial_transactions")
                assertTrue(
                    "Expected $STATE_ACCOUNT_KIND_OCCURRED_INDEX in $indexes",
                    STATE_ACCOUNT_KIND_OCCURRED_INDEX in indexes,
                )
                assertTrue(
                    "Expected $STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX in $indexes",
                    STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX in indexes,
                )

                // Existing rows survive the migration intact and are queryable via PassbookDao.
                val passbookDao = migratedDb.passbookDao()
                val transfersInWindow =
                    passbookDao.getInternalTransferBankTransactionsInWindow(
                        minTimestampMillis = now - 60_000L,
                        maxTimestampMillis = now + 60_000L,
                    )
                assertEquals(listOf("v38_transfer_1"), transfersInWindow.map { it.id })

                val selfTransferCandidates =
                    passbookDao.getBankSelfTransferCandidatesInWindow(
                        minTimestampMillis = now - 60_000L,
                        maxTimestampMillis = now + 60_000L,
                    )
                assertEquals(listOf("v38_expense_1"), selfTransferCandidates.map { it.id })

                val transfersByCounterparty =
                    passbookDao.getInternalTransferBankTransactionsByCounterpartyLast4(listOf("4321"))
                assertEquals(listOf("v38_transfer_1"), transfersByCounterparty.map { it.id })
            } finally {
                migratedDb.close()
            }
        }

    private fun seedVersion38Database(
        context: Context,
        now: Long,
    ) {
        val pre39Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 38 }
        val v38Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(migrationDbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(38) {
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
                            pre39Migrations.forEach { it.migrate(db) }
                            insertSeedRows(db, now)
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v38Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private fun insertSeedRows(
        db: SupportSQLiteDatabase,
        now: Long,
    ) {
        insertSeedSms(db, "sms:v38_transfer_1", "Transfer to 4321", now)
        insertSeedSms(db, "sms:v38_expense_1", "Debited INR 500", now + 1_000L)
        insertSeedTransaction(
            db = db,
            id = "v38_transfer_1",
            counterpartyLast4 = "4321",
            state = "INTERNAL_TRANSFER",
            occurredAt = now,
        )
        insertSeedTransaction(
            db = db,
            id = "v38_expense_1",
            counterpartyLast4 = null,
            state = "POSTED_EXPENSE",
            occurredAt = now + 1_000L,
        )
    }

    private fun insertSeedSms(
        db: SupportSQLiteDatabase,
        smsId: String,
        body: String,
        timestamp: Long,
    ) {
        db.execSQL(
            INSERT_SMS_SQL,
            arrayOf<Any?>(smsId, "AD-HDFCBK", body, timestamp, 0, "Transactions", timestamp, timestamp),
        )
    }

    private fun insertSeedTransaction(
        db: SupportSQLiteDatabase,
        id: String,
        counterpartyLast4: String?,
        state: String,
        occurredAt: Long,
    ) {
        db.execSQL(
            INSERT_TXN_SQL,
            arrayOf<Any?>(
                id,
                "sms:$id",
                "bank_hdfc_1234",
                "HDFC Bank",
                "BANK_ACCOUNT",
                "1234",
                counterpartyLast4,
                state,
                "NONE",
                "rrn_$id",
                "MERCHANT",
                "merchant",
                "Merchant",
                100_000L,
                occurredAt,
                "IMPS",
                "DEBIT",
                0.95f,
                occurredAt,
                occurredAt,
            ),
        )
    }

    private fun readIndexNames(
        db: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) names += cursor.getString(nameIdx)
            }
        }
        return names
    }

    private companion object {
        const val STATE_ACCOUNT_KIND_OCCURRED_INDEX =
            "index_financial_transactions_state_accountKind_occurredAtEpochMillis"
        const val STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX =
            "index_financial_transactions_state_accountKind_counterpartyLast4"
        const val INSERT_SMS_SQL =
            "INSERT INTO `sms_message_meta` (" +
                "`smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`, " +
                "`simSlot`, `category`, `createdAt`, `updatedAt`" +
                ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
        const val INSERT_TXN_SQL =
            "INSERT INTO `financial_transactions` (" +
                "`id`, `sourceSmsId`, `pairedSourceSmsId`, `accountId`, `counterpartyAccountId`, " +
                "`institution`, `accountKind`, `last4`, `counterpartyLast4`, `state`, `mandateStatus`, " +
                "`supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`, `rrn`, " +
                "`merchantRaw`, `merchantNormalized`, `merchantDisplayName`, `amountPaise`, " +
                "`maxMandateCapPaise`, `scheduledDebitEpochMillis`, `occurredAtEpochMillis`, " +
                "`paymentRail`, `direction`, `reportedBalanceAfterPaise`, `availableLimitAfterPaise`, " +
                "`confidence`, `userOverridden`, `createdAt`, `updatedAt`, `currencyCode`" +
                ") VALUES (" +
                "?, ?, NULL, ?, NULL, ?, ?, ?, ?, ?, ?, NULL, NULL, NULL, ?, ?, ?, ?, ?, " +
                "NULL, NULL, ?, ?, ?, NULL, NULL, ?, 0, ?, ?, 'INR')"
    }
}
