package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PrivateSmsDatabaseMigrationTest {

    private val dbName = "migration_v1_to_v2_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `migrates v1 app_metadata database to consolidated v2 schema without data loss`() = runTest {
        assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)

        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a version-1 database matching exported schemas/.../1.json
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqliteDb ->
            sqliteDb.version = 1
            sqliteDb.execSQL(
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
            sqliteDb.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
            )
            sqliteDb.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            sqliteDb.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '3fab0d6bf1afad28469d04cc8596228a')",
            )
            sqliteDb.execSQL(
                """
                INSERT INTO `app_metadata` (`metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`)
                VALUES ('install_id', 'v1-preserved-install-id', 1700000000000, 1700000005000)
                """.trimIndent(),
            )
        }

        val migratedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
            .addMigrations(DatabaseMigrations.MIGRATION_1_2)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

        try {
            // Verify v1 app_metadata row survived migration intact
            val preserved = migratedDb.appMetadataDao().getByKey("install_id")
            assertNotNull(preserved)
            assertEquals("v1-preserved-install-id", preserved?.metadataValue)
            assertEquals(1700000000000L, preserved?.createdAtEpochMillis)

            // Verify newly added v2 tables work with Room schema validation
            migratedDb.scopedMoveRuleDao().upsertRule(
                ScopedMoveRuleEntity(
                    ruleId = "rule-1",
                    normalizedSender = "HDFCBK",
                    displaySender = "AX-HDFCBK-S",
                    scope = RuleScope.SIMILAR_MESSAGES.name,
                    targetCategory = SmsCategory.PROMOTIONS.name,
                    customFolderName = null,
                    normalizedTemplateHash = "a".repeat(64),
                    scopedCompositeKey = "HDFCBK:${RuleScope.SIMILAR_MESSAGES.name}:${"a".repeat(64)}",
                    intentLabelsCsv = "LOAN_OFFER",
                    createdAtEpochMs = 1700000010000L,
                    updatedAtEpochMs = 1700000010000L,
                ),
            )
            assertEquals(1, migratedDb.scopedMoveRuleDao().getAllRules().size)

            migratedDb.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms-v2-1",
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "INR 450.00 debited from A/c XX1234 to SWIGGY",
                        timestampEpochMillis = 1700000020000L,
                        simSlot = 1,
                        category = "Transactions",
                        createdAt = 1700000020000L,
                        updatedAt = 1700000020000L,
                    ),
                ),
            )
            migratedDb.passbookDao().upsertTransactions(
                listOf(
                    FinancialTransactionEntity(
                        id = "txn-v2-1",
                        sourceSmsId = "sms-v2-1",
                        pairedSourceSmsId = null,
                        accountId = "bank_hdfc_1234",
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
                        merchantRaw = "SWIGGY",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        amountPaise = 45000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = 1700000020000L,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = null,
                        availableLimitAfterPaise = null,
                        confidence = 0.95f,
                        userOverridden = false,
                        createdAt = 1700000020000L,
                        updatedAt = 1700000020000L,
                    ),
                ),
            )
            assertEquals(1, migratedDb.passbookDao().getTransactionsSnapshot().size)
        } finally {
            migratedDb.close()
        }
    }
}
