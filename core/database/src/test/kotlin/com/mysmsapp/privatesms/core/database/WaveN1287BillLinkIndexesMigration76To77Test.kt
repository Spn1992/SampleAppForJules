package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
class WaveN1287BillLinkIndexesMigration76To77Test {
    private val dbName = "wave_n1287_migration_76_77_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `MIGRATION_76_77 creates bill-link indexes, preserves rows, is idempotent, and satisfies query plan`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(dbName)

            seedVersion76Database(context, dbName)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Expected zero foreign_key_check violations", cursor.moveToFirst())
                }

                assertV77IndexesInstalled(sqliteDb)
                assertPreservedRowsAndInrFiltering(migratedDb)

                // Re-running MIGRATION_76_77 must be idempotent and preserve all rows and indexes.
                DatabaseMigrations.MIGRATION_76_77.migrate(sqliteDb)
                assertV77IndexesInstalled(sqliteDb)
                assertPreservedRowsAndInrFiltering(migratedDb)

                assertUnlinkedDebitQueryPlanOptimized(sqliteDb)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `observeRecentUnlinkedDebitTransactions filters out non-INR debits while preserving INR and null-defaulted INR`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val now = 1_800_000_000_000L
                val passbookDao = db.passbookDao()
                passbookDao.upsertSmsMessages(
                    listOf("sms-inr", "sms-inr-lower", "sms-usd", "sms-jpy", "sms-eur").mapIndexed { index, smsId ->
                        SmsMessageMetaEntity(
                            smsId = smsId,
                            senderAddress = "AX-HDFCBK",
                            previewBody = "Debit $smsId",
                            timestampEpochMillis = now - index * 1_000L,
                            simSlot = 0,
                            category = "FINANCE",
                            createdAt = now,
                            updatedAt = now,
                        )
                    },
                )
                passbookDao.upsertAccounts(
                    listOf(
                        FinancialAccountEntity(
                            accountId = "acct-1",
                            institution = "HDFC Bank",
                            displayName = "HDFC XX1234",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "1234",
                            reportedBalancePaise = 500_000L,
                            availableCreditLimitPaise = null,
                            cycleUpiSpendPaise = 0L,
                            lastSmsTimestampMillis = now,
                            lastSmsId = "sms-inr",
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ),
                )
                passbookDao.upsertTransactions(
                    listOf(
                        buildDebitTxn("txn-inr", "sms-inr", "INR", now - 1_000L),
                        buildDebitTxn("txn-inr-lower", "sms-inr-lower", "inr", now - 2_000L),
                        buildDebitTxn("txn-usd", "sms-usd", "USD", now - 3_000L),
                        buildDebitTxn("txn-jpy", "sms-jpy", "JPY", now - 4_000L),
                        buildDebitTxn("txn-eur", "sms-eur", "EUR", now - 5_000L),
                    ),
                )

                val candidates = passbookDao.observeRecentUnlinkedDebitTransactions(limit = 50).first()
                assertEquals(listOf("txn-inr", "txn-inr-lower"), candidates.map { it.id })
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `observeRecentUnlinkedDebitTransactions applies user overrides for ignored state, merchant name, and amount`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val now = 1_800_000_000_000L
                val passbookDao = db.passbookDao()
                val smsIds =
                    listOf(
                        "sms-ignored",
                        "sms-renamed",
                        "sms-blank-merchant",
                        "sms-zero-amount",
                        "sms-promoted",
                        "sms-demoted",
                    )
                passbookDao.upsertSmsMessages(
                    smsIds.mapIndexed { index, smsId ->
                        SmsMessageMetaEntity(
                            smsId = smsId,
                            senderAddress = "AX-HDFCBK",
                            previewBody = "Debit $smsId",
                            timestampEpochMillis = now - index * 1_000L,
                            simSlot = 0,
                            category = "FINANCE",
                            createdAt = now,
                            updatedAt = now,
                        )
                    },
                )
                passbookDao.upsertAccounts(
                    listOf(
                        FinancialAccountEntity(
                            accountId = "acct-1",
                            institution = "HDFC Bank",
                            displayName = "HDFC XX1234",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "1234",
                            reportedBalancePaise = 500_000L,
                            availableCreditLimitPaise = null,
                            cycleUpiSpendPaise = 0L,
                            lastSmsTimestampMillis = now,
                            lastSmsId = "sms-ignored",
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ),
                )
                passbookDao.upsertTransactions(
                    listOf(
                        buildDebitTxn("txn-ignored", "sms-ignored", "INR", now - 1_000L),
                        buildDebitTxn("txn-renamed", "sms-renamed", "INR", now - 2_000L),
                        buildDebitTxn("txn-blank-merchant", "sms-blank-merchant", "INR", now - 3_000L),
                        buildDebitTxn("txn-zero-amount", "sms-zero-amount", "INR", now - 4_000L),
                        buildDebitTxn("txn-promoted", "sms-promoted", "INR", now - 5_000L)
                            .copy(state = FinancialTransactionState.UPCOMING_MANDATE),
                        buildDebitTxn("txn-demoted", "sms-demoted", "INR", now - 6_000L),
                    ),
                )
                passbookDao.upsertUserOverrides(
                    listOf(
                        UserTransactionOverrideEntity(
                            transactionId = "txn-renamed",
                            overriddenState = null,
                            overriddenMerchantName = "  BESCOM Utility \t\n ",
                            updatedAtEpochMillis = now,
                            overriddenAmountPaise = 185_000L,
                        ),
                        UserTransactionOverrideEntity(
                            transactionId = "txn-blank-merchant",
                            overriddenState = null,
                            overriddenMerchantName = "   \t\n  ",
                            updatedAtEpochMillis = now,
                            overriddenAmountPaise = -500L,
                        ),
                        UserTransactionOverrideEntity(
                            transactionId = "txn-zero-amount",
                            overriddenState = null,
                            overriddenMerchantName = "",
                            updatedAtEpochMillis = now,
                            overriddenAmountPaise = 0L,
                        ),
                        UserTransactionOverrideEntity(
                            transactionId = "txn-promoted",
                            overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                            overriddenMerchantName = "ACT Fibernet",
                            updatedAtEpochMillis = now,
                            overriddenAmountPaise = 99_900L,
                        ),
                        UserTransactionOverrideEntity(
                            transactionId = "txn-demoted",
                            overriddenState = FinancialTransactionState.MANDATE_REGISTRATION,
                            overriddenMerchantName = null,
                            updatedAtEpochMillis = now,
                            overriddenAmountPaise = null,
                        ),
                    ),
                )
                // Also verify a raw IGNORED state string in user_transaction_overrides is excluded by COALESCE(...) IN (...)
                db.openHelper.writableDatabase.execSQL(
                    "INSERT OR REPLACE INTO user_transaction_overrides " +
                        "(transactionId, overriddenState, overriddenMerchantName, updatedAtEpochMillis, overriddenAmountPaise) " +
                        "VALUES ('txn-ignored', 'IGNORED', NULL, $now, NULL)",
                )

                val candidates = passbookDao.observeRecentUnlinkedDebitTransactions(limit = 50).first()
                assertEquals(
                    listOf("txn-renamed", "txn-blank-merchant", "txn-zero-amount", "txn-promoted"),
                    candidates.map { it.id },
                )

                val byId = candidates.associateBy { it.id }
                assertEquals("BESCOM Utility", byId.getValue("txn-renamed").merchantDisplayName)
                assertEquals(185_000L, byId.getValue("txn-renamed").amountPaise)
                assertEquals("BESCOM", byId.getValue("txn-blank-merchant").merchantDisplayName)
                assertEquals(120_000L, byId.getValue("txn-blank-merchant").amountPaise)
                assertEquals("BESCOM", byId.getValue("txn-zero-amount").merchantDisplayName)
                assertEquals(120_000L, byId.getValue("txn-zero-amount").amountPaise)
                assertEquals("ACT Fibernet", byId.getValue("txn-promoted").merchantDisplayName)
                assertEquals(99_900L, byId.getValue("txn-promoted").amountPaise)
                assertEquals(FinancialTransactionState.POSTED_EXPENSE, byId.getValue("txn-promoted").state)

                assertUnlinkedDebitQueryPlanOptimized(db.openHelper.writableDatabase)
            } finally {
                db.close()
            }
        }

    @Test
    fun `benchmark compares observeRecentUnlinkedDebitTransactions before and after v77 indexes`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedBenchmarkDataset(
                    db = sqliteDb,
                    txnCount = 3_000,
                    reminderCount = 400,
                    paymentCount = 600,
                )

                val bindArgs = arrayOf<Any>(100)
                val postFixIds = readIdColumn(sqliteDb, UNLINKED_DEBIT_SQL, bindArgs)
                assertEquals(100, postFixIds.size)
                val postFixMicros = measureQueryMicros(sqliteDb, iterations = 11, UNLINKED_DEBIT_SQL, bindArgs)

                // Drop the 3 v77 indexes to simulate v76 on the exact same dataset.
                DROP_V77_INDEXES_SQL.forEach(sqliteDb::execSQL)
                val preFixIds = readIdColumn(sqliteDb, UNLINKED_DEBIT_SQL, bindArgs)
                assertEquals(postFixIds, preFixIds)
                val preFixMicros = measureQueryMicros(sqliteDb, iterations = 7, UNLINKED_DEBIT_SQL, bindArgs)

                println(
                    "Wave N1287 Unlinked Debit Query Benchmark (3,000 txns, 400 reminders, 600 payments, median/p95 us): " +
                        "pre=$preFixMicros -> post=$postFixMicros",
                )
                assertTrue(
                    "Expected post-v77 median (${postFixMicros.first} us) < 10_000 us",
                    postFixMicros.first < 10_000L,
                )
            } finally {
                db.close()
            }
        }
}

