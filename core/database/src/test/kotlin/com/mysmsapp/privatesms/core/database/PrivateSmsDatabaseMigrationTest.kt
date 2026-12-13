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
class PrivateSmsDatabaseMigrationTest {

    private val dbName = "migration_v1_to_v3_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `migrates v1 app_metadata database to consolidated v3 schema without data loss`() = runTest {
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
    fun `migrations preserve existing v1 app_metadata and create reminders and scheduled_message_parts without destructive fallback`() = runBlocking {
        assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val verificationDbName = "migration_1_3_verification.db"
        context.deleteDatabase(verificationDbName)

        // 1. Create a genuine v1 SQLite database matching schemas/.../1.json and seed app_metadata
        val v1Config = SupportSQLiteOpenHelper.Configuration.builder(context)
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

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            )
            .build()
        FrameworkSQLiteOpenHelperFactory().create(v1Config).use { helper ->
            helper.writableDatabase.close()
        }

        // 2. Open with Room PrivateSmsDatabase v3 using ONLY explicit migrations (no destructive migration)
        val migratedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, verificationDbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .build()

        try {
            // Verify v1 row survived intact
            migratedDb.openHelper.readableDatabase.query(
                "SELECT metadata_value FROM app_metadata WHERE metadata_key = 'schema_seed'",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("v1_preserved", cursor.getString(0))
            }

            // Verify v3 reminders + reminder_schedules CRUD
            val reminderId = "11111111-2222-4333-8444-555555555555"
            val scheduleId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
            migratedDb.reminderScheduleDao().upsertReminderWithSchedule(
                reminder = ReminderEntity(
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
                schedule = ReminderScheduleEntity(
                    scheduleId = scheduleId,
                    reminderId = reminderId,
                    triggerEpochMillis = 1_765_006_400_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = 1_765_000_000_000L,
                    updatedAtEpochMillis = 1_765_000_000_000L,
                ),
            )
            assertEquals(1, migratedDb.reminderScheduleDao().getPendingActiveSchedules().size)

            // Verify v3 scheduled_messages + scheduled_message_parts ledger CRUD
            val smsUuid = "22222222-3333-4444-8555-666666666666"
            val req0 = PendingIntentRequestCodes.forSmsSegment(smsUuid, 0)
            val req1 = PendingIntentRequestCodes.forSmsSegment(smsUuid, 1)
            migratedDb.scheduledMessageLedgerDao().upsertMessageWithParts(
                message = ScheduledMessageEntity(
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
                parts = listOf(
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

            val loaded = migratedDb.scheduledMessageLedgerDao().getMessageWithParts(smsUuid)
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

        val reopenedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, verificationDbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .build()
        try {
            val allReminders = reopenedDb.reminderDao().getAllReminders()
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
    fun `MIGRATION_3_4 adds nullable provider_message_uri without losing existing scheduled_messages rows`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val v3DbName = "migration_v3_to_v4_test.db"
        context.deleteDatabase(v3DbName)
        val dbFile = context.getDatabasePath(v3DbName)
        dbFile.parentFile?.mkdirs()

        val existingUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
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

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.close()
        helper.close()

        val migratedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, v3DbName)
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
        } finally {
            migratedDb.close()
            context.deleteDatabase(v3DbName)
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `MIGRATION_4_5 creates thread_triage_state without losing existing rows and persists flags across reopen`() = runTest {
        assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val v4DbName = "migration_v4_to_v5_test.db"
        context.deleteDatabase(v4DbName)

        val factory = FrameworkSQLiteOpenHelperFactory()
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(v4DbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(4) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            DatabaseMigrations.MIGRATION_1_2.migrate(db)
                            DatabaseMigrations.MIGRATION_2_3.migrate(db)
                            DatabaseMigrations.MIGRATION_3_4.migrate(db)
                            db.execSQL(
                                """
                                INSERT INTO `app_metadata` (
                                    `metadata_key`, `metadata_value`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                ) VALUES (
                                    'preserved_v4_key', 'preserved_v4_value', 1765000000000, 1765000000000
                                )
                                """.trimIndent(),
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.close()
        helper.close()

        val migratedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, v4DbName)
            .addMigrations(*DatabaseMigrations.allMigrations)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        try {
            val preserved = migratedDb.appMetadataDao().getByKey("preserved_v4_key")
            assertNotNull(preserved)
            assertEquals("preserved_v4_value", preserved!!.metadataValue)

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
        val reopenedDb = Room.databaseBuilder(context, PrivateSmsDatabase::class.java, v4DbName)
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
            context.deleteDatabase(v4DbName)
        }
    }
}
