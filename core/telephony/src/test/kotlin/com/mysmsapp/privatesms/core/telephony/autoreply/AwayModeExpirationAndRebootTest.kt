package com.mysmsapp.privatesms.core.telephony.autoreply

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduleLifecycleReceiver
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.robolectric.annotation.Config
import java.io.File
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AwayModeExpirationAndRebootTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var store: AwayModePreferencesStore
    private lateinit var statusNotifier: RecordingStatusNotifier
    private lateinit var expirationScheduler: RecordingExpirationScheduler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        val config =
            Configuration
                .Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setExecutor(SynchronousExecutor())
                .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)

        dbFile = File(context.cacheDir, "away_mode_exp_reboot_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        store = AwayModePreferencesStore(appMetadataDao = database.appMetadataDao(), isUserUnlocked = { true })
        statusNotifier = RecordingStatusNotifier()
        expirationScheduler = RecordingExpirationScheduler()
    }

    @After
    fun tearDown() {
        AwayModeExpirationWorker.testReconcilerOverride = null
        AwayModeExpirationWorker.testClockEpochMsOverride = null
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun `WorkManagerAwayModeExpirationScheduler enqueues replaces and cancels unique expiration work`() {
        val scheduler = WorkManagerAwayModeExpirationScheduler(context)
        val workManager = WorkManager.getInstance(context)
        val now = 1_750_000_000_000L

        scheduler.scheduleExpiration(expiresAtEpochMillis = now + 30 * 60_000L, nowEpochMillis = now)
        val initialInfos = workManager.getWorkInfosForUniqueWork(AwayModeExpirationWorker.UNIQUE_WORK_NAME).get()
        assertEquals(1, initialInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, initialInfos.single().state)
        assertTrue(AwayModeExpirationWorker.WORK_TAG in initialInfos.single().tags)
        val firstId = initialInfos.single().id

        // Changing duration replaces the pending unique work with a new request
        scheduler.scheduleExpiration(expiresAtEpochMillis = now + 120 * 60_000L, nowEpochMillis = now)
        val replacedInfos = workManager.getWorkInfosForUniqueWork(AwayModeExpirationWorker.UNIQUE_WORK_NAME).get()
        assertEquals(1, replacedInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, replacedInfos.single().state)
        assertTrue(
            "Expected ExistingWorkPolicy.REPLACE to enqueue a new WorkRequest ID",
            replacedInfos.single().id != firstId,
        )

        // Cancelling removes/cancels the unique work
        scheduler.cancelExpiration()
        val cancelledInfos = workManager.getWorkInfosForUniqueWork(AwayModeExpirationWorker.UNIQUE_WORK_NAME).get()
        assertTrue(
            cancelledInfos.isEmpty() || cancelledInfos.all { it.state == WorkInfo.State.CANCELLED },
        )
    }

    @Test
    fun `AwayModeExpirationWorker disables Away Mode clears expiry and cancels notification when expired`() =
        runTest {
            val baseTime = 1_750_000_000_000L
            val expiryTime = baseTime + 30 * 60_000L
            store.setEnabled(true, nowMillis = baseTime)
            store.setExpiresAtEpochMillis(expiryTime, nowMillis = baseTime)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { expiryTime },
                )
            AwayModeExpirationWorker.testReconcilerOverride = reconciler
            AwayModeExpirationWorker.testClockEpochMsOverride = { expiryTime }

            val worker = TestListenableWorkerBuilder<AwayModeExpirationWorker>(context).build()
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            val persisted = store.loadSettings()
            assertFalse(persisted.isEnabled)
            assertNull(persisted.expiresAtEpochMillis)
            assertEquals(1, statusNotifier.cancelCount)
            assertNull(statusNotifier.lastShown)
            assertEquals(1, expirationScheduler.cancelCount)
        }

    @Test
    fun `AwayModeExpirationWorker stale-job guard preserves newer future expiry and reschedules`() =
        runTest {
            val baseTime = 1_750_000_000_000L
            val oldExpiry = baseTime + 30 * 60_000L
            val extendedExpiry = baseTime + 120 * 60_000L
            store.setEnabled(true, nowMillis = baseTime)
            store.setExpiresAtEpochMillis(extendedExpiry, nowMillis = baseTime + 10 * 60_000L)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { oldExpiry },
                )
            AwayModeExpirationWorker.testReconcilerOverride = reconciler
            AwayModeExpirationWorker.testClockEpochMsOverride = { oldExpiry }

            val worker = TestListenableWorkerBuilder<AwayModeExpirationWorker>(context).build()
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            val persisted = store.loadSettings()
            assertTrue("Extended Away Mode session must remain enabled", persisted.isEnabled)
            assertEquals(extendedExpiry, persisted.expiresAtEpochMillis)
            assertEquals(0, statusNotifier.cancelCount)
            assertNotNull(statusNotifier.lastShown)
            assertEquals(listOf(extendedExpiry), expirationScheduler.scheduledExpiries)
        }

    @Test
    fun `AwayModeExpirationWorker stale-job guard preserves session switched to indefinite`() =
        runTest {
            val baseTime = 1_750_000_000_000L
            val oldExpiry = baseTime + 30 * 60_000L
            store.setEnabled(true, nowMillis = baseTime)
            store.setExpiresAtEpochMillis(null, nowMillis = baseTime + 5 * 60_000L)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { oldExpiry },
                )
            AwayModeExpirationWorker.testReconcilerOverride = reconciler
            AwayModeExpirationWorker.testClockEpochMsOverride = { oldExpiry }

            val worker = TestListenableWorkerBuilder<AwayModeExpirationWorker>(context).build()
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            val persisted = store.loadSettings()
            assertTrue("Indefinite Away Mode session must remain enabled", persisted.isEnabled)
            assertNull(persisted.expiresAtEpochMillis)
            assertEquals(0, statusNotifier.cancelCount)
            assertEquals(true, statusNotifier.lastShown?.isEnabled)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())
            assertEquals(1, expirationScheduler.cancelCount)
        }

    @Test
    fun `reconcile preserves active recurring schedule notification and schedules window end when manual expiry elapses`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mondayAt0830 = ZonedDateTime.of(2026, 6, 1, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt0900 = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            store.setEnabled(true, nowMillis = mondayAt0830 - 60 * 60_000L)
            store.setExpiresAtEpochMillis(mondayAt0830 - 5 * 60_000L, nowMillis = mondayAt0830 - 60 * 60_000L)
            store.upsertScheduleRule(
                AwayModeScheduleRule(
                    id = "commute",
                    label = "Morning Commute",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                ),
                nowMillis = mondayAt0830 - 60 * 60_000L,
            )

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { mondayAt0830 },
                    zoneIdProvider = { utc },
                )

            val reconciled = reconciler.reconcile(mondayAt0830)
            assertFalse(reconciled.isEnabled)
            assertNull(reconciled.expiresAtEpochMillis)
            assertEquals(0, statusNotifier.cancelCount)
            assertNotNull(statusNotifier.lastShown)
            assertEquals(listOf(mondayAt0900), expirationScheduler.scheduledExpiries)
            assertEquals(0, expirationScheduler.cancelCount)
        }

    @Test
    fun `AwayModeExpirationWorker dismisses notification and cancels expiration when recurring schedule ends`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mondayAt0900 = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            store.upsertScheduleRule(
                AwayModeScheduleRule(
                    id = "commute",
                    label = "Morning Commute",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                ),
                nowMillis = mondayAt0900 - 30 * 60_000L,
            )

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { mondayAt0900 },
                    zoneIdProvider = { utc },
                )
            AwayModeExpirationWorker.testReconcilerOverride = reconciler
            AwayModeExpirationWorker.testClockEpochMsOverride = { mondayAt0900 }

            val worker = TestListenableWorkerBuilder<AwayModeExpirationWorker>(context).build()
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(1, statusNotifier.cancelCount)
            assertNull(statusNotifier.lastShown)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())
            assertEquals(1, expirationScheduler.cancelCount)
        }

    @Test
    fun `reconcile transitions notification and schedules next expiration for back-to-back and overlapping schedules`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mondayAt0845 = ZonedDateTime.of(2026, 6, 1, 8, 45, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt0900 = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt1200 = ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
            val firstRule =
                AwayModeScheduleRule(
                    id = "commute",
                    label = "Commute",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                )
            val adjacentRule =
                AwayModeScheduleRule(
                    id = "focus",
                    label = "Deep Work",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 9 * 60,
                    endMinutesOfDay = 12 * 60,
                    preset = AwayModePreset.MEETING,
                )
            store.setScheduleRules(listOf(firstRule, adjacentRule), nowMillis = mondayAt0845)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { mondayAt0900 },
                    zoneIdProvider = { utc },
                )

            reconciler.reconcile(mondayAt0900)
            assertEquals(0, statusNotifier.cancelCount)
            assertNotNull(statusNotifier.lastShown)
            assertEquals(listOf(mondayAt1200), expirationScheduler.scheduledExpiries)
            assertEquals(0, expirationScheduler.cancelCount)

            // Overlapping rule (08:30..11:00) takes over at 09:00 when 08:00..09:00 ends
            val mondayAt1100 = ZonedDateTime.of(2026, 6, 1, 11, 0, 0, 0, utc).toInstant().toEpochMilli()
            val overlappingRule = adjacentRule.copy(id = "overlap", startMinutesOfDay = 8 * 60 + 30, endMinutesOfDay = 11 * 60)
            store.setScheduleRules(listOf(firstRule, overlappingRule), nowMillis = mondayAt0845)

            reconciler.reconcile(mondayAt0845)
            assertEquals(mondayAt0900, expirationScheduler.scheduledExpiries.last())

            reconciler.reconcile(mondayAt0900)
            assertEquals(mondayAt1100, expirationScheduler.scheduledExpiries.last())
            assertEquals(0, statusNotifier.cancelCount)
            assertEquals(0, expirationScheduler.cancelCount)
        }

    @Test
    fun `ScheduleLifecycleReceiver on BOOT_COMPLETED restores notification and reschedules future expiry when active`() =
        runTest {
            val now = 1_750_000_000_000L
            val futureExpiry = now + 45 * 60_000L
            store.setEnabled(true, nowMillis = now - 15 * 60_000L)
            store.setActivePreset(AwayModePreset.MEETING, nowMillis = now - 15 * 60_000L)
            store.setExpiresAtEpochMillis(futureExpiry, nowMillis = now - 15 * 60_000L)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { now },
                )
            val receiver =
                ScheduleLifecycleReceiver(
                    coordinator = createDirectBootCoordinator(),
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                    awayModeReconciler = reconciler,
                )

            receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

            val persisted = store.loadSettings()
            assertTrue(persisted.isEnabled)
            assertEquals(futureExpiry, persisted.expiresAtEpochMillis)
            assertEquals(AwayModePreset.MEETING, statusNotifier.lastShown?.activePreset)
            assertEquals(0, statusNotifier.cancelCount)
            assertEquals(listOf(futureExpiry), expirationScheduler.scheduledExpiries)
        }

    @Test
    fun `ScheduleLifecycleReceiver on BOOT_COMPLETED disables expired Away Mode clears timestamp and cancels notification`() =
        runTest {
            val now = 1_750_000_000_000L
            val pastExpiry = now - 10 * 60_000L
            store.setEnabled(true, nowMillis = now - 60 * 60_000L)
            store.setExpiresAtEpochMillis(pastExpiry, nowMillis = now - 60 * 60_000L)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { now },
                )
            val receiver =
                ScheduleLifecycleReceiver(
                    coordinator = createDirectBootCoordinator(),
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                    awayModeReconciler = reconciler,
                )

            receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

            val persisted = store.loadSettings()
            assertFalse(persisted.isEnabled)
            assertNull(persisted.expiresAtEpochMillis)
            assertEquals(1, statusNotifier.cancelCount)
            assertNull(statusNotifier.lastShown)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())
            assertEquals(1, expirationScheduler.cancelCount)
        }

    @Test
    fun `ScheduleLifecycleReceiver on LOCKED_BOOT_COMPLETED skips Away Mode credential-encrypted reconciliation`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now)
            store.setExpiresAtEpochMillis(now + 60 * 60_000L, nowMillis = now)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { false },
                    clockMillis = { now },
                )
            val receiver =
                ScheduleLifecycleReceiver(
                    coordinator = createDirectBootCoordinator(userUnlocked = false),
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                    awayModeReconciler = reconciler,
                )

            receiver.onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))

            assertNull(statusNotifier.lastShown)
            assertEquals(0, statusNotifier.cancelCount)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())
            assertEquals(0, expirationScheduler.cancelCount)
        }

    @Test
    fun `ScheduleLifecycleReceiver on USER_UNLOCKED restores active indefinite Away Mode notification`() =
        runTest {
            val now = 1_750_000_000_000L
            store.setEnabled(true, nowMillis = now - 60_000L)
            store.setActivePreset(AwayModePreset.VACATION, nowMillis = now - 60_000L)

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { now },
                )
            val receiver =
                ScheduleLifecycleReceiver(
                    coordinator = createDirectBootCoordinator(),
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                    awayModeReconciler = reconciler,
                )

            receiver.onReceive(context, Intent(Intent.ACTION_USER_UNLOCKED))

            assertEquals(AwayModePreset.VACATION, statusNotifier.lastShown?.activePreset)
            assertEquals(0, statusNotifier.cancelCount)
            assertTrue(expirationScheduler.scheduledExpiries.isEmpty())
            assertEquals(1, expirationScheduler.cancelCount)
        }

    @Test
    fun `ScheduleLifecycleReceiver on BOOT_COMPLETED restores active recurring schedule and schedules window end`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mondayAt0830 = ZonedDateTime.of(2026, 6, 1, 8, 30, 0, 0, utc).toInstant().toEpochMilli()
            val mondayAt0900 = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            store.upsertScheduleRule(
                AwayModeScheduleRule(
                    id = "commute",
                    label = "Morning Commute",
                    enabled = true,
                    activeDays = setOf(DayOfWeek.MONDAY),
                    startMinutesOfDay = 8 * 60,
                    endMinutesOfDay = 9 * 60,
                    preset = AwayModePreset.DRIVING,
                ),
                nowMillis = mondayAt0830 - 30 * 60_000L,
            )

            val reconciler =
                AwayModeLifecycleReconciler(
                    preferencesStore = store,
                    statusNotifier = statusNotifier,
                    expirationScheduler = expirationScheduler,
                    isUserUnlocked = { true },
                    clockMillis = { mondayAt0830 },
                    zoneIdProvider = { utc },
                )
            val receiver =
                ScheduleLifecycleReceiver(
                    coordinator = createDirectBootCoordinator(),
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                    awayModeReconciler = reconciler,
                )

            receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

            assertNotNull(statusNotifier.lastShown)
            assertEquals(0, statusNotifier.cancelCount)
            assertEquals(listOf(mondayAt0900), expirationScheduler.scheduledExpiries)
            assertEquals(0, expirationScheduler.cancelCount)
        }

    private fun createDirectBootCoordinator(userUnlocked: Boolean = true): DirectBootScheduleCoordinator {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val noOpFallbackScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(context),
            exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent("test.EXACT_ALARM")
                },
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = userUnlocked
                },
            fallbackWorkScheduler = noOpFallbackScheduler,
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider =
                Provider<ScheduledSmsRadioDispatcher> {
                    error("Radio dispatcher should not be invoked in Away Mode boot tests")
                },
            ioDispatcher = UnconfinedTestDispatcher(),
        )
    }

    private class RecordingStatusNotifier : AwayModeStatusNotifier {
        var lastShown: AwayModeSettings? = null
        var cancelCount: Int = 0

        override fun showOrUpdate(
            settings: AwayModeSettings,
            nowEpochMillis: Long,
        ) {
            lastShown = settings
        }

        override fun cancel() {
            cancelCount++
        }
    }

    private class RecordingExpirationScheduler : AwayModeExpirationScheduler {
        val scheduledExpiries = mutableListOf<Long>()
        var cancelCount: Int = 0

        override fun scheduleExpiration(
            expiresAtEpochMillis: Long,
            nowEpochMillis: Long,
        ) {
            scheduledExpiries += expiresAtEpochMillis
        }

        override fun cancelExpiration() {
            cancelCount++
        }
    }
}
