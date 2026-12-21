package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN126ReminderAlarmEligibilityGuardsTest {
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
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "wave_n126_reminder_guards.db").apply { delete() }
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
    fun `onAlarmTriggered suppresses non-ACTIVE reminders and cleans up Direct Boot entry`() =
        runTest {
            val now = 1_765_700_000_000L
            val coordinator = createCoordinator()
            val statuses =
                listOf(
                    ReminderStatus.SUGGESTED to "11111111-1111-4111-8111-111111111101",
                    ReminderStatus.COMPLETED to "11111111-1111-4111-8111-111111111102",
                    ReminderStatus.DISMISSED to "11111111-1111-4111-8111-111111111103",
                )

            for ((status, scheduleId) in statuses) {
                insertReminderAndSchedule(
                    scheduleId = scheduleId,
                    status = status,
                    triggerEpochMillis = now - 5_000L,
                    nowEpochMillis = now - 60_000L,
                )
                val entry =
                    DirectBootTriggerEntry(
                        scheduleUuid = scheduleId,
                        triggerEpochMillis = now - 5_000L,
                        itemType = DirectBootItemType.BILL_REMINDER,
                    )
                directBootIndexStore.upsertEntry(entry, now - 60_000L)
                val workKey = "${DirectBootItemType.BILL_REMINDER.name}:$scheduleId"
                fallbackWorkScheduler.scheduleInexactFallbackWork(workKey, 1_000L)

                coordinator.onAlarmTriggered(
                    itemType = DirectBootItemType.BILL_REMINDER,
                    scheduleUuid = scheduleId,
                    nowEpochMillis = now,
                )

                val schedule = database.reminderScheduleDao().getScheduleById(scheduleId)
                assertNotNull("Schedule row should remain intact for $status", schedule)
                assertNull("firedAtEpochMillis must stay null for $status", schedule!!.firedAtEpochMillis)
                assertFalse(
                    "Direct Boot entry must be removed for $status",
                    directBootIndexStore.readEntries().any { it.scheduleUuid == scheduleId },
                )
                assertTrue(
                    "Fallback work must be cancelled for $status",
                    workKey in fallbackWorkScheduler.cancelledKeys,
                )
            }

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)
            assertEquals(0, coordinator.armedDirectBootCount.value)
        }

    @Test
    fun `onAlarmTriggered twice for same due active schedule posts exactly one notification`() =
        runTest {
            val now = 1_765_700_100_000L
            val scheduleId = "33333333-3333-4333-8333-333333333301"
            val coordinator = createCoordinator()

            insertReminderAndSchedule(
                scheduleId = scheduleId,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = now - 1_000L,
                nowEpochMillis = now - 60_000L,
            )
            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = now - 1_000L,
                    itemType = DirectBootItemType.BILL_REMINDER,
                ),
                now - 60_000L,
            )

            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.BILL_REMINDER,
                scheduleUuid = scheduleId,
                nowEpochMillis = now,
            )
            val firstFiredAt = database.reminderScheduleDao().getScheduleById(scheduleId)?.firedAtEpochMillis
            assertEquals(now, firstFiredAt)

            // Second trigger arrives later (e.g., duplicate OS alarm or delayed fallback)
            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.BILL_REMINDER,
                scheduleUuid = scheduleId,
                nowEpochMillis = now + 5_000L,
            )

            val secondFiredAt = database.reminderScheduleDao().getScheduleById(scheduleId)?.firedAtEpochMillis
            assertEquals("Original firedAtEpochMillis must not be overwritten", now, secondFiredAt)

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
            assertTrue(directBootIndexStore.readEntries().isEmpty())
            assertEquals(0, coordinator.armedDirectBootCount.value)
        }

    @Test
    fun `onAlarmTriggered for snoozed future reminder preserves Direct Boot entry and re-arms alarm and fallback`() =
        runTest {
            val now = 1_765_700_200_000L
            val oldTrigger = now - 1_000L
            val snoozedUntil = now + 1_800_000L
            val scheduleId = "55555555-5555-4555-8555-555555555501"

            exactAlarmCapability.allowed = false
            ShadowAlarmManager.setCanScheduleExactAlarms(false)
            val coordinator = createCoordinator()

            insertReminderAndSchedule(
                scheduleId = scheduleId,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = oldTrigger,
                snoozedUntilMillis = snoozedUntil,
                nowEpochMillis = now - 60_000L,
            )
            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = oldTrigger,
                    itemType = DirectBootItemType.BILL_REMINDER,
                ),
                now - 60_000L,
            )

            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.BILL_REMINDER,
                scheduleUuid = scheduleId,
                nowEpochMillis = now,
            )

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)

            val schedule = database.reminderScheduleDao().getScheduleById(scheduleId)!!
            assertNull(schedule.firedAtEpochMillis)
            assertEquals(snoozedUntil, schedule.snoozedUntilMillis)

            val entries = directBootIndexStore.readEntries()
            assertEquals(1, entries.size)
            assertEquals(scheduleId, entries.single().scheduleUuid)
            assertEquals(snoozedUntil, entries.single().triggerEpochMillis)
            assertEquals(1, coordinator.armedDirectBootCount.value)

            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val scheduledAlarm = shadowOf(alarmManager).scheduledAlarms.lastOrNull()
            assertNotNull("AlarmManager must be re-armed for snoozedUntilMillis", scheduledAlarm)
            assertEquals(snoozedUntil, scheduledAlarm!!.triggerAtTime)

            val workKey = "${DirectBootItemType.BILL_REMINDER.name}:$scheduleId"
            assertEquals(snoozedUntil - now, fallbackWorkScheduler.scheduledDelaysByKey[workKey])
        }

    @Test
    fun `onAlarmTriggered for unsnoozed future trigger re-arms exact alarm without firing`() =
        runTest {
            val now = 1_765_700_250_000L
            val futureTrigger = now + 600_000L
            val scheduleId = "55555555-5555-4555-8555-555555555502"
            val coordinator = createCoordinator()

            insertReminderAndSchedule(
                scheduleId = scheduleId,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = futureTrigger,
                nowEpochMillis = now - 10_000L,
            )
            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = futureTrigger,
                    itemType = DirectBootItemType.TRAVEL_REMINDER,
                ),
                now - 10_000L,
            )

            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.TRAVEL_REMINDER,
                scheduleUuid = scheduleId,
                nowEpochMillis = now,
            )

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertEquals(0, shadowOf(notificationManager).allNotifications.size)
            assertNull(database.reminderScheduleDao().getScheduleById(scheduleId)!!.firedAtEpochMillis)
            assertEquals(1, directBootIndexStore.readEntries().size)
            assertEquals(futureTrigger, directBootIndexStore.readEntries().single().triggerEpochMillis)

            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val scheduledAlarm = shadowOf(alarmManager).scheduledAlarms.lastOrNull()
            assertNotNull(scheduledAlarm)
            assertEquals(futureTrigger, scheduledAlarm!!.triggerAtTime)
        }

    @Test
    fun `reconcileAll with firedInDirectBoot true hydrates active schedule even before effectiveTrigger`() =
        runTest {
            val now = 1_765_700_300_000L
            val futureTrigger = now + 120_000L
            val scheduleId = "77777777-7777-4777-8777-777777777701"
            val coordinator = createCoordinator()

            insertReminderAndSchedule(
                scheduleId = scheduleId,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = futureTrigger,
                nowEpochMillis = now - 60_000L,
            )
            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = futureTrigger,
                    itemType = DirectBootItemType.BILL_REMINDER,
                    firedWhileLocked = true,
                ),
                now - 60_000L,
            )

            coordinator.reconcileAll(ReconcileReason.USER_UNLOCKED, nowEpochMillis = now)

            val schedule = database.reminderScheduleDao().getScheduleById(scheduleId)!!
            assertEquals(now, schedule.firedAtEpochMillis)
            assertTrue(schedule.firedInDirectBoot)

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `onAlarmTriggered racing with reconcileAll serializes under reconcileMutex and fires once`() =
        runTest {
            val now = 1_765_700_400_000L
            val scheduleId = "99999999-9999-4999-8999-999999999901"

            insertReminderAndSchedule(
                scheduleId = scheduleId,
                status = ReminderStatus.ACTIVE,
                triggerEpochMillis = now - 1_000L,
                nowEpochMillis = now - 60_000L,
            )
            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = now - 1_000L,
                    itemType = DirectBootItemType.BILL_REMINDER,
                ),
                now - 60_000L,
            )

            val markFiredCalls = AtomicInteger(0)
            val enteredFirstLookup = CompletableDeferred<Unit>()
            val baseDao = database.reminderScheduleDao()
            val delayingDao =
                object : ReminderScheduleDao by baseDao {
                    override suspend fun getScheduleById(scheduleId: String): ReminderScheduleEntity? {
                        val row = baseDao.getScheduleById(scheduleId)
                        enteredFirstLookup.complete(Unit)
                        delay(40L)
                        return row
                    }

                    override suspend fun markScheduleFired(
                        scheduleId: String,
                        firedAtEpochMillis: Long,
                        firedInDirectBoot: Boolean,
                        updatedAtEpochMillis: Long,
                    ) {
                        markFiredCalls.incrementAndGet()
                        baseDao.markScheduleFired(
                            scheduleId = scheduleId,
                            firedAtEpochMillis = firedAtEpochMillis,
                            firedInDirectBoot = firedInDirectBoot,
                            updatedAtEpochMillis = updatedAtEpochMillis,
                        )
                    }
                }

            val executor = Executors.newFixedThreadPool(2)
            val multiThreadDispatcher = executor.asCoroutineDispatcher()
            try {
                val coordinator =
                    createCoordinator(
                        reminderDaoProvider = Provider { delayingDao },
                        ioDispatcher = multiThreadDispatcher,
                    )

                val alarmJob =
                    async(multiThreadDispatcher) {
                        coordinator.onAlarmTriggered(
                            itemType = DirectBootItemType.BILL_REMINDER,
                            scheduleUuid = scheduleId,
                            nowEpochMillis = now,
                        )
                    }
                val reconcileJob =
                    async(multiThreadDispatcher) {
                        enteredFirstLookup.await()
                        coordinator.reconcileAll(
                            reason = ReconcileReason.FOREGROUND_RESUME,
                            nowEpochMillis = now,
                        )
                    }
                awaitAll(alarmJob, reconcileJob)

                assertEquals("markScheduleFired must be invoked exactly once", 1, markFiredCalls.get())
                val notificationManager = context.getSystemService(NotificationManager::class.java)
                assertEquals(1, shadowOf(notificationManager).allNotifications.size)
            } finally {
                multiThreadDispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `onAlarmTriggered while locked posts single redacted alert without touching credential-encrypted DAOs`() =
        runTest {
            val now = 1_765_700_500_000L
            val scheduleId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbb01"
            userUnlockedChecker.unlocked = false

            directBootIndexStore.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = now - 1_000L,
                    itemType = DirectBootItemType.TRAVEL_REMINDER,
                ),
                now - 60_000L,
            )

            val coordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    userUnlockedChecker = userUnlockedChecker,
                    fallbackWorkScheduler = fallbackWorkScheduler,
                    reminderDaoProvider =
                        Provider {
                            error("Credential-encrypted ReminderScheduleDao must not be dereferenced while locked")
                        },
                    ledgerDaoProvider =
                        Provider {
                            error("Credential-encrypted ScheduledMessageLedgerDao must not be dereferenced while locked")
                        },
                    radioDispatcherProvider =
                        Provider {
                            error("ScheduledSmsRadioDispatcher must not be dereferenced while locked")
                        },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.TRAVEL_REMINDER,
                scheduleUuid = scheduleId,
                nowEpochMillis = now,
            )
            // Second locked trigger must not repost
            coordinator.onAlarmTriggered(
                itemType = DirectBootItemType.TRAVEL_REMINDER,
                scheduleUuid = scheduleId,
                nowEpochMillis = now + 2_000L,
            )

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
            assertTrue(directBootIndexStore.readEntries().single().firedWhileLocked)
        }

    private suspend fun insertReminderAndSchedule(
        scheduleId: String,
        status: ReminderStatus,
        triggerEpochMillis: Long,
        snoozedUntilMillis: Long? = null,
        nowEpochMillis: Long,
    ) {
        val reminderId = "22222222-2222-4222-8222-${scheduleId.takeLast(12)}"
        val reminder =
            ReminderEntity(
                reminderId = reminderId,
                reminderType = ReminderType.BILL.name,
                title = "Electricity Bill Due",
                providerName = "BESCOM",
                eventEpochMillis = triggerEpochMillis + 3_600_000L,
                amountPaise = 125_000L,
                referenceCode = "BL-4421",
                status = status.name,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        val schedule =
            ReminderScheduleEntity(
                scheduleId = scheduleId,
                reminderId = reminderId,
                triggerEpochMillis = triggerEpochMillis,
                exactAlarmGranted = true,
                snoozedUntilMillis = snoozedUntilMillis,
                createdAtEpochMillis = nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        database.reminderScheduleDao().upsertReminderWithSchedule(reminder, schedule)
    }

    private fun createCoordinator(
        reminderDaoProvider: Provider<ReminderScheduleDao> =
            Provider { database.reminderScheduleDao() },
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker = userUnlockedChecker,
            fallbackWorkScheduler = fallbackWorkScheduler,
            reminderDaoProvider = reminderDaoProvider,
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider =
                Provider {
                    error("ScheduledSmsRadioDispatcher should not be invoked for reminder tests")
                },
            ioDispatcher = ioDispatcher,
        )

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
        val cancelledKeys = mutableListOf<String>()

        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) {
            scheduledDelaysByKey[uniqueKey] = delayMillis
        }

        override fun cancelInexactFallbackWork(uniqueKey: String) {
            scheduledDelaysByKey.remove(uniqueKey)
            cancelledKeys += uniqueKey
        }
    }
}
