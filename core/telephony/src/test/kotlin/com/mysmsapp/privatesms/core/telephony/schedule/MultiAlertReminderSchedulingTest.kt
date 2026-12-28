package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MultiAlertReminderSchedulingTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper
    private lateinit var exactAlarmCapability: MutableExactAlarmCapability
    private lateinit var userUnlockedChecker: MutableUserUnlockedChecker
    private lateinit var fallbackWorkScheduler: RecordingFallbackWorkScheduler
    private var reminderDaoGetCount: Int = 0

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
        dbFile = File(context.cacheDir, "multi_alert_reminders_${System.nanoTime()}.db").apply { delete() }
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
        reminderDaoGetCount = 0
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `scheduleReminder multi-alert deduplicates triggers, skips past triggers, and arms deterministic schedule IDs`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val eventTime = now + 5 * ONE_DAY_MILLIS
            val pastTrigger = now - ONE_HOUR_MILLIS
            val earlyTrigger = eventTime - 3 * ONE_DAY_MILLIS
            val reminderId = "11111111-1111-4111-8111-111111111111"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Credit Card Bill",
                eventEpochMillis = eventTime,
                triggerEpochMillisList = listOf(eventTime, pastTrigger, earlyTrigger, earlyTrigger),
                nowEpochMillis = now,
            )

            val bundle = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            val sortedSchedules = bundle.schedules.sortedBy { it.triggerEpochMillis }
            assertEquals(listOf(earlyTrigger, eventTime), sortedSchedules.map { it.triggerEpochMillis })
            assertEquals(
                listOf(
                    expectedScheduleId(reminderId, earlyTrigger),
                    expectedScheduleId(reminderId, eventTime),
                ),
                sortedSchedules.map { it.scheduleId },
            )

            val armedEntries = directBootIndexStore.readEntries().sortedBy { it.triggerEpochMillis }
            assertEquals(2, armedEntries.size)
            assertEquals(sortedSchedules.map { it.scheduleId }, armedEntries.map { it.scheduleUuid })

            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(2, shadowOf(alarmManager).scheduledAlarms.size)
        }

    @Test
    fun `updateReminder preserves existing relative alert offsets and cancels replaced alarms`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val initialEvent = now + 5 * ONE_DAY_MILLIS
            val threeDaysBefore = initialEvent - 3 * ONE_DAY_MILLIS
            val reminderId = "22222222-2222-4222-8222-222222222222"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Power Bill",
                eventEpochMillis = initialEvent,
                triggerEpochMillisList = listOf(threeDaysBefore, initialEvent),
                nowEpochMillis = now,
            )
            val initialScheduleIds =
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(reminderId)!!
                    .schedules
                    .mapTo(HashSet()) { it.scheduleId }

            val shiftedEvent = initialEvent + ONE_DAY_MILLIS
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Power Bill Updated",
                reminderType = ReminderType.BILL,
                eventEpochMillis = shiftedEvent,
                nowEpochMillis = now + 60_000L,
            )

            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            val expectedTriggers = listOf(shiftedEvent - 3 * ONE_DAY_MILLIS, shiftedEvent)
            assertEquals("Power Bill Updated", updated.reminder.title)
            assertEquals(expectedTriggers, updated.schedules.map { it.triggerEpochMillis }.sorted())

            val armedEntries = directBootIndexStore.readEntries()
            assertEquals(2, armedEntries.size)
            assertTrue(armedEntries.none { it.scheduleUuid in initialScheduleIds })

            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val scheduledTriggerTimes = shadowOf(alarmManager).scheduledAlarms.map { it.triggerAtTime }.sorted()
            assertEquals(expectedTriggers, scheduledTriggerTimes)
        }

    @Test
    fun `updateReminder with explicit multi-trigger list replaces schedules and cancels removed alarms`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val eventTime = now + 4 * ONE_DAY_MILLIS
            val reminderId = "33333333-3333-4333-8333-333333333333"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.TRAVEL,
                title = "Flight to BLR",
                eventEpochMillis = eventTime,
                triggerEpochMillisList = listOf(eventTime - ONE_DAY_MILLIS, eventTime - 3 * ONE_HOUR_MILLIS, eventTime),
                nowEpochMillis = now,
            )
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(3, shadowOf(alarmManager).scheduledAlarms.size)

            val newTriggers = listOf(eventTime - 2 * ONE_HOUR_MILLIS, eventTime)
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Flight to BLR (Gate 4)",
                reminderType = ReminderType.TRAVEL,
                eventEpochMillis = eventTime,
                triggerEpochMillisList = newTriggers,
                nowEpochMillis = now + 60_000L,
            )

            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(newTriggers, updated.schedules.map { it.triggerEpochMillis }.sorted())
            assertEquals(2, directBootIndexStore.readEntries().size)
            assertEquals(newTriggers, shadowOf(alarmManager).scheduledAlarms.map { it.triggerAtTime }.sorted())
        }

    @Test
    fun `markReminderCompleted preserves every unique relative lead time on recurring multi-alert reminder`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val eventTime = ZonedDateTime.of(2026, 6, 15, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val now = eventTime - 5 * ONE_DAY_MILLIS
            val reminderId = "44444444-4444-4444-8444-444444444444"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Broadband Bill",
                eventEpochMillis = eventTime,
                triggerEpochMillisList = listOf(eventTime - 3 * ONE_DAY_MILLIS, eventTime - 3 * ONE_HOUR_MILLIS, eventTime),
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
            )

            val completedAt = eventTime + 5_000L
            coordinator.markReminderCompleted(reminderId, nowEpochMillis = completedAt)

            val nextEvent = ZonedDateTime.of(2026, 7, 15, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val expectedNextTriggers =
                listOf(
                    nextEvent - 3 * ONE_DAY_MILLIS,
                    nextEvent - 3 * ONE_HOUR_MILLIS,
                    nextEvent,
                )
            val bundle = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertEquals(ReminderStatus.ACTIVE.name, bundle.reminder.status)
            assertEquals(nextEvent, bundle.reminder.eventEpochMillis)
            assertEquals(expectedNextTriggers, bundle.schedules.map { it.triggerEpochMillis }.sorted())
            assertEquals(3, directBootIndexStore.readEntries().size)

            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(expectedNextTriggers, shadowOf(alarmManager).scheduledAlarms.map { it.triggerAtTime }.sorted())
        }

    @Test
    fun `reconcileAll cancels orphaned reminder alarms and prunes stale Direct Boot index entries`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val eventTime = now + 2 * ONE_DAY_MILLIS
            val reminderId = "55555555-5555-4555-8555-555555555555"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.CUSTOM,
                title = "Dentist",
                eventEpochMillis = eventTime,
                triggerEpochMillisList = listOf(eventTime - ONE_HOUR_MILLIS, eventTime),
                nowEpochMillis = now,
            )

            // Inject a stale orphaned :edit alarm into AlarmManager, FallbackWorkScheduler, and Direct Boot index
            val staleEditScheduleId =
                UUID
                    .nameUUIDFromBytes("privatesms:rem-sched:$reminderId:edit".toByteArray())
                    .toString()
                    .lowercase()
            val staleTriggerTime = eventTime + ONE_HOUR_MILLIS
            val staleEntry =
                DirectBootTriggerEntry(
                    scheduleUuid = staleEditScheduleId,
                    triggerEpochMillis = staleTriggerTime,
                    itemType = DirectBootItemType.CUSTOM_REMINDER,
                )
            directBootIndexStore.upsertEntry(staleEntry, now)
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val stalePendingIntent =
                AlarmTriggerIntentFactory.createAlarmPendingIntent(
                    context = context,
                    itemType = DirectBootItemType.CUSTOM_REMINDER,
                    scheduleUuid = staleEditScheduleId,
                )
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, staleTriggerTime, stalePendingIntent)
            val staleWorkKey = "${DirectBootItemType.CUSTOM_REMINDER.name}:$staleEditScheduleId"
            fallbackWorkScheduler.scheduleInexactFallbackWork(staleWorkKey, ONE_HOUR_MILLIS)

            assertEquals(3, directBootIndexStore.readEntries().size)
            assertEquals(3, shadowOf(alarmManager).scheduledAlarms.size)

            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 1_000L)

            val remainingEntries = directBootIndexStore.readEntries()
            assertEquals(2, remainingEntries.size)
            assertTrue(remainingEntries.none { it.scheduleUuid == staleEditScheduleId })
            assertFalse(staleWorkKey in fallbackWorkScheduler.scheduledDelaysByKey)
            assertEquals(
                listOf(eventTime - ONE_HOUR_MILLIS, eventTime),
                shadowOf(alarmManager).scheduledAlarms.map { it.triggerAtTime }.sorted(),
            )
        }

    @Test
    fun `scheduleReminder validates scheduleId before exact-alarm refresh and skips DAO on empty triggers`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val pastEventTime = now - ONE_HOUR_MILLIS
            val reminderId = "66666666-6666-4666-8666-666666666666"
            val exactChecksBefore = exactAlarmCapability.checkCount

            // Empty/past-only trigger list returns early with zero DAO or exact-alarm capability lookups
            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Past Bill",
                eventEpochMillis = pastEventTime,
                triggerEpochMillisList = listOf(pastEventTime - ONE_HOUR_MILLIS, pastEventTime),
                nowEpochMillis = now,
            )
            assertEquals(0, reminderDaoGetCount)
            assertEquals(exactChecksBefore, exactAlarmCapability.checkCount)

            // Single-trigger overload validates scheduleId UUID before refreshing exact-alarm capability
            var thrown: Throwable? = null
            try {
                coordinator.scheduleReminder(
                    reminderId = reminderId,
                    scheduleId = "not-a-valid-uuid",
                    reminderType = ReminderType.BILL,
                    title = "Invalid Schedule ID Bill",
                    eventEpochMillis = now + ONE_DAY_MILLIS,
                    triggerEpochMillis = now + ONE_HOUR_MILLIS,
                    nowEpochMillis = now,
                )
            } catch (e: IllegalArgumentException) {
                thrown = e
            }
            assertTrue(thrown is IllegalArgumentException)
            assertEquals(1, reminderDaoGetCount)
            assertEquals(exactChecksBefore, exactAlarmCapability.checkCount)
        }

    private fun expectedScheduleId(
        reminderId: String,
        triggerEpochMillis: Long,
    ): String =
        UUID
            .nameUUIDFromBytes("privatesms:rem-sched:${reminderId.lowercase()}:$triggerEpochMillis".toByteArray())
            .toString()
            .lowercase()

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
                reminderDaoProvider =
                    Provider<ReminderScheduleDao> {
                        reminderDaoGetCount += 1
                        database.reminderScheduleDao()
                    },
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
        var checkCount: Int = 0
            private set

        override fun canScheduleExactAlarms(): Boolean {
            checkCount += 1
            return allowed
        }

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

    companion object {
        private const val ONE_HOUR_MILLIS = 60L * 60_000L
        private const val ONE_DAY_MILLIS = 24L * ONE_HOUR_MILLIS
    }
}