private const val TXN_DIRECTION_OCCURRED_INDEX = "index_financial_transactions_direction_occurredAtEpochMillis"
private const val REMINDER_MATCHED_TXN_INDEX = "idx_rem_matched_txn"
private const val REMINDER_PAYMENT_LINKED_TXN_INDEX = "idx_rem_pay_linked_txn"

private const val UNLINKED_DEBIT_SQL = """
    SELECT
        t.id,
        t.sourceSmsId,
        t.pairedSourceSmsId,
        t.accountId,
        t.counterpartyAccountId,
        t.institution,
        t.accountKind,
        t.last4,
        t.counterpartyLast4,
        COALESCE(o.overriddenState, t.state) AS state,
        t.mandateStatus,
        t.supersededByTransactionId,
        t.matchedMandateId,
        t.umnOrMandateRef,
        t.rrn,
        t.merchantRaw,
        t.merchantNormalized,
        CASE
            WHEN o.overriddenMerchantName IS NOT NULL
                AND TRIM(o.overriddenMerchantName, ' ' || char(9) || char(10) || char(13)) != ''
                THEN TRIM(o.overriddenMerchantName, ' ' || char(9) || char(10) || char(13))
            ELSE t.merchantDisplayName
        END AS merchantDisplayName,
        CASE
            WHEN o.overriddenAmountPaise IS NOT NULL AND o.overriddenAmountPaise > 0
                THEN o.overriddenAmountPaise
            ELSE t.amountPaise
        END AS amountPaise,
        t.maxMandateCapPaise,
        t.scheduledDebitEpochMillis,
        t.occurredAtEpochMillis,
        t.paymentRail,
        t.direction,
        t.reportedBalanceAfterPaise,
        t.availableLimitAfterPaise,
        t.confidence,
        t.userOverridden,
        t.createdAt,
        t.updatedAt,
        t.currencyCode,
        t.parsedAmountPaise
    FROM financial_transactions AS t
    LEFT JOIN user_transaction_overrides AS o
        ON o.transactionId = t.id
    WHERE t.direction = 'DEBIT'
      AND (
          CASE
              WHEN o.overriddenAmountPaise IS NOT NULL AND o.overriddenAmountPaise > 0
                  THEN o.overriddenAmountPaise
              ELSE t.amountPaise
          END
      ) > 0
      AND UPPER(COALESCE(t.currencyCode, 'INR')) = 'INR'
      AND COALESCE(o.overriddenState, t.state) IN ('POSTED_EXPENSE', 'CREDIT_CARD_UPI_SPEND', 'INTERNAL_TRANSFER')
      AND NOT EXISTS (
          SELECT 1 FROM reminder_payments AS rp
          WHERE rp.linked_transaction_id = t.id
      )
      AND NOT EXISTS (
          SELECT 1 FROM reminders AS r
          WHERE r.matched_transaction_id = t.id
      )
    ORDER BY t.occurredAtEpochMillis DESC
    LIMIT ?
"""

