package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@Suppress("LargeClass")
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BatchExtractedReminderSchedulingTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper
    private val executedSql = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
        )
        context = app
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        executedSql.clear()
        dbFile = File(context.cacheDir, "batch_extracted_reminders_test.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .setQueryCallback({ sqlQuery, _ -> executedSql.add(sqlQuery) }, Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        notificationHelper = ScheduleNotificationHelper(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `scheduleExtractedReminders persists batch in one lookup, one write transaction, and one capability refresh`() =
        runTest {
            val unlockChecks = AtomicInteger(0)
            val exactAlarmChecks = AtomicInteger(0)
            val coordinator =
                createCoordinator(
                    testScheduler = testScheduler,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = exactAlarmChecks),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = unlockChecks),
                    fallbackWorkScheduler = RecordingBatchFallbackWorkScheduler(),
                )
            exactAlarmChecks.set(0)
            executedSql.clear()

            val now = 1_766_000_000_000L
            val batchSize = 24
            val requests = buildMixedBatchRequests(batchSize, now)

            coordinator.scheduleExtractedReminders(requests = requests, nowEpochMillis = now)
            val batchSql = executedSql.toList()

            val persisted = database.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(batchSize, persisted.size)
            assertTrue(persisted.all { it.schedules.size == 2 })
            assertEquals("Expected 1 unlock check per batch", 1, unlockChecks.get())
            assertEquals("Expected 1 exact-alarm capability refresh per batch", 1, exactAlarmChecks.get())

            val perItemLookups =
                batchSql.filter { it.contains("SELECT * FROM reminders WHERE reminder_id = ?", ignoreCase = true) }
            assertEquals("Batch lookup must not run per-item SELECT queries; saw $perItemLookups", 0, perItemLookups.size)
            assertEquals("Batch persistence must commit in 1 SQLite write transaction", 1, countWriteTransactions(batchSql))

            val expectedArmedCount = 16 * 2
            assertEquals(expectedArmedCount, directBootIndexStore.readEntries().size)
            assertEquals(expectedArmedCount, coordinator.armedDirectBootCount.value)
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(expectedArmedCount, shadowOf(alarmManager).scheduledAlarms.size)
        }

    @Test
    fun `alarm and fallback arming runs strictly after SQLite write transaction commits`() =
        runTest {
            ShadowAlarmManager.setCanScheduleExactAlarms(false)
            val txActiveDuringArming = CopyOnWriteArrayList<Boolean>()
            val visibleRowCountsDuringArming = CopyOnWriteArrayList<Int>()
            val fallbackScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) {
                        txActiveDuringArming.add(database.inTransaction())
                        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM reminders").use { cursor ->
                            cursor.moveToFirst()
                            visibleRowCountsDuringArming.add(cursor.getInt(0))
                        }
                    }

                    override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                }

            val coordinator =
                createCoordinator(
                    testScheduler = testScheduler,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = false, count = AtomicInteger(0)),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = AtomicInteger(0)),
                    fallbackWorkScheduler = fallbackScheduler,
                )

            val now = 1_766_100_000_000L
            val requests =
                (0 until 3).map { idx ->
                    buildRequest(
                        reminderId = deterministicUuid("post-commit-$idx"),
                        title = "Post-commit Bill #$idx",
                        now = now,
                        status = ReminderStatus.ACTIVE,
                    )
                }

            coordinator.scheduleExtractedReminders(requests = requests, nowEpochMillis = now)

            assertEquals(3, txActiveDuringArming.size)
            assertTrue("Alarm/fallback arming must never run inside a SQLite transaction", txActiveDuringArming.none { it })
            assertTrue("All 3 reminders must be committed before arming", visibleRowCountsDuringArming.all { it == 3 })
        }

    @Test
    fun `scheduleExtractedReminders preserves COMPLETED, DISMISSED, and ACTIVE statuses idempotently`() =
        runTest {
            val coordinator = createDefaultUnlockedCoordinator(testScheduler)
            val createdAt = 1_766_200_000_000L
            val updatedAt = createdAt + 60_000L
            val completedId = deterministicUuid("status-completed")
            val dismissedId = deterministicUuid("status-dismissed")
            val activeId = deterministicUuid("status-active")
            val suggestedId = deterministicUuid("status-suggested")

            database.reminderScheduleDao().upsertReminders(
                listOf(
                    seedReminderEntity(completedId, "Original Completed", ReminderStatus.COMPLETED, createdAt),
                    seedReminderEntity(dismissedId, "Original Dismissed", ReminderStatus.DISMISSED, createdAt),
                    seedReminderEntity(activeId, "Original Active", ReminderStatus.ACTIVE, createdAt),
                    seedReminderEntity(suggestedId, "Original Suggested", ReminderStatus.SUGGESTED, createdAt),
                ),
            )

            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        buildRequest(completedId, "Overwrite Completed", updatedAt, ReminderStatus.ACTIVE),
                        buildRequest(dismissedId, "Overwrite Dismissed", updatedAt, ReminderStatus.ACTIVE),
                        buildRequest(activeId, "Downgrade Active", updatedAt, ReminderStatus.SUGGESTED),
                        buildRequest(suggestedId, "Promoted To Active", updatedAt, ReminderStatus.ACTIVE, ReminderType.TRAVEL),
                    ),
                nowEpochMillis = updatedAt,
            )

            val dao = database.reminderScheduleDao()
            val completed = dao.getReminderWithSchedules(completedId)!!.reminder
            assertEquals(ReminderStatus.COMPLETED.name, completed.status)
            assertEquals("Original Completed", completed.title)
            assertEquals(createdAt, completed.updatedAtEpochMillis)

            val dismissed = dao.getReminderWithSchedules(dismissedId)!!.reminder
            assertEquals(ReminderStatus.DISMISSED.name, dismissed.status)
            assertEquals("Original Dismissed", dismissed.title)
            assertEquals(createdAt, dismissed.updatedAtEpochMillis)

            val active = dao.getReminderWithSchedules(activeId)!!.reminder
            assertEquals(ReminderStatus.ACTIVE.name, active.status)
            assertEquals("Original Active", active.title)

            val promoted = dao.getReminderWithSchedules(suggestedId)!!
            assertEquals(ReminderStatus.ACTIVE.name, promoted.reminder.status)
            assertEquals("Promoted To Active", promoted.reminder.title)
            assertEquals(createdAt, promoted.reminder.createdAtEpochMillis)
            assertEquals(updatedAt, promoted.reminder.updatedAtEpochMillis)
            assertEquals(1, promoted.schedules.size)
            assertEquals(1, directBootIndexStore.readEntries().size)
        }

    @Test
    fun `scheduleExtractedReminders deduplicates intra-batch reminder IDs including mixed case and status rules`() =
        runTest {
            val coordinator = createDefaultUnlockedCoordinator(testScheduler)
            val now = 1_766_300_000_000L
            val activeWinsId = deterministicUuid("dup-active-wins")
            val promotedId = deterministicUuid("dup-promoted")
            val updatedActiveId = deterministicUuid("dup-updated-active")

            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        buildRequest(activeWinsId.uppercase(), "Active First", now, ReminderStatus.ACTIVE),
                        buildRequest(activeWinsId, "Suggested Downgrade", now, ReminderStatus.SUGGESTED),
                        buildRequest(promotedId, "Suggested Initial", now, ReminderStatus.SUGGESTED, ReminderType.TRAVEL),
                        buildRequest(promotedId.uppercase(), "Active Promoted", now, ReminderStatus.ACTIVE, ReminderType.TRAVEL),
                        buildRequest(
                            updatedActiveId.uppercase(),
                            "Active V1",
                            now,
                            ReminderStatus.ACTIVE,
                            triggers =
                                listOf(
                                    now + 2_000_000L,
                                ),
                        ),
                        buildRequest(updatedActiveId, "Active V2", now, ReminderStatus.ACTIVE, triggers = listOf(now + 2_500_000L)),
                    ),
                nowEpochMillis = now,
            )

            val byId =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .associateBy { it.reminder.reminderId }
            assertEquals(3, byId.size)
            assertEquals("Active First", byId[activeWinsId]!!.reminder.title)
            assertEquals(ReminderStatus.ACTIVE.name, byId[activeWinsId]!!.reminder.status)
            assertEquals("Active Promoted", byId[promotedId]!!.reminder.title)
            assertEquals(ReminderStatus.ACTIVE.name, byId[promotedId]!!.reminder.status)
            assertEquals("Active V2", byId[updatedActiveId]!!.reminder.title)
            assertEquals(listOf(now + 2_500_000L), byId[updatedActiveId]!!.schedules.map { it.triggerEpochMillis })
            assertEquals(3, directBootIndexStore.readEntries().size)
        }

    @Test
    @Suppress("LongMethod")
    fun `scheduleExtractedReminders preserves user-edited active reminder fields and schedules without duplicates`() =
        runTest {
            val coordinator = createDefaultUnlockedCoordinator(testScheduler)
            val createdAt = 1_766_400_000_000L
            val editedAt = createdAt + 60_000L
            val resyncAt = createdAt + 120_000L
            val reminderId = deterministicUuid("edited-active-bill")
            val originalEvent = createdAt + 86_400_000L
            val editedEvent = createdAt + 172_800_000L
            val editedTrigger = editedEvent - 3_600_000L

            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        buildRequest(
                            reminderId = reminderId,
                            title = "BESCOM Auto Bill",
                            now = createdAt,
                            status = ReminderStatus.ACTIVE,
                            reminderType = ReminderType.BILL,
                            triggers = listOf(originalEvent - 3_600_000L, originalEvent),
                        ),
                    ),
                nowEpochMillis = createdAt,
            )

            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Monthly Electricity Bill (Edited)",
                reminderType = ReminderType.CUSTOM,
                eventEpochMillis = editedEvent,
                triggerEpochMillisList = listOf(editedTrigger, editedEvent),
                recurrenceRule = "FREQ=MONTHLY",
                nowEpochMillis = editedAt,
            )

            val afterEdit = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(editedAt, afterEdit.reminder.userModifiedAtEpochMillis)
            assertEquals("FREQ=MONTHLY;INTERVAL=1", afterEdit.reminder.recurrenceRule)
            assertEquals(2, afterEdit.schedules.size)

            // Inbox resync re-extracts original SMS metadata
            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        buildRequest(
                            reminderId = reminderId,
                            title = "BESCOM Auto Bill",
                            now = resyncAt,
                            status = ReminderStatus.ACTIVE,
                            reminderType = ReminderType.BILL,
                            triggers = listOf(originalEvent - 3_600_000L, originalEvent),
                        ),
                    ),
                nowEpochMillis = resyncAt,
            )

            val afterResync = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals("Monthly Electricity Bill (Edited)", afterResync.reminder.title)
            assertEquals(ReminderType.CUSTOM.name, afterResync.reminder.reminderType)
            assertEquals(editedEvent, afterResync.reminder.eventEpochMillis)
            assertEquals("FREQ=MONTHLY;INTERVAL=1", afterResync.reminder.recurrenceRule)
            assertEquals(editedAt, afterResync.reminder.userModifiedAtEpochMillis)
            assertEquals(
                listOf(editedTrigger, editedEvent),
                afterResync.schedules.map { it.triggerEpochMillis }.sorted(),
            )
            assertEquals(2, afterResync.schedules.size)
            assertEquals(2, directBootIndexStore.readEntries().size)
        }

    @Test
    @Suppress("LongMethod")
    fun `scheduleExtractedReminders preserves snoozedUntilMillis and does not re-arm already-fired schedules on unedited reminder`() =
        runTest {
            val coordinator = createDefaultUnlockedCoordinator(testScheduler)
            val createdAt = 1_766_500_000_000L
            val snoozeAt = createdAt + 10_000L
            val resyncAt = createdAt + 20_000L
            val reminderId = deterministicUuid("snoozed-and-fired")
            val trigger1 = createdAt + 1_800_000L
            val trigger2 = createdAt + 3_600_000L

            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        buildRequest(
                            reminderId = reminderId,
                            title = "IRCTC Train",
                            now = createdAt,
                            status = ReminderStatus.ACTIVE,
                            reminderType = ReminderType.TRAVEL,
                            triggers = listOf(trigger1, trigger2),
                        ),
                    ),
                nowEpochMillis = createdAt,
            )

            val initialSchedules =
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(
                        reminderId,
                    )!!
                    .schedules
                    .sortedBy { it.triggerEpochMillis }
            val firedSchedule = initialSchedules[0]
            val snoozedSchedule = initialSchedules[1]

            // Mark first trigger as already fired in Direct Boot and snooze the second trigger
            database.reminderScheduleDao().markScheduleFired(
                scheduleId = firedSchedule.scheduleId,
                firedAtEpochMillis = createdAt + 5_000L,
                firedInDirectBoot = true,
                updatedAtEpochMillis = createdAt + 5_000L,
            )
            coordinator.snoozeReminder(
                reminderId = reminderId,
                snoozeDurationMillis = 1_800_000L,
                scheduleId = snoozedSchedule.scheduleId,
                nowEpochMillis = snoozeAt,
            )
            val expectedSnoozedUntil = snoozeAt + 1_800_000L

            // Resync updates unedited reminder title with same trigger timestamps
            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        buildRequest(
                            reminderId = reminderId,
                            title = "IRCTC Train (Cleaner Title)",
                            now = resyncAt,
                            status = ReminderStatus.ACTIVE,
                            reminderType = ReminderType.TRAVEL,
                            triggers = listOf(trigger1, trigger2),
                        ),
                    ),
                nowEpochMillis = resyncAt,
            )

            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals("IRCTC Train (Cleaner Title)", updated.reminder.title)
            val updatedByTrigger = updated.schedules.associateBy { it.triggerEpochMillis }
            assertEquals(createdAt + 5_000L, updatedByTrigger[trigger1]!!.firedAtEpochMillis)
            assertTrue(updatedByTrigger[trigger1]!!.firedInDirectBoot)
            assertEquals(expectedSnoozedUntil, updatedByTrigger[trigger2]!!.snoozedUntilMillis)

            val armedEntries = directBootIndexStore.readEntries()
            assertEquals(
                "Only the unfired snoozed schedule should be armed in Direct Boot",
                listOf(snoozedSchedule.scheduleId),
                armedEntries.map { it.scheduleUuid },
            )
            assertEquals(expectedSnoozedUntil, armedEntries.single().triggerEpochMillis)
        }

    @Test
    fun `scheduleExtractedReminders atomically cleans up legacy index-based schedules and cancels stale alarms and fallbacks`() =
        runTest {
            val fallbackScheduler = RecordingBatchFallbackWorkScheduler()
            val coordinator =
                createCoordinator(
                    testScheduler = testScheduler,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = AtomicInteger(0)),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = AtomicInteger(0)),
                    fallbackWorkScheduler = fallbackScheduler,
                )
            val now = 1_766_600_000_000L
            val reminderId = deterministicUuid("legacy-index-cleanup")
            val trigger1 = now + 3_600_000L
            val trigger2 = now + 7_200_000L
            val legacyScheduleId =
                UUID
                    .nameUUIDFromBytes("privatesms:rem-sched:$reminderId:0".toByteArray())
                    .toString()
                    .lowercase()

            // Seed unedited reminder with a legacy index-based schedule row
            database.reminderScheduleDao().upsertReminderWithSchedule(
                reminder = seedReminderEntity(reminderId, "Legacy Bill", ReminderStatus.ACTIVE, now - 10_000L),
                schedule =
                    ReminderScheduleEntity(
                        scheduleId = legacyScheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = trigger1,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = now - 10_000L,
                    ),
            )
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now - 5_000L)
            assertEquals(listOf(legacyScheduleId), directBootIndexStore.readEntries().map { it.scheduleUuid })

            // Resync with updated trigger2 replaces legacy index-based schedule with timestamp-based ID
            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        buildRequest(
                            reminderId = reminderId,
                            title = "Updated Bill",
                            now = now,
                            status = ReminderStatus.ACTIVE,
                            reminderType = ReminderType.BILL,
                            triggers = listOf(trigger2),
                        ),
                    ),
                nowEpochMillis = now,
            )

            val expectedTimestampScheduleId =
                UUID
                    .nameUUIDFromBytes("privatesms:rem-sched:$reminderId:$trigger2".toByteArray())
                    .toString()
                    .lowercase()
            val persisted = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(listOf(expectedTimestampScheduleId), persisted.schedules.map { it.scheduleId })
            assertEquals(listOf(expectedTimestampScheduleId), directBootIndexStore.readEntries().map { it.scheduleUuid })
            assertTrue(
                "Expected stale legacy schedule fallback work cancellation",
                fallbackScheduler.cancelledKeys.any { it.endsWith(":$legacyScheduleId") },
            )
        }

    @Test
    fun `confirmSuggestedReminder uses timestamp-based deterministic schedule ID and dismissCompletedReminders clears completed alarms`() =
        runTest {
            val coordinator = createDefaultUnlockedCoordinator(testScheduler)
            val now = 1_766_700_000_000L
            val suggestedId = deterministicUuid("suggested-confirm-id")
            val completedId = deterministicUuid("completed-clear-id")
            val eventTime = now + 7_200_000L

            database.reminderScheduleDao().upsertReminders(
                listOf(
                    seedReminderEntity(suggestedId, "Suggested Flight", ReminderStatus.SUGGESTED, now)
                        .copy(eventEpochMillis = eventTime),
                    seedReminderEntity(completedId, "Paid Bill", ReminderStatus.COMPLETED, now),
                ),
            )

            coordinator.confirmSuggestedReminder(suggestedId, nowEpochMillis = now)
            val confirmed = database.reminderScheduleDao().getReminderWithSchedules(suggestedId)!!
            val expectedScheduleId =
                UUID
                    .nameUUIDFromBytes("privatesms:rem-sched:$suggestedId:$eventTime".toByteArray())
                    .toString()
                    .lowercase()
            assertEquals(ReminderStatus.ACTIVE.name, confirmed.reminder.status)
            assertEquals(listOf(expectedScheduleId), confirmed.schedules.map { it.scheduleId })

            val dismissedCount = coordinator.dismissCompletedReminders(nowEpochMillis = now + 1_000L)
            assertEquals(1, dismissedCount)
            val cleared = database.reminderScheduleDao().getReminderWithSchedules(completedId)!!
            assertEquals(ReminderStatus.DISMISSED.name, cleared.reminder.status)
            assertTrue(cleared.schedules.isEmpty())
            assertEquals(
                ReminderStatus.ACTIVE.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(suggestedId)!!
                    .reminder.status,
            )
        }

    @Test
    fun `dismissCompletedReminders removes multiple completed schedules in one encrypted Direct Boot write`() =
        runTest {
            val fallbackScheduler = RecordingBatchFallbackWorkScheduler()
            val coordinator =
                createCoordinator(
                    testScheduler = testScheduler,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = AtomicInteger(0)),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = AtomicInteger(0)),
                    fallbackWorkScheduler = fallbackScheduler,
                )
            val now = 1_766_750_000_000L
            val activeId = deterministicUuid("dismiss-batch-active")
            val activeScheduleId = deterministicUuid("dismiss-batch-active-sched")
            val completedIds = (0 until 4).map { deterministicUuid("dismiss-batch-completed-$it") }
            val completedSchedules = buildCompletedSchedulesForDismissTest(completedIds, now)
            seedActiveAndCompletedRemindersForDismiss(activeId, activeScheduleId, completedIds, completedSchedules, now)
            seedDirectBootIndexForDismiss(activeScheduleId, completedSchedules, now)
            assertEquals(13, directBootIndexStore.readEntries().size)

            directBootIndexStore.resetIndexWriteCountForTesting()
            val dismissedCount = coordinator.dismissCompletedReminders(nowEpochMillis = now + 1_000L)

            assertEquals(4, dismissedCount)
            assertEquals(
                "dismissCompletedReminders must remove all 12 completed schedules in strictly 1 Direct Boot index write",
                1L,
                directBootIndexStore.indexWriteCountForTesting(),
            )
            assertEquals(listOf(activeScheduleId), directBootIndexStore.readEntries().map { it.scheduleUuid })
            assertTrue(
                "Expected fallback work cancellation for all 12 completed schedules",
                completedSchedules.all { schedule ->
                    fallbackScheduler.cancelledKeys.any { it.endsWith(":${schedule.scheduleId}") }
                },
            )
            for (completedId in completedIds) {
                val bundle = database.reminderScheduleDao().getReminderWithSchedules(completedId)!!
                assertEquals(ReminderStatus.DISMISSED.name, bundle.reminder.status)
                assertTrue(bundle.schedules.isEmpty())
            }
        }

    @Test
    fun `dismissCompletedReminders performs zero Direct Boot writes when no matching entries exist`() =
        runTest {
            val coordinator = createDefaultUnlockedCoordinator(testScheduler)
            val now = 1_766_760_000_000L
            val unarmedCompletedId = deterministicUuid("dismiss-unarmed-completed")
            database.reminderScheduleDao().upsertReminderWithSchedule(
                reminder = seedReminderEntity(unarmedCompletedId, "Already Unarmed Bill", ReminderStatus.COMPLETED, now),
                schedule =
                    ReminderScheduleEntity(
                        scheduleId = deterministicUuid("dismiss-unarmed-sched"),
                        reminderId = unarmedCompletedId,
                        triggerEpochMillis = now + 1_800_000L,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
            )
            directBootIndexStore.resetIndexWriteCountForTesting()

            val dismissedCount = coordinator.dismissCompletedReminders(nowEpochMillis = now + 2_000L)

            assertEquals(1, dismissedCount)
            assertEquals(
                "dismissCompletedReminders must perform 0 Direct Boot index writes when no matching entries exist",
                0L,
                directBootIndexStore.indexWriteCountForTesting(),
            )
            assertEquals(
                ReminderStatus.DISMISSED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(unarmedCompletedId)!!
                    .reminder.status,
            )
        }

    private fun buildCompletedSchedulesForDismissTest(
        completedIds: List<String>,
        now: Long,
    ): List<ReminderScheduleEntity> =
        completedIds.flatMapIndexed { remIdx, reminderId ->
            (0 until 3).map { schedIdx ->
                ReminderScheduleEntity(
                    scheduleId = deterministicUuid("dismiss-batch-sched-$remIdx-$schedIdx"),
                    reminderId = reminderId,
                    triggerEpochMillis = now + (remIdx * 3 + schedIdx + 1) * 600_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now - 10_000L,
                    updatedAtEpochMillis = now - 10_000L,
                )
            }
        }

    private suspend fun seedActiveAndCompletedRemindersForDismiss(
        activeId: String,
        activeScheduleId: String,
        completedIds: List<String>,
        completedSchedules: List<ReminderScheduleEntity>,
        now: Long,
    ) {
        database.reminderScheduleDao().upsertRemindersWithSchedulesBatch(
            reminders =
                listOf(seedReminderEntity(activeId, "Active Bill", ReminderStatus.ACTIVE, now)) +
                    completedIds.mapIndexed { idx, id ->
                        seedReminderEntity(id, "Completed Bill #$idx", ReminderStatus.COMPLETED, now)
                    },
            schedules =
                listOf(
                    ReminderScheduleEntity(
                        scheduleId = activeScheduleId,
                        reminderId = activeId,
                        triggerEpochMillis = now + 7_200_000L,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ) + completedSchedules,
        )
    }

    private fun seedDirectBootIndexForDismiss(
        activeScheduleId: String,
        completedSchedules: List<ReminderScheduleEntity>,
        now: Long,
    ) {
        directBootIndexStore.replaceEntries(
            entries =
                listOf(
                    DirectBootTriggerEntry(activeScheduleId, now + 7_200_000L, DirectBootItemType.BILL_REMINDER),
                ) +
                    completedSchedules.map { schedule ->
                        DirectBootTriggerEntry(
                            scheduleUuid = schedule.scheduleId,
                            triggerEpochMillis = schedule.triggerEpochMillis,
                            itemType = DirectBootItemType.BILL_REMINDER,
                        )
                    },
            nowEpochMillis = now,
        )
    }

    @Test
    fun `empty batch and locked state perform zero DAO reads, writes, or alarm arming`() =
        runTest {
            val unlockChecks = AtomicInteger(0)
            val exactAlarmChecks = AtomicInteger(0)
            val daoAccessed = AtomicInteger(0)
            val lockedCoordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = exactAlarmChecks),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = false, count = unlockChecks),
                    fallbackWorkScheduler = RecordingBatchFallbackWorkScheduler(),
                    reminderDaoProvider =
                        Provider {
                            daoAccessed.incrementAndGet()
                            error("Credential-encrypted ReminderScheduleDao must not be accessed for empty/locked batch")
                        },
                    ledgerDaoProvider = Provider { error("Ledger DAO must not be accessed") },
                    radioDispatcherProvider = Provider { error("Radio dispatcher must not be accessed") },
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            exactAlarmChecks.set(0)
            executedSql.clear()

            lockedCoordinator.scheduleExtractedReminders(emptyList())
            assertEquals(0, unlockChecks.get())
            assertEquals(0, exactAlarmChecks.get())
            assertEquals(0, daoAccessed.get())
            assertTrue(executedSql.isEmpty())

            lockedCoordinator.scheduleExtractedReminders(
                listOf(buildRequest(UUID.randomUUID().toString(), "Locked Reminder", 1_766_400_000_000L, ReminderStatus.ACTIVE)),
            )
            assertEquals(1, unlockChecks.get())
            assertEquals(0, exactAlarmChecks.get())
            assertEquals(0, daoAccessed.get())
            assertTrue(directBootIndexStore.readEntries().isEmpty())
        }

    @Test
    fun `all-skipped batch performs zero write transactions and zero capability refreshes`() =
        runTest {
            val completedId = deterministicUuid("all-skipped")
            database.reminderScheduleDao().upsertReminder(
                seedReminderEntity(completedId, "Done", ReminderStatus.COMPLETED, 1_766_400_000_000L),
            )
            val exactChecks = AtomicInteger(0)
            val coordinator =
                createCoordinator(
                    testScheduler = testScheduler,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = exactChecks),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = AtomicInteger(0)),
                    fallbackWorkScheduler = RecordingBatchFallbackWorkScheduler(),
                )
            exactChecks.set(0)
            executedSql.clear()

            coordinator.scheduleExtractedReminders(
                listOf(buildRequest(completedId, "Ignored", 1_766_500_000_000L, ReminderStatus.ACTIVE)),
            )
            assertEquals(0, exactChecks.get())
            assertEquals(0, countWriteTransactions(executedSql))
            assertTrue(directBootIndexStore.readEntries().isEmpty())
        }

    private fun createDefaultUnlockedCoordinator(testScheduler: TestCoroutineScheduler): DirectBootScheduleCoordinator =
        createCoordinator(
            testScheduler = testScheduler,
            exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = AtomicInteger(0)),
            userUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = AtomicInteger(0)),
            fallbackWorkScheduler = RecordingBatchFallbackWorkScheduler(),
        )

    private fun createCoordinator(
        testScheduler: TestCoroutineScheduler,
        exactAlarmCapability: ExactAlarmCapability,
        userUnlockedChecker: UserUnlockedChecker,
        fallbackWorkScheduler: FallbackWorkScheduler,
    ): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker = userUnlockedChecker,
            fallbackWorkScheduler = fallbackWorkScheduler,
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Not used in reminder tests") },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

    private fun buildMixedBatchRequests(
        batchSize: Int,
        now: Long,
    ): List<ExtractedReminderRequest> =
        (0 until batchSize).map { idx ->
            ExtractedReminderRequest(
                reminderId = deterministicUuid("batch-rem-$idx"),
                sourceMessageId = 1_000L + idx,
                reminderType = if (idx % 2 == 0) ReminderType.BILL else ReminderType.TRAVEL,
                title = "Extracted Reminder #$idx",
                providerName = "Provider #$idx",
                eventEpochMillis = now + (idx + 2) * 3_600_000L,
                triggerEpochMillisList =
                    listOf(
                        now + (idx + 1) * 3_600_000L,
                        now + (idx + 2) * 3_600_000L,
                    ),
                amountPaise = if (idx % 2 == 0) 49_900L else null,
                referenceCode = "REF-$idx",
                status = if (idx % 3 != 0) ReminderStatus.ACTIVE else ReminderStatus.SUGGESTED,
            )
        }

    @Suppress("LongParameterList")
    private fun buildRequest(
        reminderId: String,
        title: String,
        now: Long,
        status: ReminderStatus,
        reminderType: ReminderType = ReminderType.BILL,
        triggers: List<Long> = listOf(now + 1_800_000L),
    ): ExtractedReminderRequest =
        ExtractedReminderRequest(
            reminderId = reminderId,
            sourceMessageId = 1L,
            reminderType = reminderType,
            title = title,
            providerName = "Provider",
            eventEpochMillis = now + 3_600_000L,
            triggerEpochMillisList = triggers,
            status = status,
        )

    private fun deterministicUuid(seed: String): String = UUID.nameUUIDFromBytes(seed.toByteArray()).toString().lowercase()

    private fun seedReminderEntity(
        id: String,
        title: String,
        status: ReminderStatus,
        timestampMillis: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            sourceMessageId = 1L,
            reminderType = ReminderType.BILL.name,
            title = title,
            providerName = "Seed",
            eventEpochMillis = timestampMillis + 3_600_000L,
            status = status.name,
            createdAtEpochMillis = timestampMillis,
            updatedAtEpochMillis = timestampMillis,
        )

    private fun countWriteTransactions(sqlLog: List<String>): Int {
        var txDepth = 0
        var sawWriteInTopLevelTx = false
        var writeTxCount = 0
        for (rawSql in sqlLog) {
            val sql = rawSql.trim().uppercase()
            if (sql.startsWith("BEGIN")) {
                if (txDepth == 0) sawWriteInTopLevelTx = false
                txDepth++
            } else if ((sql.startsWith("END") || sql.startsWith("COMMIT")) && txDepth > 0) {
                txDepth--
                if (txDepth == 0 && sawWriteInTopLevelTx) {
                    writeTxCount++
                    sawWriteInTopLevelTx = false
                }
            } else if (isUserTableWriteSql(sql)) {
                if (txDepth > 0) sawWriteInTopLevelTx = true else writeTxCount++
            }
        }
        return writeTxCount
    }

    private fun isUserTableWriteSql(upperSql: String): Boolean {
        val isWrite = upperSql.startsWith("INSERT") || upperSql.startsWith("UPDATE") || upperSql.startsWith("DELETE")
        return isWrite && !upperSql.contains("ROOM_TABLE_MODIFICATION_LOG")
    }

    private class CountingExactAlarmCapability(
        private val allowed: Boolean,
        private val count: AtomicInteger,
    ) : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean {
            count.incrementAndGet()
            return allowed
        }

        override fun createRequestExactAlarmIntent(): Intent = Intent()
    }

    private class CountingUserUnlockedChecker(
        private val unlocked: Boolean,
        private val count: AtomicInteger,
    ) : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean {
            count.incrementAndGet()
            return unlocked
        }
    }

    private class RecordingBatchFallbackWorkScheduler : FallbackWorkScheduler {
        val scheduledKeys = CopyOnWriteArrayList<String>()
        val cancelledKeys = CopyOnWriteArrayList<String>()

        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) {
            scheduledKeys.add(uniqueKey)
        }

        override fun cancelInexactFallbackWork(uniqueKey: String) {
            cancelledKeys.add(uniqueKey)
        }
    }
}
