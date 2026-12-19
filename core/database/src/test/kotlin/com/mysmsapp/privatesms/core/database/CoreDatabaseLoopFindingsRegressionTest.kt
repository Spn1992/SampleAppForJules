package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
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
    fun `ReminderScheduleDao snoozeSchedule updates only targeted schedule on multi-trigger reminder`() =
        runTest {
            val now = 1_765_000_000_000L
            val dayMs = 86_400_000L
            val reminderDao = db.reminderScheduleDao()
            reminderDao.upsertReminder(
                ReminderEntity(
                    reminderId = "rem-multi",
                    reminderType = ReminderType.BILL.name,
                    title = "Credit card due",
                    eventEpochMillis = now + 7 * dayMs,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            fun schedule(
                id: String,
                triggerMs: Long,
                firedMs: Long? = null,
                directBoot: Boolean = false,
            ) = ReminderScheduleEntity(
                scheduleId = id,
                reminderId = "rem-multi",
                triggerEpochMillis = triggerMs,
                exactAlarmGranted = true,
                firedAtEpochMillis = firedMs,
                firedInDirectBoot = directBoot,
                createdAtEpochMillis = now - 100_000L,
                updatedAtEpochMillis = firedMs ?: (now - 100_000L),
            )
            reminderDao.upsertSchedules(
                listOf(
                    schedule("sched-past", now - dayMs, firedMs = now - dayMs, directBoot = true),
                    schedule("sched-current", now - 60_000L, firedMs = now - 30_000L, directBoot = true),
                    schedule("sched-future", now + dayMs),
                ),
            )

            val snoozedUntil = now + 3_600_000L
            assertEquals(1, reminderDao.snoozeSchedule("sched-current", snoozedUntil, now))

            val reloadedPast = reminderDao.getScheduleById("sched-past")!!
            assertEquals(now - dayMs, reloadedPast.firedAtEpochMillis)
            assertTrue(reloadedPast.firedInDirectBoot)
            assertNull(reloadedPast.snoozedUntilMillis)

            val reloadedCurrent = reminderDao.getScheduleById("sched-current")!!
            assertNull(reloadedCurrent.firedAtEpochMillis)
            assertFalse(reloadedCurrent.firedInDirectBoot)
            assertEquals(snoozedUntil, reloadedCurrent.snoozedUntilMillis)

            val reloadedFuture = reminderDao.getScheduleById("sched-future")!!
            assertNull(reloadedFuture.firedAtEpochMillis)
            assertNull(reloadedFuture.snoozedUntilMillis)
            assertEquals(now + dayMs, reloadedFuture.triggerEpochMillis)

            val pendingIds = reminderDao.getPendingActiveSchedulesWithReminderType().map { it.schedule.scheduleId }
            assertEquals(listOf("sched-current", "sched-future"), pendingIds)
        }
}
