package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.KeystoreVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RecurringReminderSchedulingTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper
    private lateinit var exactAlarmCapability: MutableExactAlarmCapability
    private lateinit var userUnlockedChecker: MutableUserUnlockedChecker
    private lateinit var fallbackWorkScheduler: RecordingFallbackWorkScheduler

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context = app
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "recurring_reminders_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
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
        exactAlarmCapability = MutableExactAlarmCapability(allowed = true)
        userUnlockedChecker = MutableUserUnlockedChecker(unlocked = true)
        fallbackWorkScheduler = RecordingFallbackWorkScheduler()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `calculator handles daily, weekly, and unsupported rules`() {
        val utc = ZoneId.of("UTC")
        val dailyBase = ZonedDateTime.of(2026, 5, 10, 9, 0, 0, 0, utc).toInstant().toEpochMilli()

        val dailyNext =
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = dailyBase,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                nowEpochMillis = dailyBase + 1_000L,
                zoneId = utc,
            )
        assertEquals(
            ZonedDateTime.of(2026, 5, 11, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            dailyNext,
        )

        val weeklyNext =
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = dailyBase,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                nowEpochMillis = dailyBase + 1_000L,
                zoneId = utc,
            )
        assertEquals(
            ZonedDateTime.of(2026, 5, 17, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            weeklyNext,
        )

        assertNull(ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(dailyBase, null, dailyBase, utc))
        assertNull(ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(dailyBase, "   ", dailyBase, utc))
        assertNull(
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                dailyBase,
                "FREQ=HOURLY;INTERVAL=2",
                dailyBase,
                utc,
            ),
        )
    }

    @Test
    fun `calculator handles monthly month-end clamping and leap-year yearly rules`() {
        val utc = ZoneId.of("UTC")

        // Monthly month-end clamping: Jan 31 -> Feb 28 (non-leap) and Feb 29 (leap)
        val jan31NonLeap = ZonedDateTime.of(2026, 1, 31, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 2, 28, 8, 30, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = jan31NonLeap,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = jan31NonLeap + 1_000L,
                zoneId = utc,
            ),
        )
        val jan31Leap = ZonedDateTime.of(2028, 1, 31, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2028, 2, 29, 8, 30, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = jan31Leap,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = jan31Leap + 1_000L,
                zoneId = utc,
            ),
        )

        // Leap-year yearly: Feb 29, 2024 -> Feb 28, 2025
        val feb29 = ZonedDateTime.of(2024, 2, 29, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2025, 2, 28, 10, 0, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = feb29,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_YEARLY,
                nowEpochMillis = feb29 + 1_000L,
                zoneId = utc,
            ),
        )
    }

    @Test
    fun `calculator preserves local wall-clock time across DST transitions and catches up overdue cycles`() {
        val ny = ZoneId.of("America/New_York")

        // Spring forward: 2026-03-08 02:00 jumps to 03:00 (23-hour day)
        val beforeSpring = ZonedDateTime.of(2026, 3, 7, 9, 0, 0, 0, ny).toInstant().toEpochMilli()
        val afterSpring =
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = beforeSpring,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                nowEpochMillis = beforeSpring + 1_000L,
                zoneId = ny,
            )!!
        val afterSpringZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(afterSpring), ny)
        assertEquals(8, afterSpringZdt.dayOfMonth)
        assertEquals(9, afterSpringZdt.hour)
        assertEquals(0, afterSpringZdt.minute)

        // Fall back: 2026-11-01 02:00 repeats (25-hour day)
        val beforeFall = ZonedDateTime.of(2026, 10, 31, 9, 0, 0, 0, ny).toInstant().toEpochMilli()
        val afterFall =
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = beforeFall,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                nowEpochMillis = beforeFall + 1_000L,
                zoneId = ny,
            )!!
        val afterFallZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(afterFall), ny)
        assertEquals(1, afterFallZdt.dayOfMonth)
        assertEquals(9, afterFallZdt.hour)
        assertEquals(0, afterFallZdt.minute)

        // Overdue catch-up: Jan 31 monthly completed on Mar 10 -> advances to Mar 31
        val utc = ZoneId.of("UTC")
        val overdueBase = ZonedDateTime.of(2026, 1, 31, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val completedLateAt = ZonedDateTime.of(2026, 3, 10, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val caughtUp =
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = overdueBase,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = completedLateAt,
                zoneId = utc,
            )
        assertEquals(
            ZonedDateTime.of(2026, 3, 31, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            caughtUp,
        )
    }

    @Test
    fun `markReminderCompleted reschedules recurring reminder, keeps one-shot completed, and respects exact-alarm fallback`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher, zoneId = utc)
            val baseTime = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val recurringId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
            val oneShotId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

            coordinator.scheduleReminder(
                reminderId = recurringId,
                reminderType = ReminderType.BILL,
                title = "Pay Electricity Bill",
                eventEpochMillis = baseTime,
                triggerEpochMillis = baseTime,
                nowEpochMillis = baseTime - 60_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
            )
            coordinator.scheduleReminder(
                reminderId = oneShotId,
                reminderType = ReminderType.CUSTOM,
                title = "One-time Errand",
                eventEpochMillis = baseTime,
                triggerEpochMillis = baseTime,
                nowEpochMillis = baseTime - 60_000L,
            )

            // Revoke exact alarms before completion to verify inexact fallback on reschedule
            exactAlarmCapability.allowed = false
            ShadowAlarmManager.setCanScheduleExactAlarms(false)

            val completeAt = baseTime + 5_000L
            coordinator.markReminderCompleted(recurringId, nowEpochMillis = completeAt)
            coordinator.markReminderCompleted(oneShotId, nowEpochMillis = completeAt)

            val recurringBundle = database.reminderScheduleDao().getReminderWithSchedules(recurringId)!!
            val expectedNext = ZonedDateTime.of(2026, 7, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            assertEquals(ReminderStatus.ACTIVE.name, recurringBundle.reminder.status)
            assertEquals(ReminderRecurrenceCalculator.RULE_MONTHLY, recurringBundle.reminder.recurrenceRule)
            assertEquals(expectedNext, recurringBundle.reminder.eventEpochMillis)
            assertEquals(1, recurringBundle.schedules.size)
            assertEquals(expectedNext, recurringBundle.schedules.single().triggerEpochMillis)
            assertFalse(recurringBundle.schedules.single().exactAlarmGranted)

            val oneShotBundle = database.reminderScheduleDao().getReminderWithSchedules(oneShotId)!!
            assertEquals(ReminderStatus.COMPLETED.name, oneShotBundle.reminder.status)

            val armedEntries = directBootIndexStore.readEntries()
            assertEquals(1, armedEntries.size)
            assertEquals(expectedNext, armedEntries.single().triggerEpochMillis)
            val fallbackKey = "${DirectBootItemType.BILL_REMINDER.name}:${recurringBundle.schedules.single().scheduleId}"
            assertTrue(fallbackKey in fallbackWorkScheduler.scheduledDelaysByKey)
        }

    @Test
    fun `NotificationActionReceiver Mark Done reschedules recurring reminder and Snooze preserves recurrenceRule`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher, zoneId = utc)
            val now = System.currentTimeMillis()
            val reminderId = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
            val initialEvent = now + 2 * 60 * 60 * 1_000L

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.CUSTOM,
                title = "Take Vitamin D",
                eventEpochMillis = initialEvent,
                triggerEpochMillis = initialEvent,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
            )

            val authManager = VaultAuthSessionManager(KeystoreVaultPinStore(context))
            val receiver =
                NotificationActionReceiver(
                    vaultAuthSessionManagerOverride = authManager,
                    asyncDispatcher = dispatcher,
                    directBootScheduleCoordinatorOverride = coordinator,
                    userUnlockedOverride = { true },
                )

            // Snooze should delay only the alert and preserve recurrenceRule + original eventEpochMillis
            val snoozeIntent =
                Intent(NotificationActionContract.ACTION_SNOOZE_REMINDER).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 42)
                }
            receiver.onReceive(context, snoozeIntent)
            receiver.lastAsyncJob?.join()

            val afterSnooze = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(ReminderRecurrenceCalculator.RULE_DAILY, afterSnooze.reminder.recurrenceRule)
            assertEquals(initialEvent, afterSnooze.reminder.eventEpochMillis)
            assertNotNull(afterSnooze.schedules.single().snoozedUntilMillis)

            // Mark Done via NotificationActionReceiver should advance to the next daily occurrence
            val doneIntent =
                Intent(NotificationActionContract.ACTION_MARK_REMINDER_DONE).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 42)
                }
            receiver.onReceive(context, doneIntent)
            receiver.lastAsyncJob?.join()

            val afterDone = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(ReminderStatus.ACTIVE.name, afterDone.reminder.status)
            assertEquals(ReminderRecurrenceCalculator.RULE_DAILY, afterDone.reminder.recurrenceRule)
            assertTrue(afterDone.reminder.eventEpochMillis > initialEvent)
            assertNull(afterDone.schedules.single().snoozedUntilMillis)
        }

    @Test
    fun `updateReminder persists recurrenceRule, boot reconciliation re-arms it, and dismissReminder cancels future occurrences`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher, zoneId = utc)
            val baseTime = ZonedDateTime.of(2026, 8, 10, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
            val reminderId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.CUSTOM,
                title = "Weekly Sync",
                eventEpochMillis = baseTime,
                triggerEpochMillis = baseTime,
                nowEpochMillis = baseTime - 3_600_000L,
            )
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Weekly Sync Updated",
                reminderType = ReminderType.CUSTOM,
                eventEpochMillis = baseTime + 1_800_000L,
                nowEpochMillis = baseTime - 1_800_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
            )

            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, updated.reminder.recurrenceRule)
            assertEquals("Weekly Sync Updated", updated.reminder.title)

            // Boot reconciliation re-arms the recurring reminder cleanly
            coordinator.reconcileAll(ReconcileReason.BOOT_COMPLETED, nowEpochMillis = baseTime - 600_000L)
            assertEquals(1, directBootIndexStore.readEntries().size)
            assertEquals(updated.schedules.single().scheduleId, directBootIndexStore.readEntries().single().scheduleUuid)

            // Dismissing cancels the armed alarm and stops future occurrences
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            coordinator.dismissReminder(reminderId, nowEpochMillis = baseTime - 300_000L)
            val dismissed = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(ReminderStatus.DISMISSED.name, dismissed.reminder.status)
            assertTrue(directBootIndexStore.readEntries().isEmpty())
            assertTrue(shadowOf(alarmManager).scheduledAlarms.isEmpty())

            // Reconciling after boot does not re-arm dismissed recurring reminder
            coordinator.reconcileAll(ReconcileReason.BOOT_COMPLETED, nowEpochMillis = baseTime - 100_000L)
            assertTrue(directBootIndexStore.readEntries().isEmpty())
            assertNotEquals(
                ReminderStatus.ACTIVE.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(reminderId)!!
                    .reminder.status,
            )
        }

    @Test
    fun `legacy updateReminder preserves recurrenceRule while explicit overload updates or clears it`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = System.currentTimeMillis()
            val baseTime = now + 86_400_000L
            val reminderId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Monthly Rent",
                eventEpochMillis = baseTime,
                triggerEpochMillis = baseTime,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
            )

            // Legacy 4-arg and 5-arg calls preserve the existing recurrenceRule
            coordinator.updateReminder(reminderId, "Monthly Rent (4-arg)", ReminderType.BILL, baseTime + 600_000L)
            val after4Arg = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!.reminder
            assertEquals("Monthly Rent (4-arg)", after4Arg.title)
            assertEquals(ReminderRecurrenceCalculator.RULE_MONTHLY, after4Arg.recurrenceRule)

            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Monthly Rent (5-arg)",
                reminderType = ReminderType.CUSTOM,
                eventEpochMillis = baseTime + 1_200_000L,
                nowEpochMillis = now + 1_000L,
            )
            val after5Arg = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!.reminder
            assertEquals("Monthly Rent (5-arg)", after5Arg.title)
            assertEquals(ReminderRecurrenceCalculator.RULE_MONTHLY, after5Arg.recurrenceRule)

            // Explicit overload updates recurrenceRule and clears it when passed null
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Weekly Rent",
                reminderType = ReminderType.BILL,
                eventEpochMillis = baseTime + 1_800_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                nowEpochMillis = now + 2_000L,
            )
            val afterUpdate = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!.reminder
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, afterUpdate.recurrenceRule)

            coordinator.updateReminder(
                reminderId = reminderId,
                title = "One-Time Rent",
                reminderType = ReminderType.BILL,
                eventEpochMillis = baseTime + 2_400_000L,
                recurrenceRule = null,
                nowEpochMillis = now + 3_000L,
            )
            val afterClear = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!.reminder
            assertEquals("One-Time Rent", afterClear.title)
            assertNull(afterClear.recurrenceRule)
        }

    @Test
    fun `calculator supports multi-month monthly intervals with month-end clamping and rejects invalid intervals`() {
        val utc = ZoneId.of("UTC")

        // Normalization
        assertEquals("FREQ=MONTHLY;INTERVAL=2", ReminderRecurrenceCalculator.normalizeSupportedRule("freq=monthly;interval=2"))
        assertEquals("FREQ=MONTHLY;INTERVAL=3", ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY;INTERVAL=3"))
        assertEquals("FREQ=MONTHLY;INTERVAL=6", ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY;INTERVAL=6"))
        assertEquals("FREQ=MONTHLY;INTERVAL=1", ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY"))
        assertNull(ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY;INTERVAL=0"))
        assertNull(ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY;INTERVAL=-3"))
        assertNull(ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY;INTERVAL=abc"))
        assertNull(ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=MONTHLY;INTERVAL=999"))
        assertNull(ReminderRecurrenceCalculator.normalizeSupportedRule("FREQ=WEEKLY;INTERVAL=2"))

        // Jan 31 + 2 months -> Mar 31
        val jan31 = ZonedDateTime.of(2026, 1, 31, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 3, 31, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = jan31,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_BIMONTHLY,
                nowEpochMillis = jan31 + 1_000L,
                zoneId = utc,
            ),
        )

        // Jan 31 + 3 months -> Apr 30 (clamped)
        assertEquals(
            ZonedDateTime.of(2026, 4, 30, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = jan31,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_QUARTERLY,
                nowEpochMillis = jan31 + 1_000L,
                zoneId = utc,
            ),
        )

        // Jan 31 + 6 months -> Jul 31
        assertEquals(
            ZonedDateTime.of(2026, 7, 31, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = jan31,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_SEMIANNUALLY,
                nowEpochMillis = jan31 + 1_000L,
                zoneId = utc,
            ),
        )

        // Overdue bi-monthly catch-up: Jan 31 completed Apr 15 -> May 31
        val apr15 = ZonedDateTime.of(2026, 4, 15, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        assertEquals(
            ZonedDateTime.of(2026, 5, 31, 9, 0, 0, 0, utc).toInstant().toEpochMilli(),
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = jan31,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_BIMONTHLY,
                nowEpochMillis = apr15,
                zoneId = utc,
            ),
        )
    }

    @Test
    fun `NotificationActionReceiver honors explicit snooze duration extra and validates bounds`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher, zoneId = ZoneId.of("UTC"))
            val now = System.currentTimeMillis()
            val reminderId = "ffffffff-ffff-4fff-8fff-ffffffffffff"
            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Quarterly Insurance",
                eventEpochMillis = now + 2L * 3_600_000L,
                triggerEpochMillis = now + 2L * 3_600_000L,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_QUARTERLY,
            )

            val receiver = createNotificationActionReceiver(dispatcher, coordinator)
            val fifteenMinMillis = 15L * 60_000L
            val beforeCustom = System.currentTimeMillis()
            val customSnoozedUntil = sendSnoozeAndReadUntil(receiver, reminderId, fifteenMinMillis)
            assertTrue(
                customSnoozedUntil in
                    (beforeCustom + fifteenMinMillis - 1_000L)..(System.currentTimeMillis() + fifteenMinMillis + 1_000L),
            )

            val beforeFallback = System.currentTimeMillis()
            val fallbackSnoozedUntil = sendSnoozeAndReadUntil(receiver, reminderId, -100L)
            assertTrue(
                fallbackSnoozedUntil >= beforeFallback + NotificationActionReceiver.DEFAULT_REMINDER_SNOOZE_MILLIS - 1_000L,
            )
        }

    private suspend fun sendSnoozeAndReadUntil(
        receiver: NotificationActionReceiver,
        reminderId: String,
        durationMillis: Long,
    ): Long {
        receiver.onReceive(
            context,
            Intent(NotificationActionContract.ACTION_SNOOZE_REMINDER).apply {
                putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                putExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, durationMillis)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 77)
            },
        )
        receiver.lastAsyncJob?.join()
        return database
            .reminderScheduleDao()
            .getReminderWithSchedules(reminderId)!!
            .schedules
            .single()
            .snoozedUntilMillis!!
    }

    @Test
    fun `NotificationActionReceiver handles bill paid and pay bill actions`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher, zoneId = utc)
            val now = System.currentTimeMillis()
            val reminderId = "eeeeeeee-ffff-4fff-8fff-ffffffffffff"
            val initialEvent = now + 2L * 3_600_000L

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Quarterly Insurance",
                eventEpochMillis = initialEvent,
                triggerEpochMillis = initialEvent,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_QUARTERLY,
            )

            val receiver = createNotificationActionReceiver(dispatcher, coordinator)
            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_MARK_BILL_PAID).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 77)
                },
            )
            receiver.lastAsyncJob?.join()
            val afterPaid = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(ReminderStatus.ACTIVE.name, afterPaid.reminder.status)
            assertEquals(ReminderRecurrenceCalculator.RULE_QUARTERLY, afterPaid.reminder.recurrenceRule)
            assertTrue(afterPaid.reminder.eventEpochMillis > initialEvent)

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_PAY_BILL).apply {
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 77)
                },
            )
            receiver.lastAsyncJob?.join()
            val startedIntent = shadowOf(context as Application).nextStartedActivity
            assertNotNull(startedIntent)
            assertEquals(Intent.ACTION_VIEW, startedIntent.action)
            assertEquals(NotificationActionContract.BILL_PAY_WEB_FALLBACK_URL, startedIntent.dataString)
        }

    @Test
    fun `NotificationActionReceiver routes ACTION_PAY_BILL to UPI handler with CATEGORY_DEFAULT and falls back otherwise`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher, zoneId = utc)
            val receiver = createNotificationActionReceiver(dispatcher, coordinator)
            val shadowPm = shadowOf(context.packageManager)

            val nonDefaultUpiComponent = ComponentName("com.example.upi.nondefault", "com.example.upi.NonDefaultActivity")
            shadowPm.addActivityIfNotPresent(nonDefaultUpiComponent)
            shadowPm.addIntentFilterForActivity(
                nonDefaultUpiComponent,
                IntentFilter(Intent.ACTION_VIEW).apply {
                    addDataScheme("upi")
                },
            )

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_PAY_BILL).apply {
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 78)
                },
            )
            receiver.lastAsyncJob?.join()
            val fallbackIntent = shadowOf(context as Application).nextStartedActivity
            assertNotNull(fallbackIntent)
            assertEquals(Intent.ACTION_VIEW, fallbackIntent.action)
            assertEquals(NotificationActionContract.BILL_PAY_WEB_FALLBACK_URL, fallbackIntent.dataString)

            val defaultUpiComponent = ComponentName("com.example.upi.defaultapp", "com.example.upi.UpiPayActivity")
            shadowPm.addActivityIfNotPresent(defaultUpiComponent)
            shadowPm.addIntentFilterForActivity(
                defaultUpiComponent,
                IntentFilter(Intent.ACTION_VIEW).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addDataScheme("upi")
                },
            )

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_PAY_BILL).apply {
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 79)
                },
            )
            receiver.lastAsyncJob?.join()
            val upiIntent = shadowOf(context as Application).nextStartedActivity
            assertNotNull(upiIntent)
            assertEquals(Intent.ACTION_VIEW, upiIntent.action)
            assertEquals(NotificationActionContract.BILL_PAY_UPI_URI, upiIntent.dataString)
        }

    private fun createNotificationActionReceiver(
        dispatcher: CoroutineDispatcher,
        coordinator: DirectBootScheduleCoordinator,
    ): NotificationActionReceiver =
        NotificationActionReceiver(
            vaultAuthSessionManagerOverride = VaultAuthSessionManager(KeystoreVaultPinStore(context)),
            asyncDispatcher = dispatcher,
            directBootScheduleCoordinatorOverride = coordinator,
            userUnlockedOverride = { true },
        )

    private fun createCoordinator(
        ioDispatcher: CoroutineDispatcher,
        zoneId: ZoneId,
    ): DirectBootScheduleCoordinator {
        lateinit var coordinatorRef: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport =
                    object : SmsRadioTransport {
                        override fun sendSinglePart(
                            subId: Int?,
                            recipientAddress: String,
                            text: String,
                            sentIntent: PendingIntent,
                        ) = Unit

                        override fun sendMultipart(
                            subId: Int?,
                            recipientAddress: String,
                            parts: List<String>,
                            sentIntents: List<PendingIntent>,
                        ) = Unit
                    },
                providerStore = TelephonySmsProviderStore(context, NoOpInboxSorter),
                smsRoleController =
                    object : SmsRoleController {
                        override val packageName: String = context.packageName
                        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): Intent = Intent()

                        override fun createAppInfoSettingsIntent(): Intent = Intent()
                    },
                coordinatorProvider = Provider { coordinatorRef },
                ioDispatcher = ioDispatcher,
            )
        coordinatorRef =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = ioDispatcher,
                zoneIdProvider = { zoneId },
            )
        return coordinatorRef
    }

    private class MutableExactAlarmCapability(
        var allowed: Boolean,
    ) : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = allowed

        override fun createRequestExactAlarmIntent(): Intent = Intent()
    }

    private class MutableUserUnlockedChecker(
        var unlocked: Boolean,
    ) : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean = unlocked
    }

    private class RecordingFallbackWorkScheduler : FallbackWorkScheduler {
        val scheduledDelaysByKey = linkedMapOf<String, Long>()

        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) {
            scheduledDelaysByKey[uniqueKey] = delayMillis
        }

        override fun cancelInexactFallbackWork(uniqueKey: String) {
            scheduledDelaysByKey.remove(uniqueKey)
        }
    }

    private object NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun requestDebouncedRefreshIfAuthorized() = Unit
    }
}
