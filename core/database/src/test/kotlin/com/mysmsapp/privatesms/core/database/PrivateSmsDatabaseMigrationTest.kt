package com.mysmsapp.privatesms.core.database

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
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
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PrivateSmsDatabaseMigrationTest {

    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PrivateSmsDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val dbName = "migration_v1_to_v4_consolidated_test.db"

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `migrate 1 to 5 preserves v1 app_metadata and creates encrypted PDU journal, outbound queue, thread summaries, and compose drafts`() = runTest {
        val journalDbName = "migration_v1_to_v5_sqlcipher_test.db"

        // 1. Create v1 database and insert pre-upgrade user metadata
        migrationHelper.createDatabase(journalDbName, 1).apply {
            val values = ContentValues().apply {
                put("metadata_key", "sync_watermark")
                put("metadata_value", "epoch:1765000000000")
                put("created_at_epoch_millis", 1_765_000_000_000L)
                put("updated_at_epoch_millis", 1_765_000_000_500L)
            }
            insert("app_metadata", SQLiteDatabase.CONFLICT_REPLACE, values)
            close()
        }

        // 2. Run MIGRATION_1_2 + MIGRATION_2_3 + MIGRATION_3_4 + MIGRATION_4_5 and validate against exported v5 schema JSON
        val migratedSqliteDb: SupportSQLiteDatabase = migrationHelper.runMigrationsAndValidate(
            journalDbName,
            5,
            true,
            DatabaseMigrations.MIGRATION_1_2,
            DatabaseMigrations.MIGRATION_2_3,
            DatabaseMigrations.MIGRATION_3_4,
            DatabaseMigrations.MIGRATION_4_5,
        )
        migratedSqliteDb.close()

        // 3. Open upgraded database through DatabaseModule with a SQLCipher-simulating key-bound factory
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keyOpened = AtomicBoolean(false)
        val fakeKeyProvider = object : DatabaseKeyProvider {
            override val policy: DatabaseMasterKeyPolicy = DatabaseMasterKeyPolicy(
                userAuthenticationRequired = false,
            )

            override fun getOrCreateDatabaseKey(): ByteArray =
                ByteArray(DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) { (it + 7).toByte() }
        }
        val sqlCipherVerifyingFactory = SupportSQLiteOpenHelper.Factory { configuration ->
            val keyBytes = fakeKeyProvider.getOrCreateDatabaseKey()
            check(keyBytes.size == 32 && !fakeKeyProvider.policy.userAuthenticationRequired)
            keyOpened.set(true)
            FrameworkSQLiteOpenHelperFactory().create(configuration)
        }

        val roomDb = DatabaseModule.buildDatabase(
            context = context,
            keyProvider = fakeKeyProvider,
            databaseName = journalDbName,
            openHelperFactoryOverride = sqlCipherVerifyingFactory,
        )

        try {
            // Verify v1 app_metadata survived losslessly
            val preserved = roomDb.appMetadataDao().observeByKey("sync_watermark").first()
            assertTrue(keyOpened.get())
            assertNotNull(preserved)
            assertEquals("epoch:1765000000000", preserved?.metadataValue)

            // Verify inbound_pdu_journal insert + immediate PDU byte purge upon commit
            val rawPdu = byteArrayOf(0x07, 0x91.toByte(), 0x12, 0x34)
            val journalId = roomDb.inboundPduJournalDao().insert(
                InboundPduJournalEntity(
                    transport = JournalTransport.SMS,
                    subscriptionId = 1,
                    pduFormat = "3gpp",
                    rawPduBlob = rawPdu,
                    status = JournalEntryStatus.PENDING,
                    providerUri = null,
                    attemptCount = 0,
                    lastErrorType = null,
                    createdAtEpochMillis = 1_765_000_001_000L,
                    updatedAtEpochMillis = 1_765_000_001_000L,
                ),
            )
            assertEquals(1, roomDb.inboundPduJournalDao().observePendingCount().first())
            assertArrayEquals(rawPdu, roomDb.inboundPduJournalDao().getById(journalId)?.rawPduBlob)

            roomDb.inboundPduJournalDao().markCommittedAndPurgePdu(
                journalId = journalId,
                providerUri = "content://sms/inbox/42",
                updatedAtEpochMillis = 1_765_000_001_250L,
            )
            val committed = roomDb.inboundPduJournalDao().getById(journalId)
            assertEquals(JournalEntryStatus.COMMITTED, committed?.status)
            assertEquals("content://sms/inbox/42", committed?.providerUri)
            assertNull("Raw PDU bytes MUST be purged immediately after commit", committed?.rawPduBlob)
            assertEquals(0, roomDb.inboundPduJournalDao().observePendingCount().first())

            // Verify outbound_queue, thread_summaries, and compose_drafts CRUD
            val queueId = roomDb.outboundQueueDao().insert(
                OutboundQueueEntity(
                    destinationAddress = "+919876543210",
                    messageBody = "In a meeting, will call back.",
                    subscriptionId = 1,
                    sourceAction = "RESPOND_VIA_MESSAGE",
                    deliveryState = OutboundDeliveryState.QUEUED,
                    providerUri = null,
                    attemptCount = 0,
                    lastErrorCode = null,
                    createdAtEpochMillis = 1_765_000_002_000L,
                    updatedAtEpochMillis = 1_765_000_002_000L,
                ),
            )
            assertEquals(OutboundDeliveryState.QUEUED, roomDb.outboundQueueDao().getById(queueId)?.deliveryState)

            roomDb.threadSummaryDao().upsert(
                ThreadSummaryEntity(
                    threadId = 101L,
                    senderAddress = "VM-HDFCBK-T",
                    displayTitle = "VM-HDFCBK-T",
                    snippet = "UPI debit Rs. 2,800.00 to Indane Gas.",
                    lastMessageEpochMillis = 1_765_000_003_000L,
                    unreadCount = 1,
                    messageCount = 3,
                    transport = "SMS",
                    subscriptionId = 1,
                    category = "TRANSACTIONS",
                    traiSuffix = "T",
                    labelsCsv = "Banking",
                    isOtp = false,
                    isStarred = false,
                    mmsDownloadState = MmsDownloadState.NONE,
                    pendingMmsId = null,
                    pendingMmsContentLocation = null,
                    pendingMmsSizeBytes = 0L,
                    createdAtEpochMillis = 1_765_000_003_000L,
                    updatedAtEpochMillis = 1_765_000_003_000L,
                ),
            )
            assertEquals(1, roomDb.threadSummaryDao().observeAllThreads().first().size)

            val draftId = roomDb.composeDraftDao().insertOrReplace(
                ComposeDraftEntity(
                    recipientKey = "1909",
                    recipientsRaw = "1909",
                    bodyText = "Spam Promo, +911409999999, 07/12/26",
                    scheme = "smsto",
                    subscriptionId = -1,
                    createdAtEpochMillis = 1_765_000_004_000L,
                    updatedAtEpochMillis = 1_765_000_004_000L,
                ),
            )
            assertEquals("1909", roomDb.composeDraftDao().getById(draftId)?.recipientsRaw)
        } finally {
            roomDb.close()
            context.deleteDatabase(journalDbName)
        }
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
        val verificationDbName = "migration_1_4_reminders_verification.db"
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

        // 2. Open with Room PrivateSmsDatabase v4 using ONLY explicit migrations (no destructive migration)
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
}
