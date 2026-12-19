package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CoreDatabaseLoopFindingsRegressionTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `Finding 1 - vaulted and trashed SMS reminders are excluded from reminder queries and purged by source ID`() =
        runTest {
            val now = 1_765_000_000_000L
            val reminderDao = db.reminderScheduleDao()
            val legacyReminderDao = db.reminderDao()
            val vaultDao = db.vaultTrashDao()

            // Seed 3 reminders: sms 101 (normal), sms 102 (vaulted), sms 103 (trashed)
            listOf(
                Triple("rem-101", 101L, "sched-101"),
                Triple("rem-102", 102L, "sched-102"),
                Triple("rem-103", 103L, "sched-103"),
            ).forEach { (remId, smsId, schedId) ->
                reminderDao.upsertReminderWithSchedule(
                    reminder =
                        ReminderEntity(
                            reminderId = remId,
                            sourceMessageId = smsId,
                            reminderType = ReminderType.BILL.name,
                            title = "Bill $smsId",
                            eventEpochMillis = now + 86_400_000L,
                            status = ReminderStatus.ACTIVE.name,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    schedule =
                        ReminderScheduleEntity(
                            scheduleId = schedId,
                            reminderId = remId,
                            triggerEpochMillis = now + 3_600_000L,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                )
            }

            // Mark 102 as VAULT_OWNED via suppression tombstone and 103 as TRASH_OWNED via message_meta
            val vaultedMetaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 102L,
                        threadId = 10L,
                        address = "+919800001102",
                        displayTitle = "Vaulted sender",
                        timestampMillis = now,
                        isRead = true,
                        storageState = MessageStorageState.VAULT_OWNED,
                        previewSummary = "Vaulted",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            vaultDao.upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultedMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 102L,
                    suppressedProviderUri = "content://sms/102",
                    envelopeFingerprint = "fp-102",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 103L,
                    threadId = 11L,
                    address = "+919800001103",
                    displayTitle = "Trashed sender",
                    timestampMillis = now,
                    isRead = true,
                    storageState = MessageStorageState.TRASH_OWNED,
                    previewSummary = "Trashed",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )

            // Verify suppressed source IDs lookup
            val suppressedIds = reminderDao.getSuppressedSourceMessageIds(listOf(101L, 102L, 103L)).toSet()
            assertEquals(setOf(102L, 103L), suppressedIds)

            // Verify all ReminderScheduleDao read paths filter out 102 and 103
            val allObserved = reminderDao.observeAllRemindersWithSchedules().first()
            assertEquals(listOf("rem-101"), allObserved.map { it.reminder.reminderId })

            val nonDismissed = reminderDao.observeNonDismissedRemindersWithSchedules().first()
            assertEquals(listOf("rem-101"), nonDismissed.map { it.reminder.reminderId })

            assertNotNull(reminderDao.getReminderWithSchedules("rem-101"))
            assertNull(reminderDao.getReminderWithSchedules("rem-102"))
            assertNull(reminderDao.getReminderWithSchedules("rem-103"))

            val pendingActive = reminderDao.getPendingActiveSchedulesWithReminderType()
            assertEquals(listOf("sched-101"), pendingActive.map { it.schedule.scheduleId })

            // Verify ReminderDao.getAllReminders() also filters out 102 and 103
            val legacyAll = legacyReminderDao.getAllReminders()
            assertEquals(listOf("rem-101"), legacyAll.map { it.reminderId })

            // Verify targeted deleteRemindersBySourceMessageIds removes rows + schedules cleanly
            val affectedBeforeDelete = reminderDao.getRemindersWithSchedulesBySourceMessageIds(listOf(102L, 103L))
            assertEquals(setOf("rem-102", "rem-103"), affectedBeforeDelete.map { it.reminder.reminderId }.toSet())
            val deleted = reminderDao.deleteRemindersBySourceMessageIds(listOf(102L, 103L))
            assertEquals(2, deleted)
            assertTrue(reminderDao.getRemindersWithSchedulesBySourceMessageIds(listOf(102L, 103L)).isEmpty())
            assertNotNull(reminderDao.getReminderWithSchedules("rem-101"))
        }

    @Test
    fun `Finding 7 - ThreadTriageStateDao getMutedStates returns only muted rows`() =
        runTest {
            val triageDao = db.threadTriageStateDao()
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:1",
                    isMuted = true,
                ),
            )
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:2",
                    isPinned = true,
                    isMuted = false,
                ),
            )
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:+919876543210",
                    isMuted = true,
                ),
            )

            val muted = triageDao.getMutedStates()
            assertEquals(setOf("thread:1", "sender:+919876543210"), muted.map { it.threadKey }.toSet())
            assertFalse(muted.any { it.threadKey == "thread:2" })
        }

    @Test
    fun `Finding 8 - SingleMessageOverrideDao targeted lookups avoid getAllOverrides full scan`() =
        runTest {
            val realDao = db.singleMessageOverrideDao()
            realDao.upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:1",
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    customFolderName = null,
                    updatedAtEpochMs = 1_000L,
                ),
            )
            realDao.upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:2",
                    targetCategory = SmsCategory.SPAM.name,
                    customFolderName = null,
                    updatedAtEpochMs = 2_000L,
                ),
            )
            realDao.upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:3",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = 3_000L,
                ),
            )

            assertEquals(SmsCategory.TRANSACTIONS.name, realDao.getByMessageId("sms:1")?.targetCategory)
            assertNull(realDao.getByMessageId("sms:999"))
            assertEquals(
                setOf("sms:1", "sms:3"),
                realDao.getByMessageIds(listOf("sms:1", "sms:3", "sms:999")).map { it.messageId }.toSet(),
            )
            assertEquals(setOf("sms:1", "sms:3"), realDao.getNonSpamMessageIds().toSet())

            val repo = ScopedInboxRepository(database = db)
            val result =
                repo.evaluateBatchWithPersistedRules(
                    messages =
                        listOf(
                            IncomingSms(
                                messageId = "sms:1",
                                sender = "HDFCBK",
                                body = "Statement ready",
                                timestampEpochMs = 1_000L,
                            ),
                        ),
                )
            assertEquals(SmsCategory.TRANSACTIONS, result["sms:1"]?.category)
        }

    @Test
    @Suppress("LongMethod")
    fun `Wave T1 - observeRecentQuarantineCandidates hides VAULT_OWNED and TRASH_OWNED SMS and MMS tombstones`() =
        runTest {
            val now = 1_766_000_000_000L
            val passbookDao = db.passbookDao()
            val vaultDao = db.vaultTrashDao()

            passbookDao.upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:201",
                        senderAddress = "+919800000201",
                        previewBody = "Normal SMS preview",
                        timestampEpochMillis = now + 1_000L,
                        simSlot = 0,
                        category = SmsCategory.GENERAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:202",
                        senderAddress = "+919800000202",
                        previewBody = "Vaulted SMS secret",
                        timestampEpochMillis = now + 2_000L,
                        simSlot = 0,
                        category = SmsCategory.GENERAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "mms:203",
                        senderAddress = "+919800000203",
                        previewBody = "Trashed MMS secret",
                        timestampEpochMillis = now + 3_000L,
                        simSlot = 0,
                        category = SmsCategory.GENERAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "mms:204",
                        senderAddress = "+919800000204",
                        previewBody = "Normal MMS preview",
                        timestampEpochMillis = now + 4_000L,
                        simSlot = 0,
                        category = SmsCategory.GENERAL.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )

            val vaultedMetaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 202L,
                        threadId = 20L,
                        address = "+919800000202",
                        displayTitle = "Vaulted",
                        timestampMillis = now + 2_000L,
                        isRead = true,
                        storageState = MessageStorageState.VAULT_OWNED,
                        previewSummary = "Vaulted SMS secret",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            vaultDao.upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultedMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 202L,
                    suppressedProviderUri = "content://sms/202",
                    envelopeFingerprint = "fp-202",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )

            val trashedMetaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        protocol = MessageProtocol.MMS,
                        providerMessageId = 203L,
                        threadId = 21L,
                        address = "+919800000203",
                        displayTitle = "Trashed",
                        timestampMillis = now + 3_000L,
                        isRead = true,
                        storageState = MessageStorageState.TRASH_OWNED,
                        previewSummary = "Trashed MMS secret",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            vaultDao.upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashedMetaId,
                    protocol = MessageProtocol.MMS,
                    suppressedProviderId = 203L,
                    suppressedProviderUri = "content://mms/203",
                    envelopeFingerprint = "fp-203",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = now,
                ),
            )

            val candidates = passbookDao.observeRecentQuarantineCandidates().first()
            assertEquals(listOf("mms:204", "sms:201"), candidates.map { it.smsId })
        }

    @Test
    @Suppress("LongMethod")
    fun `Wave T1 - MIGRATION_20_21 adds nullable user_modified_at_epoch_millis defaulting existing rows to NULL`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "migration_v20_to_v21_test.db"
            context.deleteDatabase(dbName)
            context.getDatabasePath(dbName).parentFile?.mkdirs()

            val helper =
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration
                        .builder(context)
                        .name(dbName)
                        .callback(
                            object : SupportSQLiteOpenHelper.Callback(20) {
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
                                    DatabaseMigrations.MIGRATION_17_18.migrate(db)
                                    DatabaseMigrations.MIGRATION_18_19.migrate(db)
                                    DatabaseMigrations.MIGRATION_19_20.migrate(db)
                                    db.execSQL(
                                        """
                                        INSERT INTO `reminders` (
                                            `reminder_id`, `source_message_id`, `reminder_type`, `title`,
                                            `provider_name`, `event_epoch_millis`, `amount_paise`, `reference_code`,
                                            `status`, `recurrence_rule`, `created_at_epoch_millis`, `updated_at_epoch_millis`
                                        ) VALUES (
                                            'rem-v20-preserved', 555, 'BILL', 'Legacy BESCOM Bill',
                                            'BESCOM', 1766500000000, 184000, 'REF-20',
                                            'ACTIVE', 'FREQ=MONTHLY', 1766000000000, 1766000000000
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
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, dbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()
            try {
                assertFalse("Destructive migration must stay disabled", DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
                val loaded = migratedDb.reminderScheduleDao().getReminderWithSchedules("rem-v20-preserved")
                assertNotNull(loaded)
                assertEquals("Legacy BESCOM Bill", loaded!!.reminder.title)
                assertEquals("FREQ=MONTHLY", loaded.reminder.recurrenceRule)
                assertNull(
                    "Existing v20 rows must default user_modified_at_epoch_millis to NULL",
                    loaded.reminder.userModifiedAtEpochMillis,
                )
            } finally {
                migratedDb.close()
                context.deleteDatabase(dbName)
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `Wave T1 - dismissCompletedReminders atomically dismisses completed reminders and deletes their schedules`() =
        runTest {
            val now = 1_766_100_000_000L
            val reminderDao = db.reminderScheduleDao()
            val passbookDao = db.passbookDao()

            passbookDao.upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:701",
                        senderAddress = "AD-BESCOM",
                        previewBody = "Bill paid",
                        timestampEpochMillis = now,
                        simSlot = 0,
                        category = SmsCategory.TRANSACTIONS.name,
                        createdAt = now,
                        updatedAt = now,
                    ),
                ),
            )

            listOf(
                Triple("rem-completed-1", ReminderStatus.COMPLETED, 701L),
                Triple("rem-completed-2", ReminderStatus.COMPLETED, null),
                Triple("rem-active-1", ReminderStatus.ACTIVE, 702L),
                Triple("rem-suggested-1", ReminderStatus.SUGGESTED, 703L),
            ).forEach { (id, status, smsId) ->
                reminderDao.upsertReminderWithSchedule(
                    reminder =
                        ReminderEntity(
                            reminderId = id,
                            sourceMessageId = smsId,
                            reminderType = ReminderType.BILL.name,
                            title = "Title $id",
                            eventEpochMillis = now + 86_400_000L,
                            status = status.name,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    schedule =
                        ReminderScheduleEntity(
                            scheduleId = "sched-$id",
                            reminderId = id,
                            triggerEpochMillis = now + 3_600_000L,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                )
            }

            val dismissedCount = reminderDao.dismissCompletedReminders(updatedAtEpochMillis = now + 5_000L)
            assertEquals(2, dismissedCount)

            val c1 = reminderDao.getReminderWithSchedules("rem-completed-1")!!
            val c2 = reminderDao.getReminderWithSchedules("rem-completed-2")!!
            assertEquals(ReminderStatus.DISMISSED.name, c1.reminder.status)
            assertEquals(ReminderStatus.DISMISSED.name, c2.reminder.status)
            assertTrue(c1.schedules.isEmpty())
            assertTrue(c2.schedules.isEmpty())

            val active = reminderDao.getReminderWithSchedules("rem-active-1")!!
            val suggested = reminderDao.getReminderWithSchedules("rem-suggested-1")!!
            assertEquals(ReminderStatus.ACTIVE.name, active.reminder.status)
            assertEquals(1, active.schedules.size)
            assertEquals(ReminderStatus.SUGGESTED.name, suggested.reminder.status)
            assertEquals(1, suggested.schedules.size)

            // Golden Message Safety: source SMS row remains untouched
            assertNotNull(passbookDao.getSmsById("sms:701"))
        }
}
