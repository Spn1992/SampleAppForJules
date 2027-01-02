package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
import com.mysmsapp.privatesms.core.model.PendingIntentRequestCodes
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
@Suppress("LargeClass")
class PrivateSmsDatabaseMigrationTest {
    private val dbName = "migration_v1_to_v3_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `migrates v1 app_metadata database to consolidated v3 schema without data loss`() =
        runTest {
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

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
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

    @Test
    fun `migrations preserve existing v1 app_metadata and create reminders and scheduled_message_parts without destructive fallback`() =
        runBlocking {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val verificationDbName = "migration_1_3_verification.db"
            context.deleteDatabase(verificationDbName)

            // 1. Create a genuine v1 SQLite database matching schemas/.../1.json and seed app_metadata
            val v1Config =
                SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(verificationDbName)
                    .callback(
                        object : SupportSQLiteOpenHelper.Callback(1) {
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
                                db.execSQL(
                                    "INSERT INTO `app_metadata` VALUES ('schema_seed', 'v1_preserved', 1764000000000, 1764000000000)",
                                )
                            }

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build()
            FrameworkSQLiteOpenHelperFactory().create(v1Config).use { helper ->
                helper.writableDatabase.close()
            }

            // 2. Open with Room PrivateSmsDatabase v3 using ONLY explicit migrations (no destructive migration)
            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, verificationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .build()

            try {
                // Verify v1 row survived intact
                migratedDb.openHelper.readableDatabase
                    .query(
                        "SELECT metadata_value FROM app_metadata WHERE metadata_key = 'schema_seed'",
                    ).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals("v1_preserved", cursor.getString(0))
                    }

                // Verify v3 reminders + reminder_schedules CRUD
                val reminderId = "11111111-2222-4333-8444-555555555555"
                val scheduleId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
                migratedDb.reminderScheduleDao().upsertReminderWithSchedule(
                    reminder =
                        ReminderEntity(
                            reminderId = reminderId,
                            reminderType = ReminderType.TRAVEL.name,
                            title = "Shatabdi Express 12009",
                            providerName = "IRCTC",
                            eventEpochMillis = 1_765_010_000_000L,
                            referenceCode = "8421904412",
                            status = ReminderStatus.ACTIVE.name,
                            createdAtEpochMillis = 1_765_000_000_000L,
                            updatedAtEpochMillis = 1_765_000_000_000L,
                        ),
                    schedule =
                        ReminderScheduleEntity(
                            scheduleId = scheduleId,
                            reminderId = reminderId,
                            triggerEpochMillis = 1_765_006_400_000L,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = 1_765_000_000_000L,
                            updatedAtEpochMillis = 1_765_000_000_000L,
                        ),
                )
                assertEquals(1, migratedDb.reminderScheduleDao().getPendingActiveSchedulesWithReminderType().size)

                // Verify v3 scheduled_messages + scheduled_message_parts ledger CRUD
                val smsUuid = "22222222-3333-4444-8555-666666666666"
                val req0 = PendingIntentRequestCodes.forSmsSegment(smsUuid, 0)
                val req1 = PendingIntentRequestCodes.forSmsSegment(smsUuid, 1)
                migratedDb.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
                    message =
                        ScheduledMessageEntity(
                            scheduleUuid = smsUuid,
                            conversationId = 42L,
                            recipientAddress = "+919820144120",
                            recipientDisplayName = "Maa",
                            bodyText = "Part one text. Part two text.",
                            simLabel = "Airtel SIM 1",
                            scheduledForEpochMillis = 1_765_020_000_000L,
                            exactAlarmGranted = true,
                            state = ScheduledMessageState.SCHEDULED.name,
                            attemptCount = 0,
                            createdAtEpochMillis = 1_765_000_000_000L,
                            updatedAtEpochMillis = 1_765_000_000_000L,
                        ),
                    parts =
                        listOf(
                            ScheduledMessagePartEntity(
                                scheduleUuid = smsUuid,
                                partIndex = 0,
                                totalParts = 2,
                                charStartOffset = 0,
                                charEndOffset = 14,
                                state = ScheduledMessagePartState.QUEUED.name,
                                requestCode = req0,
                                attemptCount = 0,
                                createdAtEpochMillis = 1_765_000_000_000L,
                                updatedAtEpochMillis = 1_765_000_000_000L,
                            ),
                            ScheduledMessagePartEntity(
                                scheduleUuid = smsUuid,
                                partIndex = 1,
                                totalParts = 2,
                                charStartOffset = 14,
                                charEndOffset = 29,
                                state = ScheduledMessagePartState.QUEUED.name,
                                requestCode = req1,
                                attemptCount = 0,
                                createdAtEpochMillis = 1_765_000_000_000L,
                                updatedAtEpochMillis = 1_765_000_000_000L,
                            ),
                        ),
                )

                val loaded = migratedDb.scheduledMessageLedgerDao().getWithParts(smsUuid)
                assertNotNull(loaded)
                assertEquals(2, loaded!!.orderedParts.size)
                assertEquals(req0, loaded.orderedParts[0].requestCode)
                assertEquals(req1, loaded.orderedParts[1].requestCode)

                // Verify ReminderDao CRUD survives database reopen
                migratedDb.reminderDao().upsert(
                    ReminderEntity(
                        reminderId = "rem-dao-reopen-1",
                        reminderType = ReminderType.BILL.name,
                        title = "Pay BESCOM Electricity Bill",
                        eventEpochMillis = 1_765_030_000_000L,
                        amountPaise = 245_000L,
                        referenceCode = "fp-bescom-1",
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = 1_765_000_000_000L,
                        updatedAtEpochMillis = 1_765_000_000_000L,
                    ),
                )
            } finally {
                migratedDb.close()
            }

            val reopenedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, verificationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .build()
            try {
                val allReminders =
                    reopenedDb
                        .reminderScheduleDao()
                        .observeAllRemindersWithSchedules()
                        .first()
                        .map { it.reminder }
                val persisted = allReminders.firstOrNull { it.reminderId == "rem-dao-reopen-1" }
                assertNotNull(persisted)
                assertEquals("Pay BESCOM Electricity Bill", persisted!!.title)
                assertEquals(245_000L, persisted.amountPaise)
                assertEquals("fp-bescom-1", persisted.referenceCode)
            } finally {
                reopenedDb.close()
                context.deleteDatabase(verificationDbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_3_4 adds nullable provider_message_uri without losing existing scheduled_messages rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v3DbName = "migration_v3_to_v4_test.db"
            context.deleteDatabase(v3DbName)
            val dbFile = context.getDatabasePath(v3DbName)
            dbFile.parentFile?.mkdirs()

            val existingUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v3DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(3) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `scheduled_messages` (
                                            `schedule_uuid`, `conversation_id`, `recipient_address`, `recipient_display_name`,
                                            `body_text`, `sub_id`, `sim_label`, `scheduled_for_epoch_millis`,
                                            `exact_alarm_granted`, `state`, `attempt_count`,
                                            `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            '$existingUuid', 99, '+919820144120', 'Maa',
                                            'Reached safely', 1, 'Airtel SIM 1', 1765090000000,
                                            1, 'SCHEDULED', 0,
                                            1765000000000, 1765000000000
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v3DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val loaded = migratedDb.scheduledMessageLedgerDao().getWithParts(existingUuid)
                assertNotNull(loaded)
                assertEquals("Reached safely", loaded!!.message.bodyText)
                assertEquals(null, loaded.message.providerMessageUri)

                migratedDb.scheduledMessageLedgerDao().updateProviderMessageUri(
                    scheduleUuid = existingUuid,
                    providerMessageUri = "content://sms/42",
                    updatedAtEpochMillis = 1_765_091_000_000L,
                )
                val updated = migratedDb.scheduledMessageLedgerDao().getWithParts(existingUuid)
                assertEquals("content://sms/42", updated!!.message.providerMessageUri)

                // Verify v5 tables created cleanly during v3 -> v4 -> v5 upgrade
                migratedDb.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-1",
                        ruleType = BlockRuleType.HEADER.name,
                        pattern = "AD-SPAMMY",
                        normalizedPattern = "ad-spammy",
                        createdAtEpochMillis = 1_765_092_000_000L,
                        updatedAtEpochMillis = 1_765_092_000_000L,
                    ),
                )
                migratedDb.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "fld-1",
                        displayName = "Tax 2026",
                        normalizedName = "tax 2026",
                        createdAtEpochMillis = 1_765_092_000_000L,
                        updatedAtEpochMillis = 1_765_092_000_000L,
                    ),
                )
                migratedDb.recentSearchQueryDao().upsertQuery(
                    RecentSearchQueryEntity(
                        normalizedQuery = "hdfc otp",
                        queryText = "HDFC OTP",
                        lastUsedEpochMillis = 1_765_092_000_000L,
                    ),
                )

                assertEquals(1, migratedDb.blockRuleDao().getAllRules().size)
                assertEquals(
                    "Tax 2026",
                    migratedDb
                        .customFolderDao()
                        .getAllFolders()
                        .single()
                        .displayName,
                )
                assertEquals(
                    "HDFC OTP",
                    migratedDb
                        .recentSearchQueryDao()
                        .observeRecentQueries()
                        .first()
                        .single()
                        .queryText,
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(v3DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_4_5 preserves v4 data and creates block_rules, custom_folders, and recent_search_queries`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v4DbName = "migration_v4_to_v5_test.db"
            context.deleteDatabase(v4DbName)
            val dbFile = context.getDatabasePath(v4DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v4DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(4) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `app_metadata` (`metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`)
                                        VALUES ('v4_marker', 'preserved-v4-value', 1765000000000, 1765000000000)
                                        """.trimIndent(),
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
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v4DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                assertEquals("preserved-v4-value", migratedDb.appMetadataDao().getByKey("v4_marker")?.metadataValue)

                migratedDb.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-sender-1",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+919800001909",
                        normalizedPattern = "+919800001909",
                        createdAtEpochMillis = 1_765_100_000_000L,
                        updatedAtEpochMillis = 1_765_100_000_000L,
                    ),
                )
                migratedDb.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-prefix-1",
                        ruleType = BlockRuleType.PREFIX.name,
                        pattern = "140",
                        normalizedPattern = "140",
                        createdAtEpochMillis = 1_765_100_001_000L,
                        updatedAtEpochMillis = 1_765_100_001_000L,
                    ),
                )
                migratedDb.blockRuleDao().upsertRule(
                    BlockRuleEntity(
                        ruleId = "blk-keyword-1",
                        ruleType = BlockRuleType.KEYWORD.name,
                        pattern = "instant loan",
                        normalizedPattern = "instant loan",
                        createdAtEpochMillis = 1_765_100_002_000L,
                        updatedAtEpochMillis = 1_765_100_002_000L,
                    ),
                )
                assertEquals(3, migratedDb.blockRuleDao().getAllRules().size)

                migratedDb.customFolderDao().upsertFolder(
                    CustomFolderEntity(
                        folderId = "fld-tax",
                        displayName = "Tax 2026",
                        normalizedName = "tax 2026",
                        createdAtEpochMillis = 1_765_100_003_000L,
                        updatedAtEpochMillis = 1_765_100_003_000L,
                    ),
                )
                assertEquals("Tax 2026", migratedDb.customFolderDao().getByNormalizedName("tax 2026")?.displayName)

                migratedDb.recentSearchQueryDao().upsertQuery(
                    RecentSearchQueryEntity(
                        normalizedQuery = "metro rail",
                        queryText = "Metro Rail",
                        lastUsedEpochMillis = 1_765_100_004_000L,
                    ),
                )
                assertEquals(
                    1,
                    migratedDb
                        .recentSearchQueryDao()
                        .observeRecentQueries()
                        .first()
                        .size,
                )
                migratedDb.recentSearchQueryDao().clearAll()
                assertEquals(
                    0,
                    migratedDb
                        .recentSearchQueryDao()
                        .observeRecentQueries()
                        .first()
                        .size,
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(v4DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_5_6 adds starred_messages table without losing existing v5 rows`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v5DbName = "migration_v5_to_v6_test.db"
            context.deleteDatabase(v5DbName)
            val dbFile = context.getDatabasePath(v5DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v5DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(5) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `app_metadata` (`metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`)
                                        VALUES ('v5_seed', 'preserved_across_v6', 1765000000000, 1765000000000)
                                        """.trimIndent(),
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
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v5DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val seed = migratedDb.appMetadataDao().getByKey("v5_seed")
                assertNotNull(seed)
                assertEquals("preserved_across_v6", seed?.metadataValue)

                migratedDb.starredMessageDao().star(
                    StarredMessageEntity(
                        messageId = "sms:101",
                        starredAtEpochMillis = 1_765_099_000_000L,
                    ),
                )
                assertTrue(migratedDb.starredMessageDao().isStarred("sms:101"))
                assertEquals(listOf("sms:101"), migratedDb.starredMessageDao().getStarredMessageIds())

                migratedDb.starredMessageDao().unstar("sms:101")
                assertFalse(migratedDb.starredMessageDao().isStarred("sms:101"))
            } finally {
                migratedDb.close()
                context.deleteDatabase(v5DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_6_7 creates thread_triage_state without losing existing rows and persists flags across reopen`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v6DbName = "migration_v6_to_v7_test.db"
            context.deleteDatabase(v6DbName)
            val dbFile = context.getDatabasePath(v6DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v6DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(6) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `app_metadata` (
                                            `metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'preserved_v6_key', 'preserved_v6_value', 1765000000000, 1765000000000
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v6DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val preserved = migratedDb.appMetadataDao().getByKey("preserved_v6_key")
                assertNotNull(preserved)
                assertEquals("preserved_v6_value", preserved!!.metadataValue)

                val triageDao = migratedDb.threadTriageStateDao()
                triageDao.upsert(
                    ThreadTriageStateEntity(
                        threadKey = "42",
                        isPinned = true,
                        pinnedAtMillis = 1_765_100_000_000L,
                        isStarred = true,
                        isArchived = false,
                        updatedAtMillis = 1_765_100_000_000L,
                    ),
                )
                triageDao.upsert(
                    ThreadTriageStateEntity(
                        threadKey = "99",
                        isPinned = false,
                        pinnedAtMillis = 0L,
                        isStarred = false,
                        isArchived = true,
                        updatedAtMillis = 1_765_100_005_000L,
                    ),
                )
            } finally {
                migratedDb.close()
            }

            // Reopen database and verify triage flags survived process/DB restart
            val reopenedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v6DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val thread42 = reopenedDb.threadTriageStateDao().getByThreadKey("42")
                assertNotNull(thread42)
                assertTrue(thread42!!.isPinned)
                assertEquals(1_765_100_000_000L, thread42.pinnedAtMillis)
                assertTrue(thread42.isStarred)
                assertFalse(thread42.isArchived)

                val thread99 = reopenedDb.threadTriageStateDao().getByThreadKey("99")
                assertNotNull(thread99)
                assertFalse(thread99!!.isPinned)
                assertTrue(thread99.isArchived)

                // Verify SwipeGesturePreferencesStore persistence via AppMetadataDao
                val prefsStore = SwipeGesturePreferencesStore(reopenedDb.appMetadataDao())
                val defaults = prefsStore.getPreferences()
                assertEquals(com.mysmsapp.privatesms.core.model.InboxSwipeAction.MARK_READ_UNREAD, defaults.leftSwipeAction)
                assertEquals(com.mysmsapp.privatesms.core.model.InboxSwipeAction.MOVE_TO, defaults.rightSwipeAction)

                prefsStore.setLeftSwipeAction(com.mysmsapp.privatesms.core.model.InboxSwipeAction.ARCHIVE)
                prefsStore.setRightSwipeAction(com.mysmsapp.privatesms.core.model.InboxSwipeAction.STAR)
                val updatedPrefs = prefsStore.getPreferences()
                assertEquals(com.mysmsapp.privatesms.core.model.InboxSwipeAction.ARCHIVE, updatedPrefs.leftSwipeAction)
                assertEquals(com.mysmsapp.privatesms.core.model.InboxSwipeAction.STAR, updatedPrefs.rightSwipeAction)
            } finally {
                reopenedDb.close()
                context.deleteDatabase(v6DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_9_10 preserves v3 and v9 rows across all indexed tables and passes foreign_key_check`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()

            for (startVersion in listOf(3, 9)) {
                val testDbName = "migration_v${startVersion}_to_v10_test.db"
                context.deleteDatabase(testDbName)
                val dbFile = context.getDatabasePath(testDbName)
                dbFile.parentFile?.mkdirs()

                val factory = FrameworkSQLiteOpenHelperFactory()
                val helper =
                    factory.create(
                        SupportSQLiteOpenHelper.Configuration
                            .builder(context)
                            .name(testDbName)
                            .callback(
                                object : SupportSQLiteOpenHelper.Callback(startVersion) {
                                    override fun onCreate(db: SupportSQLiteDatabase) {
                                        DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                        DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                        if (startVersion >= 9) {
                                            DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                            DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                            DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                            DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                            DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                            DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                        }
                                        seedPreV10Rows(db)
                                    }

                                    override fun onUpgrade(
                                        db: SupportSQLiteDatabase,
                                        oldVersion: Int,
                                        newVersion: Int,
                                    ) = Unit
                                },
                            ).build(),
                    )
                helper.writableDatabase.close()
                helper.close()

                val migratedDb =
                    Room
                        .databaseBuilder(context, PrivateSmsDatabase::class.java, testDbName)
                        .addMigrations(*DatabaseMigrations.allMigrations)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
                        .build()
                try {
                    val sqliteDb = migratedDb.openHelper.readableDatabase

                    // Verify PRAGMA foreign_key_check returns zero violations
                    sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                        assertFalse(
                            "Expected zero foreign_key_check violations after v$startVersion -> v10 migration",
                            cursor.moveToFirst(),
                        )
                    }

                    // Verify superseded index was dropped and all new indexes exist
                    val existingIndexes = queryAllIndexNames(sqliteDb)
                    assertFalse(existingIndexes.contains("index_message_meta_storage_state"))
                    assertTrue(existingIndexes.contains("index_message_meta_storage_state_timestamp_millis"))
                    assertTrue(existingIndexes.contains("index_message_meta_timestamp_millis"))
                    assertTrue(existingIndexes.contains("index_sms_message_meta_timestampEpochMillis"))
                    assertTrue(existingIndexes.contains("index_sms_message_meta_senderAddress_timestampEpochMillis"))
                    assertTrue(existingIndexes.contains("idx_rem_sched_fired_reminder"))
                    assertTrue(
                        existingIndexes.contains(
                            "index_classification_audit_records_visibleInAllMessages_evaluatedAtEpochMs",
                        ),
                    )

                    // Verify message_meta rows survived intact
                    val allMetas =
                        migratedDb.vaultTrashDao().getMessagesByState(
                            com.mysmsapp.privatesms.core.model.MessageStorageState.PROVIDER_BACKED,
                        ) +
                            migratedDb.vaultTrashDao().getMessagesByState(
                                com.mysmsapp.privatesms.core.model.MessageStorageState.VAULT_OWNED,
                            ) +
                            migratedDb.vaultTrashDao().getMessagesByState(
                                com.mysmsapp.privatesms.core.model.MessageStorageState.TRASH_OWNED,
                            )
                    val sortedMetas = allMetas.sortedByDescending { it.timestampMillis }
                    assertEquals(2, sortedMetas.size)
                    assertEquals(2_000L, sortedMetas[0].timestampMillis)
                    assertEquals(1_000L, sortedMetas[1].timestampMillis)

                    // Verify sms_message_meta rows survived with case-insensitive COLLATE NOCASE lookup
                    val senderMessages = migratedDb.passbookDao().observeMessagesBySender("ad-hdfcbk-t").first()
                    assertEquals(2, senderMessages.size)
                    assertEquals(listOf("sms-pre-1", "sms-pre-2"), senderMessages.map { it.smsId })

                    // Verify financial_transactions RESTRICT FK child rows survived intact
                    val txns = migratedDb.passbookDao().getTransactionsSnapshot()
                    assertEquals(1, txns.size)
                    assertEquals("txn-pre-1", txns.single().id)
                    assertEquals("sms-pre-1", txns.single().sourceSmsId)

                    // Verify reminder_schedules rows survived intact
                    val pendingSchedules = migratedDb.reminderScheduleDao().getPendingActiveSchedulesWithReminderType()
                    assertEquals(1, pendingSchedules.size)
                    assertEquals("sched-pre-pending", pendingSchedules.single().schedule.scheduleId)

                    // Verify classification_audit_records rows survived intact
                    val reachable = migratedDb.classificationAuditDao().getAllReachableInAllMessages()
                    assertEquals(1, reachable.size)
                    assertEquals("sms-pre-1", reachable.single().messageId)
                } finally {
                    migratedDb.close()
                    context.deleteDatabase(testDbName)
                }
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_10_11 creates extracted_offers table, preserves v10 data, and cascades deletes from sms_message_meta`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "migration_10_11_test.db"
            context.deleteDatabase(dbName)

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(10) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    DatabaseMigrations.MIGRATION_9_10.migrate(db)
                                    seedPreV10Rows(db)
                                }

                                override fun onUpgrade(
                                    db: SupportSQLiteDatabase,
                                    oldVersion: Int,
                                    newVersion: Int,
                                ) = Unit
                            },
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                // Verify pre-v11 data survived intact
                assertEquals(2, migratedDb.passbookDao().countMessages())
                assertEquals(1, migratedDb.passbookDao().countTransactions())

                // Verify extracted_offers indexes exist
                val indexNames = queryAllIndexNames(migratedDb.openHelper.readableDatabase)
                assertTrue("index_extracted_offers_source_sms_id" in indexNames)
                assertTrue("index_extracted_offers_status_expiry_epoch_millis" in indexNames)
                assertTrue("index_extracted_offers_expiry_epoch_millis" in indexNames)
                assertTrue("index_extracted_offers_merchant_normalized" in indexNames)

                // Insert a promotional SMS and linked offer, then delete SMS to verify CASCADE delete
                migratedDb.passbookDao().upsertSmsMessages(
                    listOf(
                        SmsMessageMetaEntity(
                            smsId = "sms-promo-v11",
                            senderAddress = "VM-SWIGGY-P",
                            previewBody = "Flat Rs.150 off. Use code SWIGGY150.",
                            timestampEpochMillis = 5_000L,
                            simSlot = 0,
                            category = "PROMOTIONS",
                            createdAt = 5_000L,
                            updatedAt = 5_000L,
                        ),
                    ),
                )
                migratedDb.extractedOfferDao().insertAllIgnore(
                    listOf(
                        ExtractedOfferEntity(
                            offerId = "offer-v11-1",
                            sourceSmsId = "sms-promo-v11",
                            senderAddress = "VM-SWIGGY-P",
                            merchantNormalized = "swiggy",
                            merchantDisplayName = "Swiggy",
                            couponCode = "SWIGGY150",
                            discountSummary = "Flat ₹150 off",
                            expiryEpochMillis = 9_000_000L,
                            confidence = 0.95f,
                            status = ExtractedOfferStatus.ACTIVE,
                            sourceBodyPreview = "Flat Rs.150 off. Use code SWIGGY150.",
                            receivedAtEpochMillis = 5_000L,
                            createdAtEpochMillis = 5_000L,
                            updatedAtEpochMillis = 5_000L,
                        ),
                    ),
                )
                assertEquals(1, migratedDb.extractedOfferDao().countAll())

                // Deleting parent sms_message_meta row must cascade-delete extracted_offers row
                migratedDb.passbookDao().deleteSmsMessagesByIds(listOf("sms-promo-v11"))
                assertEquals(0, migratedDb.extractedOfferDao().countAll())
            } finally {
                migratedDb.close()
                context.deleteDatabase(dbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN on migrated v10 database uses targeted composite indexes with zero full table scans`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val planDbName = "explain_query_plan_v10_test.db"
            context.deleteDatabase(planDbName)

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(planDbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(9) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    seedPreV10Rows(db)
                                }

                                override fun onUpgrade(
                                    db: SupportSQLiteDatabase,
                                    oldVersion: Int,
                                    newVersion: Int,
                                ) = Unit
                            },
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, planDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val sqliteDb = migratedDb.openHelper.readableDatabase

                // 1. VaultTrashDao.observeMessagesByState / getMessagesByState
                val byStatePlan =
                    explainQueryPlan(
                        sqliteDb,
                        "SELECT * FROM message_meta WHERE storage_state = 'PROVIDER_BACKED' ORDER BY timestamp_millis DESC",
                    )
                assertTrue(
                    "Expected composite index search for observeMessagesByState, got: $byStatePlan",
                    byStatePlan.contains(
                        "SEARCH message_meta USING INDEX index_message_meta_storage_state_timestamp_millis (storage_state=?)",
                    ),
                )
                assertFalse(
                    "Unexpected temp B-tree sort for observeMessagesByState: $byStatePlan",
                    byStatePlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )

                // 2. VaultTrashDao.getAllMessageMetas
                val allMetasPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "SELECT * FROM message_meta ORDER BY timestamp_millis DESC",
                    )
                assertTrue(
                    "Expected index scan for getAllMessageMetas, got: $allMetasPlan",
                    allMetasPlan.contains("SCAN message_meta USING INDEX index_message_meta_timestamp_millis"),
                )
                assertFalse(
                    "Unexpected temp B-tree sort for getAllMessageMetas: $allMetasPlan",
                    allMetasPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )

                // 4. PassbookDao.observeMessagesBySender
                val senderPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "SELECT * FROM sms_message_meta WHERE senderAddress = 'AD-HDFCBK-T' COLLATE NOCASE ORDER BY timestampEpochMillis ASC",
                    )
                assertTrue(
                    "Expected composite index search for observeMessagesBySender, got: $senderPlan",
                    senderPlan.contains(
                        "SEARCH sms_message_meta USING INDEX index_sms_message_meta_senderAddress_timestampEpochMillis (senderAddress=?)",
                    ),
                )
                assertFalse(
                    "Unexpected full table scan for observeMessagesBySender: $senderPlan",
                    Regex("""\bSCAN sms_message_meta\b(?! USING)""").containsMatchIn(senderPlan),
                )
                assertFalse(
                    "Unexpected temp B-tree sort for observeMessagesBySender: $senderPlan",
                    senderPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )

                // 5. ClassificationAuditDao.getAllReachableInAllMessages
                val reachablePlan =
                    explainQueryPlan(
                        sqliteDb,
                        "SELECT * FROM classification_audit_records WHERE visibleInAllMessages = 1 ORDER BY evaluatedAtEpochMs DESC",
                    )
                assertTrue(
                    "Expected composite index search for getAllReachableInAllMessages, got: $reachablePlan",
                    reachablePlan.contains(
                        "SEARCH classification_audit_records USING INDEX index_classification_audit_records_visibleInAllMessages_evaluatedAtEpochMs (visibleInAllMessages=?)",
                    ),
                )
                assertFalse(
                    "Unexpected full table scan for getAllReachableInAllMessages: $reachablePlan",
                    Regex("""\bSCAN classification_audit_records\b(?! USING)""").containsMatchIn(reachablePlan),
                )
                assertFalse(
                    "Unexpected temp B-tree sort for getAllReachableInAllMessages: $reachablePlan",
                    reachablePlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )

                // 6. ReminderScheduleDao.getPendingActiveSchedules
                val pendingSchedulesPlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT rs.* FROM reminder_schedules rs
                        INNER JOIN reminders r ON r.reminder_id = rs.reminder_id
                        WHERE r.status = 'ACTIVE' AND rs.fired_at_epoch_millis IS NULL
                        ORDER BY COALESCE(rs.snoozed_until_millis, rs.trigger_epoch_millis) ASC
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected idx_rem_sched_fired_reminder search for getPendingActiveSchedules, got: $pendingSchedulesPlan",
                    Regex(
                        """SEARCH (?:reminder_schedules AS )?rs USING INDEX idx_rem_sched_fired_reminder \(fired_at_epoch_millis=\?\)""",
                    ).containsMatchIn(pendingSchedulesPlan),
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(planDbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `migrates populated v12 database to v13 with MIGRATION_12_13 preserving all rows and creating all 5 indexes`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v12DbName = "migration_v12_to_v13_test.db"
            context.deleteDatabase(v12DbName)

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v12DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(12) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    DatabaseMigrations.MIGRATION_9_10.migrate(db)
                                    DatabaseMigrations.MIGRATION_10_11.migrate(db)
                                    DatabaseMigrations.MIGRATION_11_12.migrate(db)
                                    seedPreV10Rows(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `financial_accounts` (
                                            `accountId`, `institution`, `displayName`, `accountKind`, `last4`,
                                            `reportedBalancePaise`, `availableCreditLimitPaise`, `cycleUpiSpendPaise`,
                                            `lastSmsTimestampMillis`, `lastSmsId`, `createdAt`, `updatedAt`
                                        ) VALUES (
                                            'bank_hdfc_1234', 'HDFC Bank', 'HDFC Bank ··1234', 'BANK_ACCOUNT', '1234',
                                            500000, NULL, 0, 1000, 'sms-pre-1', 1000, 1000
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `smart_reminders` (
                                            `reminderId`, `sourceSmsId`, `linkedTransactionId`, `title`, `provider`,
                                            `amountPaise`, `dueAtEpochMillis`, `umnOrMandateRef`, `accountLast4`,
                                            `state`, `createdAt`, `updatedAt`
                                        ) VALUES (
                                            'rem-v12-1', 'sms-pre-1', 'txn-pre-1', 'AutoPay Swiggy', 'Swiggy',
                                            45000, 2000, 'UMN123', '1234', 'OPEN', 1000, 1000
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `suppression_tombstone` (
                                            `message_meta_id`, `protocol`, `suppressed_provider_id`,
                                            `suppressed_provider_uri`, `envelope_fingerprint`, `ownership_state`,
                                            `created_at_millis`
                                        ) VALUES (
                                            2, 'SMS', 999, 'content://sms/999', 'fp-999', 'VAULT_OWNED', 2000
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v12DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                // Verify all v12 rows survived migration intact
                assertEquals(2, migratedDb.passbookDao().countMessages())
                assertEquals(1, migratedDb.passbookDao().countAccounts())
                assertEquals(1, migratedDb.passbookDao().countTransactions())
                assertEquals(1, migratedDb.passbookDao().countReminders())
                assertEquals(listOf("sms:999"), migratedDb.passbookDao().getAllSuppressedPassbookSmsIds())
                assertEquals(listOf("sms-pre-1"), migratedDb.passbookDao().getFinancialEligibleMessagesSnapshot().map { it.smsId })

                // Verify sqlite_master contains all 5 new v13 indexes
                val indexNames = queryAllIndexNames(migratedDb.openHelper.readableDatabase)
                val expectedV13Indexes =
                    listOf(
                        "index_classification_audit_records_passbookEligible_phishingFlagged_messageId",
                        "index_financial_transactions_pairedSourceSmsId",
                        "index_financial_transactions_accountId",
                        "index_smart_reminders_sourceSmsId",
                        "index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id",
                    )
                for (expected in expectedV13Indexes) {
                    assertTrue("Missing expected v13 index $expected in sqlite_master", expected in indexNames)
                }
            } finally {
                migratedDb.close()
                context.deleteDatabase(v12DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN on schema v13 verifies index seeks across all 7 PassbookDao queries`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                seedPreV10Rows(sqliteDb)
                sqliteDb.execSQL(
                    """
                    INSERT INTO `financial_accounts` (
                        `accountId`, `institution`, `displayName`, `accountKind`, `last4`,
                        `reportedBalancePaise`, `availableCreditLimitPaise`, `cycleUpiSpendPaise`,
                        `lastSmsTimestampMillis`, `lastSmsId`, `createdAt`, `updatedAt`
                    ) VALUES (
                        'bank_hdfc_1234', 'HDFC Bank', 'HDFC Bank ··1234', 'BANK_ACCOUNT', '1234',
                        500000, NULL, 0, 1000, 'sms-pre-1', 1000, 1000
                    )
                    """.trimIndent(),
                )

                // 1. getFinancialEligibleMessagesSnapshot & getFinancialEligibleMessagesByIds
                val eligiblePlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT m.* FROM classification_audit_records AS a
                        CROSS JOIN sms_message_meta AS m ON m.smsId = a.messageId
                        WHERE a.passbookEligible = 1 AND a.phishingFlagged = 0
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected covering index seek on classification_audit_records, got: $eligiblePlan",
                    eligiblePlan.contains("index_classification_audit_records_passbookEligible_phishingFlagged_messageId"),
                )
                assertFalse("Must not full-scan sms_message_meta, got: $eligiblePlan", eligiblePlan.contains("SCAN sms_message_meta"))
                assertFalse(
                    "Must not USE TEMP B-TREE FOR ORDER BY on getFinancialEligibleMessagesSnapshot, got: $eligiblePlan",
                    eligiblePlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )

                val eligibleByIdsPlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT m.* FROM sms_message_meta AS m
                        INNER JOIN classification_audit_records AS a
                            ON a.messageId = m.smsId
                        WHERE m.smsId IN ('sms-pre-1', 'sms-pre-2')
                          AND a.passbookEligible = 1
                          AND a.phishingFlagged = 0
                          AND ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                        """.trimIndent(),
                    )
                assertFalse(
                    "Must not full-scan sms_message_meta on getFinancialEligibleMessagesByIds, got: $eligibleByIdsPlan",
                    eligibleByIdsPlan.contains("SCAN sms_message_meta"),
                )
                assertFalse(
                    "Must not USE TEMP B-TREE FOR ORDER BY on getFinancialEligibleMessagesByIds, got: $eligibleByIdsPlan",
                    eligibleByIdsPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )
                assertTrue(
                    "Expected CORRELATED SCALAR SUBQUERY on getFinancialEligibleMessagesByIds, got: $eligibleByIdsPlan",
                    eligibleByIdsPlan.contains("CORRELATED SCALAR SUBQUERY"),
                )
                assertTrue(
                    "Expected covering-index three-column seek on suppression_tombstone, got: $eligibleByIdsPlan",
                    eligibleByIdsPlan.contains(
                        "USING COVERING INDEX index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id " +
                            "(ownership_state=? AND protocol=? AND suppressed_provider_id=?)",
                    ),
                )
                assertFalse(
                    "Must not materialize LIST SUBQUERY on getFinancialEligibleMessagesByIds, got: $eligibleByIdsPlan",
                    eligibleByIdsPlan.contains("LIST SUBQUERY"),
                )

                val quarantineCandidatesPlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT m.smsId, m.senderAddress, m.previewBody, m.timestampEpochMillis, m.category, m.simSlot
                        FROM sms_message_meta AS m
                        WHERE ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                        ORDER BY m.timestampEpochMillis DESC
                        LIMIT 250
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected CORRELATED SCALAR SUBQUERY on observeRecentQuarantineCandidates, got: $quarantineCandidatesPlan",
                    quarantineCandidatesPlan.contains("CORRELATED SCALAR SUBQUERY"),
                )
                assertTrue(
                    "Expected covering-index three-column seek on observeRecentQuarantineCandidates, got: $quarantineCandidatesPlan",
                    quarantineCandidatesPlan.contains(
                        "USING COVERING INDEX index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id " +
                            "(ownership_state=? AND protocol=? AND suppressed_provider_id=?)",
                    ),
                )
                assertFalse(
                    "Must not materialize LIST SUBQUERY on observeRecentQuarantineCandidates, got: $quarantineCandidatesPlan",
                    quarantineCandidatesPlan.contains("LIST SUBQUERY"),
                )

                // 2. deleteRemindersByDirectSourceSmsIds
                val remDirectPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM smart_reminders WHERE sourceSmsId IN ('sms-pre-1')",
                    )
                assertTrue(
                    "Expected index_smart_reminders_sourceSmsId seek, got: $remDirectPlan",
                    remDirectPlan.contains("index_smart_reminders_sourceSmsId"),
                )

                // 3. deleteRemindersByTransactionSourceSmsIds & PairedSourceSmsIds
                val remTxnPrimaryPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM smart_reminders WHERE linkedTransactionId IN (SELECT id FROM financial_transactions WHERE sourceSmsId IN ('sms-pre-1'))",
                    )
                assertFalse(
                    "Must not SCAN financial_transactions, got: $remTxnPrimaryPlan",
                    remTxnPrimaryPlan.contains("SCAN financial_transactions"),
                )
                val remTxnPairedPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM smart_reminders WHERE linkedTransactionId IN (SELECT id FROM financial_transactions WHERE pairedSourceSmsId IN ('sms-pre-1'))",
                    )
                assertTrue(
                    "Expected index_financial_transactions_pairedSourceSmsId seek, got: $remTxnPairedPlan",
                    remTxnPairedPlan.contains("index_financial_transactions_pairedSourceSmsId"),
                )
                assertFalse(
                    "Must not SCAN financial_transactions, got: $remTxnPairedPlan",
                    remTxnPairedPlan.contains("SCAN financial_transactions"),
                )

                // 4. deleteUserOverridesByPrimarySourceSmsIds & PairedSourceSmsIds
                val ovPrimaryPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM user_transaction_overrides WHERE transactionId IN (SELECT id FROM financial_transactions WHERE sourceSmsId IN ('sms-pre-1'))",
                    )
                assertFalse(
                    "Must not SCAN financial_transactions, got: $ovPrimaryPlan",
                    ovPrimaryPlan.contains("SCAN financial_transactions"),
                )
                val ovPairedPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM user_transaction_overrides WHERE transactionId IN (SELECT id FROM financial_transactions WHERE pairedSourceSmsId IN ('sms-pre-1'))",
                    )
                assertTrue(
                    "Expected index_financial_transactions_pairedSourceSmsId seek, got: $ovPairedPlan",
                    ovPairedPlan.contains("index_financial_transactions_pairedSourceSmsId"),
                )

                // 5. deleteTransactionsByPrimarySourceSmsIds & PairedSourceSmsIds
                val txnPrimaryPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM financial_transactions WHERE sourceSmsId IN ('sms-pre-1')",
                    )
                assertTrue(
                    "Expected index_financial_transactions_sourceSmsId seek, got: $txnPrimaryPlan",
                    txnPrimaryPlan.contains("index_financial_transactions_sourceSmsId"),
                )
                val txnPairedPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "DELETE FROM financial_transactions WHERE pairedSourceSmsId IN ('sms-pre-1')",
                    )
                assertTrue(
                    "Expected index_financial_transactions_pairedSourceSmsId seek, got: $txnPairedPlan",
                    txnPairedPlan.contains("index_financial_transactions_pairedSourceSmsId"),
                )

                // 6. getAllSuppressedPassbookSmsIds & getHiddenSuppressedSmsIds
                val suppressedPlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT CASE protocol WHEN 'SMS' THEN 'sms:' || suppressed_provider_id WHEN 'MMS' THEN 'mms:' || suppressed_provider_id END
                        FROM suppression_tombstone
                        WHERE ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected covering index seek on suppression_tombstone, got: $suppressedPlan",
                    suppressedPlan.contains("index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id"),
                )
                assertFalse(
                    "Must not SCAN suppression_tombstone, got: $suppressedPlan",
                    suppressedPlan.contains("SCAN suppression_tombstone"),
                )

                // 7. deleteOrphanedAccounts
                val orphanPlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        DELETE FROM financial_accounts
                        WHERE NOT EXISTS (
                            SELECT 1 FROM financial_transactions AS t
                            WHERE t.accountId = financial_accounts.accountId
                        )
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected index_financial_transactions_accountId probe, got: $orphanPlan",
                    orphanPlan.contains("index_financial_transactions_accountId"),
                )
                assertFalse("Must not USE TEMP B-TREE FOR DISTINCT, got: $orphanPlan", orphanPlan.contains("USE TEMP B-TREE FOR DISTINCT"))
                assertFalse("Must not SCAN financial_transactions, got: $orphanPlan", orphanPlan.contains("SCAN financial_transactions"))
            } finally {
                db.close()
            }
        }

    @Test
    fun `migrates v13 to v14 adding Wave AB1 indexes and verifies EXPLAIN QUERY PLAN avoids full scans`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val sqliteDb = db.openHelper.writableDatabase
                val indexNames = queryAllIndexNames(sqliteDb)
                val expectedWaveAb1Indexes =
                    listOf(
                        "index_message_meta_storage_state_origin_before_trash",
                        "index_message_meta_storage_state_purge_eligible_at_millis",
                        "index_vaulted_thread_rule_normalized_address_key",
                        "index_extracted_offers_expiry_epoch_millis_received_at_epoch_millis",
                        "index_extracted_offers_received_at_epoch_millis",
                    )
                expectedWaveAb1Indexes.forEach { expectedIndex ->
                    assertTrue(
                        "Expected Wave AB1 index $expectedIndex in $indexNames",
                        indexNames.contains(expectedIndex),
                    )
                }

                DatabaseMigrations.MIGRATION_13_14.migrate(sqliteDb)
                sqliteDb.query("PRAGMA foreign_key_check").use { cursor ->
                    assertFalse("Foreign key check must return zero violations", cursor.moveToFirst())
                }

                assertWaveAb1VaultQueryPlans(sqliteDb)
                assertWaveAb1OfferQueryPlans(sqliteDb)
            } finally {
                db.close()
            }
        }

    private fun assertWaveAb1VaultQueryPlans(sqliteDb: SupportSQLiteDatabase) {
        val hasVaultPlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT EXISTS(
                    SELECT 1 FROM message_meta WHERE storage_state = 'VAULT_OWNED' LIMIT 1
                ) OR EXISTS(
                    SELECT 1 FROM message_meta
                    WHERE storage_state = 'TRASH_OWNED' AND origin_before_trash = 'VAULT_OWNED'
                    LIMIT 1
                )
                """.trimIndent(),
            )
        assertTrue(
            "Expected index_message_meta_storage_state_origin_before_trash, got: $hasVaultPlan",
            hasVaultPlan.contains("index_message_meta_storage_state_origin_before_trash"),
        )
        assertFalse("Must not SCAN message_meta, got: $hasVaultPlan", hasVaultPlan.contains("SCAN message_meta"))

        val threadStatePlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT EXISTS(
                    SELECT 1 FROM message_meta
                    WHERE thread_id = 42 AND storage_state = 'VAULT_OWNED'
                    LIMIT 1
                )
                """.trimIndent(),
            )
        assertTrue(
            "Expected {thread_id, storage_state} composite index, got: $threadStatePlan",
            threadStatePlan.contains("index_message_meta_thread_id_storage_state") ||
                threadStatePlan.contains("index_message_meta_storage_state_thread_id"),
        )
        assertFalse("Must not SCAN message_meta, got: $threadStatePlan", threadStatePlan.contains("SCAN message_meta"))

        val expiredTrashPlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT * FROM message_meta
                WHERE storage_state = 'TRASH_OWNED'
                  AND purge_eligible_at_millis IS NOT NULL
                  AND purge_eligible_at_millis <= 1765000000000
                ORDER BY purge_eligible_at_millis ASC
                """.trimIndent(),
            )
        assertTrue(
            "Expected index_message_meta_storage_state_purge_eligible_at_millis, got: $expiredTrashPlan",
            expiredTrashPlan.contains("index_message_meta_storage_state_purge_eligible_at_millis"),
        )
        assertFalse("Must not SCAN message_meta, got: $expiredTrashPlan", expiredTrashPlan.contains("SCAN message_meta"))
    }

    private fun assertWaveAb1OfferQueryPlans(sqliteDb: SupportSQLiteDatabase) {
        val vaultedAddrPlan =
            explainQueryPlan(
                sqliteDb,
                "SELECT * FROM vaulted_thread_rule WHERE normalized_address_key = '+919820144120' LIMIT 1",
            )
        assertTrue(
            "Expected index_vaulted_thread_rule_normalized_address_key, got: $vaultedAddrPlan",
            vaultedAddrPlan.contains("index_vaulted_thread_rule_normalized_address_key"),
        )
        assertFalse("Must not SCAN vaulted_thread_rule, got: $vaultedAddrPlan", vaultedAddrPlan.contains("SCAN vaulted_thread_rule"))
        val offersUnionPlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT * FROM (
                    SELECT * FROM extracted_offers
                    WHERE expiry_epoch_millis IS NOT NULL
                    ORDER BY expiry_epoch_millis ASC, received_at_epoch_millis DESC
                )
                UNION ALL
                SELECT * FROM (
                    SELECT * FROM extracted_offers
                    WHERE expiry_epoch_millis IS NULL
                    ORDER BY received_at_epoch_millis DESC
                )
                LIMIT 500
                """.trimIndent(),
            )
        assertTrue(
            "Expected index_extracted_offers_expiry_epoch_millis_received_at_epoch_millis, got: $offersUnionPlan",
            offersUnionPlan.contains("index_extracted_offers_expiry_epoch_millis_received_at_epoch_millis"),
        )
        assertFalse(
            "Must not USE TEMP B-TREE FOR ORDER BY on extracted_offers, got: $offersUnionPlan",
            offersUnionPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
        )

        val recentOffersPlan =
            explainQueryPlan(
                sqliteDb,
                "SELECT * FROM extracted_offers ORDER BY received_at_epoch_millis DESC LIMIT 50",
            )
        assertTrue(
            "Expected index_extracted_offers_received_at_epoch_millis, got: $recentOffersPlan",
            recentOffersPlan.contains("index_extracted_offers_received_at_epoch_millis"),
        )
        assertFalse(
            "Must not USE TEMP B-TREE FOR ORDER BY on recent offers, got: $recentOffersPlan",
            recentOffersPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
        )
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_15_16 upgrades v15 non-destructively, creates trusted_senders and composite index, and backfills offer categories`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v15DbName = "migration_v15_to_v16_test.db"
            context.deleteDatabase(v15DbName)
            val dbFile = context.getDatabasePath(v15DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v15DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(15) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    DatabaseMigrations.MIGRATION_9_10.migrate(db)
                                    DatabaseMigrations.MIGRATION_10_11.migrate(db)
                                    DatabaseMigrations.MIGRATION_11_12.migrate(db)
                                    DatabaseMigrations.MIGRATION_12_13.migrate(db)
                                    DatabaseMigrations.MIGRATION_13_14.migrate(db)
                                    DatabaseMigrations.MIGRATION_14_15.migrate(db)
                                    seedPreV10Rows(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `extracted_offers` (
                                            `offer_id`, `source_sms_id`, `sender_address`, `merchant_normalized`,
                                            `merchant_display_name`, `coupon_code`, `discount_summary`, `expiry_epoch_millis`,
                                            `confidence`, `status`, `source_body_preview`, `received_at_epoch_millis`,
                                            `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES
                                            ('off-v15-swiggy', 'sms-pre-1', 'VM-SWIGGY-P', 'swiggy', 'Swiggy', 'SWIG100', 'Rs 100 off', 1770000000000, 0.95, 'ACTIVE', 'Swiggy promo', 1000, 1000, 1000),
                                            ('off-v15-myntra', 'sms-pre-2', 'AD-MYNTRA-P', 'myntra', 'Myntra', 'MYN20', '20% off', 1770000000000, 0.95, 'ACTIVE', 'Myntra promo', 2000, 2000, 2000),
                                            ('off-v15-unknown', 'sms-pre-2', 'AD-LOCAL-P', 'local_mart', 'Local Mart', 'LOC5', '5% off', NULL, 0.80, 'ACTIVE', 'Local promo', 2000, 2000, 2000)
                                        """.trimIndent(),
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
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v15DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                // 1. Existing v15 rows survive and extracted_offers categories are backfilled
                val swiggy = migratedDb.extractedOfferDao().getById("off-v15-swiggy")!!
                assertEquals(ExtractedOfferCategory.FOOD, swiggy.category)
                assertFalse(swiggy.isSaved)
                assertEquals(null, swiggy.savedAtEpochMillis)

                val myntra = migratedDb.extractedOfferDao().getById("off-v15-myntra")!!
                assertEquals(ExtractedOfferCategory.SHOPPING, myntra.category)

                val unknown = migratedDb.extractedOfferDao().getById("off-v15-unknown")!!
                assertEquals(ExtractedOfferCategory.OTHER, unknown.category)

                // 2. Verify all new v16 indexes exist
                val sqliteDb = migratedDb.openHelper.writableDatabase
                val indexNames = queryAllIndexNames(sqliteDb)
                assertTrue(indexNames.contains("index_message_meta_storage_state_message_meta_id"))
                assertTrue(indexNames.contains("index_trusted_senders_normalized_address"))
                assertTrue(indexNames.contains("index_trusted_senders_created_at_epoch_millis"))
                assertTrue(indexNames.contains("index_extracted_offers_category"))
                assertTrue(indexNames.contains("index_extracted_offers_is_saved_saved_at_epoch_millis"))

                // 3. Verify trusted_senders CRUD works on migrated DB
                migratedDb.trustedSenderDao().upsert(
                    TrustedSenderEntity(
                        trustedId = "ts-1",
                        displayAddress = "+91 98201 44120",
                        normalizedAddress = "+919820144120",
                        note = "Family",
                        createdAtEpochMillis = 1_770_000_000_000L,
                        updatedAtEpochMillis = 1_770_000_000_000L,
                    ),
                )
                assertTrue(migratedDb.trustedSenderDao().existsByNormalizedAddress("+919820144120"))

                // 4. EXPLAIN QUERY PLAN assertions for composite (storage_state, message_meta_id) index
                assertWaveAr1MessageMetaQueryPlans(sqliteDb)
            } finally {
                migratedDb.close()
                context.deleteDatabase(v15DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_16_17 creates conversation_notification_preferences without losing existing v16 rows`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v16DbName = "migration_v16_to_v17_test.db"
            context.deleteDatabase(v16DbName)
            val dbFile = context.getDatabasePath(v16DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v16DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(16) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    DatabaseMigrations.MIGRATION_9_10.migrate(db)
                                    DatabaseMigrations.MIGRATION_10_11.migrate(db)
                                    DatabaseMigrations.MIGRATION_11_12.migrate(db)
                                    DatabaseMigrations.MIGRATION_12_13.migrate(db)
                                    DatabaseMigrations.MIGRATION_13_14.migrate(db)
                                    DatabaseMigrations.MIGRATION_14_15.migrate(db)
                                    DatabaseMigrations.MIGRATION_15_16.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `app_metadata` (
                                            `metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'v16_seed', 'preserved_across_v17', 1770000000000, 1770000000000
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v16DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                // 1. Existing v16 data survives intact
                val seed = migratedDb.appMetadataDao().getByKey("v16_seed")
                assertNotNull(seed)
                assertEquals("preserved_across_v17", seed!!.metadataValue)

                // 2. Verify v17 table indexes exist
                val indexNames = queryAllIndexNames(migratedDb.openHelper.writableDatabase)
                assertTrue(indexNames.contains("index_conversation_notification_preferences_is_muted"))
                assertTrue(indexNames.contains("index_conversation_notification_preferences_alert_level"))
                assertTrue(indexNames.contains("index_conversation_notification_preferences_updated_at_epoch_millis"))

                // 3. Verify CRUD on conversation_notification_preferences
                val dao = migratedDb.conversationNotificationPreferenceDao()
                dao.upsert(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:42",
                        alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                        isMuted = false,
                        soundUri = "content://media/internal/audio/media/10",
                        vibrationEnabled = true,
                        bypassDnd = true,
                        customChannelId = "thread_custom_0123456789abcdef",
                        updatedAtEpochMillis = 1_771_000_000_000L,
                    ),
                )
                val loaded = dao.getByThreadKey("thread:42")
                assertNotNull(loaded)
                assertEquals(ConversationAlertLevel.HIGH_PRIORITY, loaded!!.resolvedAlertLevel())
                assertTrue(loaded.hasCustomChannelOverrides())
                assertTrue(loaded.bypassDnd)
            } finally {
                migratedDb.close()
                context.deleteDatabase(v16DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_17_18 adds deal_url to extracted_offers without losing existing v17 rows`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v17DbName = "migration_v17_to_v18_test.db"
            context.deleteDatabase(v17DbName)
            val dbFile = context.getDatabasePath(v17DbName)
            dbFile.parentFile?.mkdirs()

            val factory = FrameworkSQLiteOpenHelperFactory()
            val helper =
                factory.create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(v17DbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(17) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.MIGRATION_1_2.migrate(db)
                                    DatabaseMigrations.MIGRATION_2_3.migrate(db)
                                    DatabaseMigrations.MIGRATION_3_4.migrate(db)
                                    DatabaseMigrations.MIGRATION_4_5.migrate(db)
                                    DatabaseMigrations.MIGRATION_5_6.migrate(db)
                                    DatabaseMigrations.MIGRATION_6_7.migrate(db)
                                    DatabaseMigrations.MIGRATION_7_8.migrate(db)
                                    DatabaseMigrations.MIGRATION_8_9.migrate(db)
                                    DatabaseMigrations.MIGRATION_9_10.migrate(db)
                                    DatabaseMigrations.MIGRATION_10_11.migrate(db)
                                    DatabaseMigrations.MIGRATION_11_12.migrate(db)
                                    DatabaseMigrations.MIGRATION_12_13.migrate(db)
                                    DatabaseMigrations.MIGRATION_13_14.migrate(db)
                                    DatabaseMigrations.MIGRATION_14_15.migrate(db)
                                    DatabaseMigrations.MIGRATION_15_16.migrate(db)
                                    DatabaseMigrations.MIGRATION_16_17.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `sms_message_meta` (
                                            `smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`,
                                            `simSlot`, `category`, `createdAt`, `updatedAt`
                                        ) VALUES (
                                            'sms-v17-offer-1', 'VM-SWIGGY-P', 'Use SWIGGY150 at https://swiggy.com/deals',
                                            1771000000000, 0, 'PROMOTIONS', 1771000000000, 1771000000000
                                        )
                                        """.trimIndent(),
                                    )
                                    db.execSQL(
                                        """
                                        INSERT INTO `extracted_offers` (
                                            `offer_id`, `source_sms_id`, `sender_address`, `merchant_normalized`,
                                            `merchant_display_name`, `coupon_code`, `discount_summary`,
                                            `expiry_epoch_millis`, `confidence`, `status`, `source_body_preview`,
                                            `received_at_epoch_millis`, `created_at_epoch_millis`,
                                            `updated_at_epoch_millis`, `category`, `is_saved`, `saved_at_epoch_millis`
                                        ) VALUES (
                                            'offer-v17-1', 'sms-v17-offer-1', 'VM-SWIGGY-P', 'swiggy',
                                            'Swiggy', 'SWIGGY150', 'Flat Rs.150 off',
                                            NULL, 0.95, 'ACTIVE', 'Use SWIGGY150 at https://swiggy.com/deals',
                                            1771000000000, 1771000000000, 1771000000000, 'FOOD', 0, NULL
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
                        ).build(),
                )
            helper.writableDatabase.close()
            helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v17DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val preserved = migratedDb.extractedOfferDao().getById("offer-v17-1")
                assertNotNull(preserved)
                assertEquals("Swiggy", preserved!!.merchantDisplayName)
                assertEquals("SWIGGY150", preserved.couponCode)
                assertEquals(null, preserved.dealUrl)

                migratedDb.passbookDao().upsertSmsMessages(
                    listOf(
                        SmsMessageMetaEntity(
                            smsId = "sms-v18-offer-2",
                            senderAddress = "AD-MYNTRA-P",
                            previewBody = "20% off on Myntra",
                            timestampEpochMillis = 1_771_100_000_000L,
                            simSlot = 0,
                            category = "PROMOTIONS",
                            createdAt = 1_771_100_000_000L,
                            updatedAt = 1_771_100_000_000L,
                        ),
                    ),
                )
                migratedDb.extractedOfferDao().upsertAll(
                    listOf(
                        ExtractedOfferEntity(
                            offerId = "offer-v18-2",
                            sourceSmsId = "sms-v18-offer-2",
                            senderAddress = "AD-MYNTRA-P",
                            merchantNormalized = "myntra",
                            merchantDisplayName = "Myntra",
                            couponCode = "MYNTRA20",
                            discountSummary = "20% off",
                            expiryEpochMillis = null,
                            confidence = 0.96f,
                            status = ExtractedOfferStatus.ACTIVE,
                            sourceBodyPreview = "20% off on Myntra",
                            receivedAtEpochMillis = 1_771_100_000_000L,
                            createdAtEpochMillis = 1_771_100_000_000L,
                            updatedAtEpochMillis = 1_771_100_000_000L,
                            dealUrl = "https://www.myntra.com/deals/sale",
                        ),
                    ),
                )
                val inserted = migratedDb.extractedOfferDao().getById("offer-v18-2")
                assertNotNull(inserted)
                assertEquals("https://www.myntra.com/deals/sale", inserted!!.dealUrl)
            } finally {
                migratedDb.close()
                context.deleteDatabase(v17DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_22_23 creates composite indexes idempotently and eliminates temp B-tree sorts on all four hot queries`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "migration_v22_to_v23_test.db"
            context.deleteDatabase(dbName)

            val helper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(22) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.allMigrations
                                        .filter { it.endVersion <= 22 }
                                        .forEach { it.migrate(db) }
                                    db.execSQL(
                                        """
                                        INSERT INTO `message_meta` (
                                            `message_meta_id`, `thread_id`, `address`, `protocol`, `provider_message_id`,
                                            `storage_state`, `origin_before_trash`, `timestamp_millis`, `is_read`,
                                            `display_title`, `preview_summary`, `attachment_count`, `mms_photo_count`,
                                            `trashed_at_millis`, `purge_eligible_at_millis`, `created_at_millis`,
                                            `updated_at_millis`, `subscription_id`, `sim_slot`
                                        ) VALUES
                                            (1, 10, 'AD-BANK-T', 'SMS', 1001, 'TRASH_OWNED', 'PROVIDER_BACKED', 1000, 1, 'Bank Trash', 'Body', 0, 0, 5000, 9000, 1000, 1000, 1, 0),
                                            (2, 11, '+15550001111', 'SMS', 1002, 'VAULT_OWNED', NULL, 2000, 1, 'Vault Note', 'Secret', 0, 0, NULL, NULL, 2000, 2000, 1, 0)
                                        """.trimIndent(),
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
            helper.writableDatabase.use { v22Db ->
                // Verify idempotency: running MIGRATION_22_23 twice must succeed cleanly.
                DatabaseMigrations.MIGRATION_22_23.migrate(v22Db)
                DatabaseMigrations.MIGRATION_22_23.migrate(v22Db)
            }
            helper.close()

            // Re-test full Room migration path from a fresh v22 database as well.
            context.deleteDatabase(dbName)
            val freshV22Helper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(22) {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    DatabaseMigrations.allMigrations
                                        .filter { it.endVersion <= 22 }
                                        .forEach { it.migrate(db) }
                                }

                                override fun onUpgrade(
                                    db: SupportSQLiteDatabase,
                                    oldVersion: Int,
                                    newVersion: Int,
                                ) = Unit
                            },
                        ).build(),
                )
            freshV22Helper.writableDatabase.close()
            freshV22Helper.close()

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                val sqliteDb = migratedDb.openHelper.readableDatabase
                val indexNames = queryAllIndexNames(sqliteDb)
                assertTrue(
                    "Expected index_message_meta_storage_state_trashed_at_millis_timestamp_millis, found: $indexNames",
                    "index_message_meta_storage_state_trashed_at_millis_timestamp_millis" in indexNames,
                )
                assertTrue(
                    "Expected index_message_meta_protocol_provider_message_id_storage_state, found: $indexNames",
                    "index_message_meta_protocol_provider_message_id_storage_state" in indexNames,
                )

                // 1. VaultTrashDao.observeLatestNonVaultTrashLeadCandidates
                val nonVaultTrashLeadPlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT display_title, protocol, effective_trash_timestamp FROM (
                            SELECT display_title, protocol, trashed_at_millis AS effective_trash_timestamp
                            FROM message_meta
                            WHERE storage_state = 'TRASH_OWNED'
                              AND trashed_at_millis IS NOT NULL
                              AND (origin_before_trash IS NULL OR origin_before_trash != 'VAULT_OWNED')
                            ORDER BY trashed_at_millis DESC
                            LIMIT 1
                        )
                        UNION ALL
                        SELECT display_title, protocol, effective_trash_timestamp FROM (
                            SELECT display_title, protocol, timestamp_millis AS effective_trash_timestamp
                            FROM message_meta
                            WHERE storage_state = 'TRASH_OWNED'
                              AND trashed_at_millis IS NULL
                              AND (origin_before_trash IS NULL OR origin_before_trash != 'VAULT_OWNED')
                            ORDER BY timestamp_millis DESC
                            LIMIT 1
                        )
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected trash-lead composite index in observeLatestNonVaultTrashLeadCandidates, got: $nonVaultTrashLeadPlan",
                    nonVaultTrashLeadPlan.contains("index_message_meta_storage_state_trashed_at_millis_timestamp_millis"),
                )
                assertFalse(
                    "Unexpected temp B-tree sort in observeLatestNonVaultTrashLeadCandidates: $nonVaultTrashLeadPlan",
                    nonVaultTrashLeadPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )
                assertFalse(
                    "Unexpected full table scan in observeLatestNonVaultTrashLeadCandidates: $nonVaultTrashLeadPlan",
                    Regex("""\bSCAN message_meta\b(?! USING)""").containsMatchIn(nonVaultTrashLeadPlan),
                )