private val DROP_V77_INDEXES_SQL =
    listOf(
        "DROP INDEX IF EXISTS `$TXN_DIRECTION_OCCURRED_INDEX`",
        "DROP INDEX IF EXISTS `$REMINDER_MATCHED_TXN_INDEX`",
        "DROP INDEX IF EXISTS `$REMINDER_PAYMENT_LINKED_TXN_INDEX`",
    )

private fun assertV77IndexesInstalled(db: SupportSQLiteDatabase) {
    val txnIndexes = readIndexNames(db, "financial_transactions")
    assertTrue(
        "Expected $TXN_DIRECTION_OCCURRED_INDEX in $txnIndexes",
        TXN_DIRECTION_OCCURRED_INDEX in txnIndexes,
    )
    val reminderIndexes = readIndexNames(db, "reminders")
    assertTrue(
        "Expected $REMINDER_MATCHED_TXN_INDEX in $reminderIndexes",
        REMINDER_MATCHED_TXN_INDEX in reminderIndexes,
    )
    val paymentIndexes = readIndexNames(db, "reminder_payments")
    assertTrue(
        "Expected $REMINDER_PAYMENT_LINKED_TXN_INDEX in $paymentIndexes",
        REMINDER_PAYMENT_LINKED_TXN_INDEX in paymentIndexes,
    )
}

