package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SmsAppDatabaseMigrationTest {

    @Test
    fun migration1To2_preservesExistingV1TablesAndPersistsRemindersAcrossReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "sms_app_db_migration_1_2_test.db"
        context.deleteDatabase(dbName)

        // Create a genuine v1 SmsAppDatabase schema and seed existing rows.
        val v1Config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `scoped_move_rules` (
                                `ruleId` TEXT NOT NULL,
                                `normalizedSender` TEXT NOT NULL,
                                `displaySender` TEXT NOT NULL,
                                `scope` TEXT NOT NULL,
                                `targetCategory` TEXT NOT NULL,
                                `customFolderName` TEXT,
                                `normalizedTemplateHash` TEXT NOT NULL,
                                `scopedCompositeKey` TEXT NOT NULL,
                                `intentLabelsCsv` TEXT NOT NULL,
                                `createdAtEpochMs` INTEGER NOT NULL,
                                `updatedAtEpochMs` INTEGER NOT NULL,
                                PRIMARY KEY(`ruleId`)
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender` ON `scoped_move_rules` (`normalizedSender`)",
                        )
                        db.execSQL(
                            "CREATE UNIQUE INDEX IF NOT EXISTS `index_scoped_move_rules_normalizedSender_scope_scopedCompositeKey` ON `scoped_move_rules` (`normalizedSender`, `scope`, `scopedCompositeKey`)",
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `single_message_overrides` (
                                `messageId` TEXT NOT NULL,
                                `targetCategory` TEXT NOT NULL,
                                `customFolderName` TEXT,
                                `updatedAtEpochMs` INTEGER NOT NULL,
                                PRIMARY KEY(`messageId`)
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `classification_audit_records` (
                                `messageId` TEXT NOT NULL,
                                `category` TEXT NOT NULL,
                                `customFolderName` TEXT,
                                `labelsCsv` TEXT NOT NULL,
                                `transactionScore` REAL NOT NULL,
                                `promotionScore` REAL NOT NULL,
                                `confidence` REAL NOT NULL,
                                `traiSuffix` TEXT NOT NULL,
                                `traiPriorWeight` REAL NOT NULL,
                                `winningRuleId` TEXT NOT NULL,
                                `rulePackVersion` TEXT NOT NULL,
                                `normalizedTemplateHash` TEXT NOT NULL,
                                `phishingFlagged` INTEGER NOT NULL,
                                `passbookEligible` INTEGER NOT NULL,
                                `visibleInAllMessages` INTEGER NOT NULL,
                                `evaluatedAtEpochMs` INTEGER NOT NULL,
                                PRIMARY KEY(`messageId`)
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_category` ON `classification_audit_records` (`category`)",
                        )
                        db.execSQL(
                            "CREATE INDEX IF NOT EXISTS `index_classification_audit_records_normalizedTemplateHash` ON `classification_audit_records` (`normalizedTemplateHash`)",
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `passbook_entries` (
                                `entryId` TEXT NOT NULL,
                                `sourceMessageId` TEXT NOT NULL,
                                `deduplicationKey` TEXT NOT NULL,
                                `senderHeader` TEXT NOT NULL,
                                `direction` TEXT NOT NULL,
                                `amountPaise` INTEGER NOT NULL,
                                `amountFormatted` TEXT NOT NULL,
                                `currency` TEXT NOT NULL,
                                `accountOrCardLast4` TEXT,
                                `merchantOrPayee` TEXT,
                                `availableBalancePaise` INTEGER,
                                `referenceId` TEXT,
                                `ruleId` TEXT NOT NULL,
                                `timestampEpochMs` INTEGER NOT NULL,
                                PRIMARY KEY(`entryId`)
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            "CREATE UNIQUE INDEX IF NOT EXISTS `index_passbook_entries_sourceMessageId` ON `passbook_entries` (`sourceMessageId`)",
                        )
                        db.execSQL(
                            "CREATE UNIQUE INDEX IF NOT EXISTS `index_passbook_entries_deduplicationKey` ON `passbook_entries` (`deduplicationKey`)",
                        )
                        db.execSQL(
                            """
                            INSERT INTO `scoped_move_rules` VALUES (
                                'rule-v1', 'HDFCBK', 'AX-HDFCBK-S', 'ALL_NON_OTP', 'TRANSACTIONS',
                                NULL, '', 'ALL_NON_OTP:HDFCBK', '', 1764000000000, 1764000000000
                            )
                            """.trimIndent(),
                        )
                        db.execSQL(
                            """
                            INSERT INTO `passbook_entries` VALUES (
                                'pb-v1', 'msg-1', 'dedup-v1', 'AX-HDFCBK-S', 'DEBIT',
                                50000, 'INR 500.00', 'INR', '4821', 'SWIGGY', 1200000, 'UTR123456',
                                'rule_debit', 1764000000000
                            )
                            """.trimIndent(),
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            )
            .build()
        FrameworkSQLiteOpenHelperFactory().create(v1Config).use { helper ->
            helper.writableDatabase.close()
        }

        // Open with Room v2 using ONLY explicit MIGRATION_1_2 (no destructive migration).
        val migratedDb = Room.databaseBuilder(context, SmsAppDatabase::class.java, dbName)
            .addMigrations(SmsAppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals(1, migratedDb.scopedMoveRuleDao().getAllRules().size)
            val passbookEntries = migratedDb.passbookDao().getAllEntries()
            assertEquals(1, passbookEntries.size)
            assertEquals("SWIGGY", passbookEntries.first().merchantOrPayee)
            assertEquals(1_200_000L, passbookEntries.first().availableBalancePaise)
            assertEquals("UTR123456", passbookEntries.first().referenceId)

            migratedDb.reminderDao().upsert(
                ReminderEntity(
                    reminderId = "rem-1",
                    reminderType = ReminderType.BILL.name,
                    title = "Pay BESCOM Electricity Bill",
                    eventEpochMillis = 1_765_000_000_000L,
                    amountPaise = 245_000L,
                    referenceCode = "fp-bescom-1",
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = 1_764_900_000_000L,
                    updatedAtEpochMillis = 1_764_900_000_000L,
                ),
            )
        } finally {
            migratedDb.close()
        }

        // Reopen database and confirm reminder survives process restart.
        val reopenedDb = Room.databaseBuilder(context, SmsAppDatabase::class.java, dbName)
            .addMigrations(SmsAppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        try {
            val reminders = reopenedDb.reminderDao().getAllReminders()
            assertEquals(1, reminders.size)
            val persisted = reminders.first()
            assertNotNull(persisted)
            assertEquals("rem-1", persisted.reminderId)
            assertEquals("Pay BESCOM Electricity Bill", persisted.title)
            assertEquals(245_000L, persisted.amountPaise)
            assertEquals("fp-bescom-1", persisted.referenceCode)
        } finally {
            reopenedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