                // 2. VaultTrashDao.observeLatestTrashLeadCandidates
                val trashLeadPlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT display_title, protocol, effective_trash_timestamp FROM (
                            SELECT display_title, protocol, trashed_at_millis AS effective_trash_timestamp
                            FROM message_meta
                            WHERE storage_state = 'TRASH_OWNED'
                              AND trashed_at_millis IS NOT NULL
                            ORDER BY trashed_at_millis DESC
                            LIMIT 1
                        )
                        UNION ALL
                        SELECT display_title, protocol, effective_trash_timestamp FROM (
                            SELECT display_title, protocol, timestamp_millis AS effective_trash_timestamp
                            FROM message_meta
                            WHERE storage_state = 'TRASH_OWNED'
                              AND trashed_at_millis IS NULL
                            ORDER BY timestamp_millis DESC
                            LIMIT 1
                        )
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected trash-lead composite index in observeLatestTrashLeadCandidates, got: $trashLeadPlan",
                    trashLeadPlan.contains("index_message_meta_storage_state_trashed_at_millis_timestamp_millis"),
                )
                assertFalse(
                    "Unexpected temp B-tree sort in observeLatestTrashLeadCandidates: $trashLeadPlan",
                    trashLeadPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )
                assertFalse(
                    "Unexpected full table scan in observeLatestTrashLeadCandidates: $trashLeadPlan",
                    Regex("""\bSCAN message_meta\b(?! USING)""").containsMatchIn(trashLeadPlan),
                )

                // 4. ReminderScheduleDao.getPendingActiveSchedulesWithReminderTypeUnsorted
                val pendingActivePlan =
                    explainQueryPlan(
                        sqliteDb,
                        """
                        SELECT rs.*, r.reminder_type AS reminder_type
                        FROM reminder_schedules rs
                        INNER JOIN reminders r ON r.reminder_id = rs.reminder_id
                        WHERE r.status = 'ACTIVE'
                          AND rs.fired_at_epoch_millis IS NULL
                          AND (
                            r.source_message_id IS NULL
                            OR (
                                NOT EXISTS (
                                    SELECT 1 FROM suppression_tombstone st
                                    WHERE st.protocol = 'SMS'
                                      AND st.suppressed_provider_id = r.source_message_id
                                      AND st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                                )
                                AND NOT EXISTS (
                                    SELECT 1 FROM message_meta mm
                                    WHERE mm.protocol = 'SMS'
                                      AND mm.provider_message_id = r.source_message_id
                                      AND mm.storage_state != 'PROVIDER_BACKED'
                                )
                            )
                          )
                        """.trimIndent(),
                    )
                assertTrue(
                    "Expected covering index lookup on message_meta in getPendingActiveSchedulesWithReminderTypeUnsorted, got: $pendingActivePlan",
                    pendingActivePlan.contains(
                        "USING COVERING INDEX index_message_meta_protocol_provider_message_id_storage_state",
                    ),
                )
                assertFalse(
                    "Unexpected temp B-tree sort in getPendingActiveSchedulesWithReminderTypeUnsorted: $pendingActivePlan",
                    pendingActivePlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )
                assertFalse(
                    "Unexpected full table scan on message_meta in getPendingActiveSchedulesWithReminderTypeUnsorted: $pendingActivePlan",
                    Regex("""\bSCAN message_meta\b(?! USING)""").containsMatchIn(pendingActivePlan),
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(dbName)
            }
        }

    @Test
    fun `migrates v25 database to v26 adding passbook sort indexes without data loss`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val v25DbName = "migration_v25_to_v26_test.db"
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(v25DbName)
            seedVersion25DatabaseForMigrationTest(context, v25DbName)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v25DbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val sqliteDb = migratedDb.openHelper.writableDatabase
                val indexes = queryAllIndexNames(sqliteDb)
                assertTrue(
                    "Expected index_financial_accounts_accountKind_displayName in $indexes",
                    "index_financial_accounts_accountKind_displayName" in indexes,
                )
                assertTrue(
                    "Expected index_smart_reminders_dueAtEpochMillis in $indexes",
                    "index_smart_reminders_dueAtEpochMillis" in indexes,
                )

                val accounts = migratedDb.passbookDao().observeAccounts().first()
                assertEquals(1, accounts.size)
                assertEquals("bank_hdfc_1234", accounts.first().accountId)
                assertEquals(1500000L, accounts.first().reportedBalancePaise)

                val reminders = migratedDb.passbookDao().observeReminders().first()
                assertEquals(1, reminders.size)
                assertEquals("rem_v25_1", reminders.first().reminderId)
                assertEquals(64900L, reminders.first().amountPaise)

                // Verify idempotency: running MIGRATION_25_26 again must not fail
                DatabaseMigrations.MIGRATION_25_26.migrate(sqliteDb)

                val accountsPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC",
                    )
                assertFalse(
                    "observeAccounts must not use temp B-tree sort: $accountsPlan",
                    accountsPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )

                val remindersPlan =
                    explainQueryPlan(
                        sqliteDb,
                        "SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC",
                    )
                assertFalse(
                    "observeReminders must not use temp B-tree sort: $remindersPlan",
                    remindersPlan.contains("USE TEMP B-TREE FOR ORDER BY"),
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(v25DbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_80_81 adds status-expiry-received composite index on extracted_offers idempotently`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            val v80DbName = "migration_v80_to_v81_test.db"
            context.deleteDatabase(v80DbName)
            val dbFile = context.getDatabasePath(v80DbName)
            dbFile.parentFile?.mkdirs()

            val pre81Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 80 }
            val v80Config =
                SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(v80DbName)
                    .callback(
                        object : SupportSQLiteOpenHelper.Callback(80) {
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
                                pre81Migrations.forEach { it.migrate(db) }
                                db.execSQL(
                                    """
                                    INSERT INTO `sms_message_meta` (
                                        `smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`,
                                        `simSlot`, `category`, `createdAt`, `updatedAt`
                                    ) VALUES (
                                        'sms:v80-1', 'VM-SWIGGY-P', 'Use SWIG50 for Rs 50 off',
                                        1765000000000, 0, 'Promotions', 1765000000000, 1765000000000
                                    )
                                    """.trimIndent(),
                                )
                                db.execSQL(
                                    """
                                    INSERT INTO `extracted_offers` (
                                        `offer_id`, `source_sms_id`, `sender_address`, `merchant_normalized`,
                                        `merchant_display_name`, `coupon_code`, `discount_summary`,
                                        `expiry_epoch_millis`, `confidence`, `status`, `source_body_preview`,
                                        `received_at_epoch_millis`, `created_at_epoch_millis`,
                                        `updated_at_epoch_millis`, `category`, `is_saved`, `saved_at_epoch_millis`,
                                        `deal_url`, `source_thread_id`, `normalized_sender_key`
                                    ) VALUES (
                                        'off-v80-1', 'sms:v80-1', 'VM-SWIGGY-P', 'swiggy',
                                        'Swiggy', 'SWIG50', 'Rs 50 off',
                                        1765090000000, 0.95, 'ACTIVE', 'Use SWIG50 for Rs 50 off',
                                        1765000000000, 1765000000000, 1765000000000, 'FOOD', 0, NULL,
                                        NULL, 10, 'vm-swiggy-p'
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
            FrameworkSQLiteOpenHelperFactory().create(v80Config).use { helper ->
                helper.writableDatabase.close()
            }

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, v80DbName)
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

                val indexes = queryAllIndexNames(sqliteDb)
                assertTrue(
                    "Expected new composite index on extracted_offers in $indexes",
                    "index_extracted_offers_status_expiry_epoch_millis_received_at_epoch_millis" in indexes,
                )
                assertTrue(
                    "Expected legacy index_extracted_offers_status_expiry_epoch_millis preserved in $indexes",
                    "index_extracted_offers_status_expiry_epoch_millis" in indexes,
                )

                val preserved = migratedDb.extractedOfferDao().getById("off-v80-1")
                assertNotNull(preserved)
                assertEquals("SWIG50", preserved!!.couponCode)

                // Re-running MIGRATION_80_81 must be idempotent and preserve existing rows.
                DatabaseMigrations.MIGRATION_80_81.migrate(sqliteDb)
                assertNotNull(migratedDb.extractedOfferDao().getById("off-v80-1"))
            } finally {
                migratedDb.close()
                context.deleteDatabase(v80DbName)
            }
        }

    private fun seedVersion25DatabaseForMigrationTest(
        context: Context,
        v25DbName: String,
    ) {
        val pre26Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 25 }
        val v25Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(v25DbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(25) {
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
                            pre26Migrations.forEach { it.migrate(db) }
                            db.execSQL(
                                """
                                INSERT INTO `financial_accounts` (
                                    `accountId`, `institution`, `displayName`, `accountKind`, `last4`,
                                    `reportedBalancePaise`, `availableCreditLimitPaise`, `cycleUpiSpendPaise`,
                                    `lastSmsTimestampMillis`, `lastSmsId`, `createdAt`, `updatedAt`
                                ) VALUES (
                                    'bank_hdfc_1234', 'HDFC Bank', 'HDFC Savings', 'BANK_ACCOUNT', '1234',
                                    1500000, NULL, 0, 1730000000000, 'sms_v25_1', 1730000000000, 1730000000000
                                )
                                """.trimIndent(),
                            )
                            db.execSQL(
                                """
                                INSERT INTO `smart_reminders` (
                                    `reminderId`, `sourceSmsId`, `linkedTransactionId`, `title`, `provider`,
                                    `amountPaise`, `dueAtEpochMillis`, `umnOrMandateRef`, `accountLast4`,
                                    `state`, `createdAt`, `updatedAt`
                                ) VALUES (
                                    'rem_v25_1', 'sms_v25_1', 'txn_v25_1', 'Netflix AutoPay', 'Netflix',
                                    64900, 1732000000000, 'umn_v25_1', '1234',
                                    'ACTIVE', 1730000000000, 1730000000000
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
        FrameworkSQLiteOpenHelperFactory().create(v25Config).use { helper ->
            helper.writableDatabase.close()
        }
    }

    private fun assertWaveAr1MessageMetaQueryPlans(sqliteDb: SupportSQLiteDatabase) {
        val providerQueries =
            listOf(
                "SELECT * FROM message_meta WHERE storage_state = 'PROVIDER_BACKED' AND message_meta_id > 0 ORDER BY message_meta_id ASC LIMIT 100",
                "SELECT message_meta_id, protocol, provider_message_id FROM message_meta WHERE storage_state = 'PROVIDER_BACKED' AND message_meta_id > 0 ORDER BY message_meta_id ASC LIMIT 100",
                "SELECT message_meta_id, address, display_title FROM message_meta WHERE storage_state = 'PROVIDER_BACKED' AND message_meta_id > 0 ORDER BY message_meta_id ASC LIMIT 100",
                "SELECT message_meta_id, protocol, provider_message_id, subscription_id, sim_slot FROM message_meta WHERE storage_state = 'PROVIDER_BACKED' AND provider_message_id IS NOT NULL AND (subscription_id IS NULL OR sim_slot IS NULL) AND message_meta_id > 0 ORDER BY message_meta_id ASC LIMIT 100",
            )
        for (sql in providerQueries) {
            val plan = explainQueryPlan(sqliteDb, sql)
            assertTrue(
                "Expected index_message_meta_storage_state_message_meta_id, got: $plan",
                plan.contains("index_message_meta_storage_state_message_meta_id"),
            )
            assertFalse("Must not USE TEMP B-TREE FOR ORDER BY, got: $plan", plan.contains("USE TEMP B-TREE FOR ORDER BY"))
        }

        val hiddenUnionPlan =
            explainQueryPlan(
                sqliteDb,
                """
                SELECT * FROM (
                    SELECT * FROM (
                        SELECT * FROM message_meta
                        WHERE storage_state = 'VAULT_OWNED' AND message_meta_id > 0
                        ORDER BY message_meta_id ASC
                        LIMIT 100
                    )
                    UNION ALL
                    SELECT * FROM (
                        SELECT * FROM message_meta
                        WHERE storage_state = 'TRASH_OWNED' AND message_meta_id > 0
                        ORDER BY message_meta_id ASC
                        LIMIT 100
                    )
                )
                ORDER BY message_meta_id ASC
                LIMIT 100
                """.trimIndent(),
            )
        assertTrue(
            "Expected index_message_meta_storage_state_message_meta_id in UNION ALL hidden page plan, got: $hiddenUnionPlan",
            hiddenUnionPlan.contains("index_message_meta_storage_state_message_meta_id"),
        )
        assertFalse("Must not SCAN message_meta in hidden page plan, got: $hiddenUnionPlan", hiddenUnionPlan.contains("SCAN message_meta"))
    }

    private fun seedPreV10Rows(db: SupportSQLiteDatabase) {
        seedPreV10MessagesAndPassbook(db)
        seedPreV10RemindersAndAudit(db)
    }

    private fun seedPreV10MessagesAndPassbook(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            INSERT INTO `message_meta` (
                `thread_id`, `address`, `protocol`, `provider_message_id`, `storage_state`,
                `origin_before_trash`, `timestamp_millis`, `is_read`, `display_title`,
                `preview_summary`, `attachment_count`, `mms_photo_count`, `trashed_at_millis`,
                `purge_eligible_at_millis`, `created_at_millis`, `updated_at_millis`
            ) VALUES
                (10, 'AD-HDFCBK-T', 'SMS', 101, 'PROVIDER_BACKED', NULL, 1000, 1, 'HDFC', 'Debited 100', 0, 0, NULL, NULL, 1000, 1000),
                (11, '+919820144120', 'SMS', NULL, 'VAULT_OWNED', NULL, 2000, 1, 'Private', 'Secret', 0, 0, NULL, NULL, 2000, 2000)
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `sms_message_meta` (
                `smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`,
                `simSlot`, `category`, `createdAt`, `updatedAt`
            ) VALUES
                ('sms-pre-1', 'AD-HDFCBK-T', 'INR 450 debited', 1000, 0, 'Transactions', 1000, 1000),
                ('sms-pre-2', 'ad-hdfcbk-t', 'INR 900 debited', 2000, 0, 'Transactions', 2000, 2000)
            """.trimIndent(),
        )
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
                'txn-pre-1', 'sms-pre-1', NULL, 'bank_hdfc_1234', NULL,
                'HDFC Bank', 'BANK_ACCOUNT', '1234', NULL, 'POSTED_EXPENSE',
                'NONE', NULL, NULL, NULL,
                NULL, 'SWIGGY', 'swiggy', 'Swiggy', 45000,
                NULL, NULL, 1000,
                'UPI', 'DEBIT', NULL, NULL,
                0.95, 0, 1000, 1000
            )
            """.trimIndent(),
        )
    }

    private fun seedPreV10RemindersAndAudit(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            INSERT INTO `reminders` (
                `reminder_id`, `source_message_id`, `reminder_type`, `title`, `provider_name`,
                `event_epoch_millis`, `amount_paise`, `reference_code`, `status`,
                `recurrence_rule`, `created_at_epoch_millis`, `updated_at_epoch_millis`
            ) VALUES (
                'rem-pre-1', 101, 'BILL', 'Electricity Bill', 'BESCOM',
                1765030000000, 245000, 'ref-1', 'ACTIVE',
                NULL, 1765000000000, 1765000000000
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `reminder_schedules` (
                `schedule_id`, `reminder_id`, `trigger_epoch_millis`, `exact_alarm_granted`,
                `fired_at_epoch_millis`, `fired_in_direct_boot`, `snoozed_until_millis`,
                `created_at_epoch_millis`, `updated_at_epoch_millis`
            ) VALUES
                ('sched-pre-pending', 'rem-pre-1', 1765020000000, 1, NULL, 0, NULL, 1765000000000, 1765000000000),
                ('sched-pre-fired', 'rem-pre-1', 1765010000000, 1, 1765010001000, 0, NULL, 1765000000000, 1765000000000)
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `classification_audit_records` (
                `messageId`, `category`, `customFolderName`, `labelsCsv`, `transactionScore`,
                `promotionScore`, `confidence`, `traiSuffix`, `traiPriorWeight`, `winningRuleId`,
                `rulePackVersion`, `normalizedTemplateHash`, `phishingFlagged`, `passbookEligible`,
                `visibleInAllMessages`, `evaluatedAtEpochMs`
            ) VALUES
                ('sms-pre-1', 'Transactions', NULL, 'DEBIT', 0.9, 0.1, 0.95, 'T', 1.0, 'rule-1', 'v1', 'hash-1', 0, 1, 1, 2000),
                ('sms-pre-hidden', 'Personal', NULL, '', 0.1, 0.1, 0.8, '', 0.0, 'rule-2', 'v1', 'hash-2', 0, 0, 0, 3000)
            """.trimIndent(),
        )
    }

    private fun queryAllIndexNames(db: SupportSQLiteDatabase): Set<String> {
        val names = mutableSetOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { cursor ->
            while (cursor.moveToNext()) {
                names += cursor.getString(0)
            }
        }
        return names
    }

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val details = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailCol = cursor.getColumnIndex("detail")
            val index = if (detailCol >= 0) detailCol else cursor.columnCount - 1
            while (cursor.moveToNext()) {
                details +=
                    cursor
                        .getString(index)
                        .replace("SEARCH TABLE ", "SEARCH ")
                        .replace("SCAN TABLE ", "SCAN ")
            }
        }
        return details.joinToString(separator = " | ")
    }
}