private suspend fun assertPreservedRowsAndInrFiltering(db: PrivateSmsDatabase) {
    val unlinked = db.passbookDao().observeRecentUnlinkedDebitTransactions(limit = 50).first()
    assertEquals(listOf("txn-v76-inr-open"), unlinked.map { it.id })

    val reminder = db.reminderScheduleDao().getReminderWithSchedules("rem-v76-1")!!.reminder
    assertEquals("rem-v76-1", reminder.reminderId)
    assertEquals("txn-v76-matched", reminder.matchedTransactionId)

    val payments = db.reminderScheduleDao().getPaymentsForReminder("rem-v76-1")
    assertEquals(1, payments.size)
    assertEquals("txn-v76-paid", payments.single().linkedTransactionId)
}

private fun assertUnlinkedDebitQueryPlanOptimized(db: SupportSQLiteDatabase) {
    val lines = explainQueryPlan(db, UNLINKED_DEBIT_SQL, arrayOf(100))
    val joined = lines.joinToString("\n")
    assertTrue(
        "Expected query plan to use $TXN_DIRECTION_OCCURRED_INDEX, got:\n$joined",
        joined.contains(TXN_DIRECTION_OCCURRED_INDEX, ignoreCase = true),
    )
    assertTrue(
        "Expected query plan to use $REMINDER_PAYMENT_LINKED_TXN_INDEX, got:\n$joined",
        joined.contains(REMINDER_PAYMENT_LINKED_TXN_INDEX, ignoreCase = true),
    )
    assertTrue(
        "Expected query plan to use $REMINDER_MATCHED_TXN_INDEX, got:\n$joined",
        joined.contains(REMINDER_MATCHED_TXN_INDEX, ignoreCase = true),
    )
    assertTrue(
        "Expected query plan to look up user_transaction_overrides by primary key index, got:\n$joined",
        joined.contains("SEARCH o USING INDEX", ignoreCase = true) ||
            joined.contains("SEARCH TABLE user_transaction_overrides AS o USING INDEX", ignoreCase = true),
    )
    assertFalse(
        "Expected no USE TEMP B-TREE FOR ORDER BY, got:\n$joined",
        joined.contains("USE TEMP B-TREE", ignoreCase = true),
    )
}

private fun buildDebitTxn(
    id: String,
    smsId: String,
    currencyCode: String,
    occurredAt: Long,
): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = id,
        sourceSmsId = smsId,
        pairedSourceSmsId = null,
        accountId = "acct-1",
        counterpartyAccountId = null,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        counterpartyLast4 = null,
        state = FinancialTransactionState.POSTED_EXPENSE,
        mandateStatus = MandateLifecycleStatus.NONE,
        supersededByTransactionId = null,
        matchedMandateId = null,
        umnOrMandateRef = null,
        rrn = null,
        merchantRaw = "BESCOM",
        merchantNormalized = "bescom",
        merchantDisplayName = "BESCOM",
        amountPaise = 120_000L,
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = null,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = null,
        availableLimitAfterPaise = null,
        confidence = 0.95f,
        userOverridden = false,
        createdAt = occurredAt,
        updatedAt = occurredAt,
        currencyCode = currencyCode,
    )

private fun seedVersion76Database(
    context: Context,
    dbName: String,
) {
    val pre77Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 76 }
    val v76Config =
        SupportSQLiteOpenHelper.Configuration
            .builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(76) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `app_metadata` (" +
                                "`metadata_key` TEXT NOT NULL, `metadata_value` TEXT NOT NULL, " +
                                "`created_at_epoch_millis` INTEGER NOT NULL, `updated_at_epoch_millis` INTEGER NOT NULL, " +
                                "PRIMARY KEY(`metadata_key`))",
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` " +
                                "ON `app_metadata` (`updated_at_epoch_millis`)",
                        )
                        pre77Migrations.forEach { it.migrate(db) }
                        seedV76Rows(db)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                },
            ).build()
    FrameworkSQLiteOpenHelperFactory().create(v76Config).use { helper ->
        helper.writableDatabase
    }
}

private fun seedV76Rows(db: SupportSQLiteDatabase) {
    val now = 1_800_000_000_000L
    listOf("sms-open", "sms-matched", "sms-paid", "sms-usd").forEach { smsId ->
        db.execSQL(
            "INSERT INTO sms_message_meta (smsId, senderAddress, previewBody, timestampEpochMillis, " +
                "simSlot, category, createdAt, updatedAt) VALUES ('$smsId', 'AX-HDFCBK', 'Debit', $now, 0, 'FINANCE', $now, $now)",
        )
    }
    db.execSQL(
        "INSERT INTO financial_accounts (accountId, institution, displayName, accountKind, last4, " +
            "reportedBalancePaise, availableCreditLimitPaise, cycleUpiSpendPaise, lastSmsTimestampMillis, " +
            "lastSmsId, createdAt, updatedAt) " +
            "VALUES ('acct-1', 'HDFC Bank', 'HDFC XX1234', 'BANK_ACCOUNT', '1234', 500000, NULL, 0, $now, 'sms-open', $now, $now)",
    )

    fun insertTxn(
        id: String,
        smsId: String,
        currency: String,
        ts: Long,
    ) {
        db.execSQL(
            "INSERT INTO financial_transactions (" +
                "id, sourceSmsId, pairedSourceSmsId, accountId, counterpartyAccountId, institution, accountKind, " +
                "last4, counterpartyLast4, state, mandateStatus, supersededByTransactionId, matchedMandateId, " +
                "umnOrMandateRef, rrn, merchantRaw, merchantNormalized, merchantDisplayName, amountPaise, " +
                "maxMandateCapPaise, scheduledDebitEpochMillis, occurredAtEpochMillis, paymentRail, direction, " +
                "reportedBalanceAfterPaise, availableLimitAfterPaise, confidence, userOverridden, createdAt, updatedAt, currencyCode" +
                ") VALUES (" +
                "'$id', '$smsId', NULL, 'acct-1', NULL, 'HDFC Bank', 'BANK_ACCOUNT', '1234', NULL, 'POSTED_EXPENSE', " +
                "'NONE', NULL, NULL, NULL, NULL, 'BESCOM', 'bescom', 'BESCOM', 120000, NULL, NULL, $ts, 'UPI', 'DEBIT', " +
                "NULL, NULL, 0.95, 0, $ts, $ts, '$currency'" +
                ")",
        )
    }
    insertTxn("txn-v76-inr-open", "sms-open", "INR", now - 1_000L)
    insertTxn("txn-v76-matched", "sms-matched", "INR", now - 2_000L)
    insertTxn("txn-v76-paid", "sms-paid", "INR", now - 3_000L)
    insertTxn("txn-v76-usd-open", "sms-usd", "USD", now - 4_000L)

    db.execSQL(
        "INSERT INTO reminders (" +
            "reminder_id, reminder_type, status, title, provider_name, amount_paise, event_epoch_millis, " +
            "source_message_id, reference_code, recurrence_rule, created_at_epoch_millis, updated_at_epoch_millis, " +
            "matched_transaction_id" +
            ") VALUES (" +
            "'rem-v76-1', '${ReminderType.BILL.name}', '${ReminderStatus.ACTIVE.name}', 'BESCOM', 'BESCOM', " +
            "240000, $now, NULL, NULL, NULL, $now, $now, 'txn-v76-matched'" +
            ")",
    )
    db.execSQL(
        "INSERT INTO reminder_payments (" +
            "payment_id, reminder_id, amount_paise, paid_at_epoch_millis, source_type, note, " +
            "linked_transaction_id, cycle_event_epoch_millis, created_at_epoch_millis" +
            ") VALUES ('pay-v76-1', 'rem-v76-1', 120000, $now, 'MANUAL', NULL, 'txn-v76-paid', $now, $now)",
    )
}

@Suppress("LongMethod")
private fun seedBenchmarkDataset(
    db: SupportSQLiteDatabase,
    txnCount: Int,
    reminderCount: Int,
    paymentCount: Int,
) {
    val baseTs = 1_800_000_000_000L
    db.beginTransaction()
    try {
        db.execSQL(
            "INSERT INTO sms_message_meta (smsId, senderAddress, previewBody, timestampEpochMillis, " +
                "simSlot, category, createdAt, updatedAt) VALUES ('sms-bench-0', 'AX-HDFCBK', 'Debit', $baseTs, 0, 'FINANCE', $baseTs, $baseTs)",
        )
        db.execSQL(
            "INSERT INTO financial_accounts (accountId, institution, displayName, accountKind, last4, " +
                "reportedBalancePaise, availableCreditLimitPaise, cycleUpiSpendPaise, lastSmsTimestampMillis, " +
                "lastSmsId, createdAt, updatedAt) " +
                "VALUES ('acct-bench', 'HDFC Bank', 'HDFC XX1234', 'BANK_ACCOUNT', '1234', 500000, NULL, 0, $baseTs, 'sms-bench-0', $baseTs, $baseTs)",
        )
        val txnStmt =
            db.compileStatement(
                "INSERT INTO financial_transactions (" +
                    "id, sourceSmsId, pairedSourceSmsId, accountId, counterpartyAccountId, institution, accountKind, " +
                    "last4, counterpartyLast4, state, mandateStatus, supersededByTransactionId, matchedMandateId, " +
                    "umnOrMandateRef, rrn, merchantRaw, merchantNormalized, merchantDisplayName, amountPaise, " +
                    "maxMandateCapPaise, scheduledDebitEpochMillis, occurredAtEpochMillis, paymentRail, direction, " +
                    "reportedBalanceAfterPaise, availableLimitAfterPaise, confidence, userOverridden, createdAt, updatedAt, currencyCode" +
                    ") VALUES (" +
                    "?, 'sms-bench-0', NULL, 'acct-bench', NULL, 'HDFC Bank', 'BANK_ACCOUNT', '1234', NULL, 'POSTED_EXPENSE', " +
                    "'NONE', NULL, NULL, NULL, NULL, 'Merchant', 'merchant', 'Merchant', 100000, NULL, NULL, ?, 'UPI', ?, " +
                    "NULL, NULL, 0.95, 0, ?, ?, 'INR'" +
                    ")",
            )
        for (i in 1..txnCount) {
            val ts = baseTs + i.toLong() * 1_000L
            txnStmt.clearBindings()
            txnStmt.bindString(1, "txn-bench-$i")
            txnStmt.bindLong(2, ts)
            txnStmt.bindString(3, if (i % 4 == 0) "CREDIT" else "DEBIT")
            txnStmt.bindLong(4, ts)
            txnStmt.bindLong(5, ts)
            txnStmt.executeInsert()
        }
        val remStmt =
            db.compileStatement(
                "INSERT INTO reminders (" +
                    "reminder_id, reminder_type, status, title, provider_name, amount_paise, event_epoch_millis, " +
                    "source_message_id, reference_code, recurrence_rule, created_at_epoch_millis, updated_at_epoch_millis, " +
                    "matched_transaction_id" +
                    ") VALUES (?, 'BILL', 'ACTIVE', 'Bill', 'BESCOM', 100000, ?, NULL, NULL, NULL, ?, ?, ?)",
            )
        for (i in 1..reminderCount) {
            remStmt.clearBindings()
            remStmt.bindString(1, "rem-bench-$i")
            remStmt.bindLong(2, baseTs + i)
            remStmt.bindLong(3, baseTs)
            remStmt.bindLong(4, baseTs)
            remStmt.bindString(5, "txn-bench-${txnCount - i}")
            remStmt.executeInsert()
        }
        val payStmt =
            db.compileStatement(
                "INSERT INTO reminder_payments (" +
                    "payment_id, reminder_id, amount_paise, paid_at_epoch_millis, source_type, note, " +
                    "linked_transaction_id, cycle_event_epoch_millis, created_at_epoch_millis" +
                    ") VALUES (?, ?, 100000, ?, 'MANUAL', NULL, ?, ?, ?)",
            )
        for (i in 1..paymentCount) {
            payStmt.clearBindings()
            payStmt.bindString(1, "pay-bench-$i")
            payStmt.bindString(2, "rem-bench-${(i % reminderCount) + 1}")
            payStmt.bindLong(3, baseTs + i)
            payStmt.bindString(4, "txn-bench-${txnCount - reminderCount - i}")
            payStmt.bindLong(5, baseTs)
            payStmt.bindLong(6, baseTs)
            payStmt.executeInsert()
        }
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

private fun explainQueryPlan(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
): List<String> =
    buildList {
        db.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                add(if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1))
            }
        }
    }

private fun readIndexNames(
    db: SupportSQLiteDatabase,
    tableName: String,
): Set<String> =
    buildSet {
        db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) add(cursor.getString(nameIdx))
            }
        }
    }

private fun readIdColumn(
    db: SupportSQLiteDatabase,
    sql: String,
    bindArgs: Array<Any>,
): List<String> =
    buildList {
        db.query(sql, bindArgs).use { cursor ->
            val idx = cursor.getColumnIndexOrThrow("id")
            while (cursor.moveToNext()) {
                add(cursor.getString(idx))
            }
        }
    }

private fun measureQueryMicros(
    db: SupportSQLiteDatabase,
    iterations: Int,
    sql: String,
    bindArgs: Array<Any>,
): Pair<Long, Long> {
    // Warmup
    readIdColumn(db, sql, bindArgs)
    val samples =
        LongArray(iterations) {
            val start = System.nanoTime()
            readIdColumn(db, sql, bindArgs)
            (System.nanoTime() - start) / 1_000L
        }.sorted()
    val median = samples[samples.size / 2]
    val p95 = samples[((samples.size - 1) * 95) / 100]
    return median to p95
}
