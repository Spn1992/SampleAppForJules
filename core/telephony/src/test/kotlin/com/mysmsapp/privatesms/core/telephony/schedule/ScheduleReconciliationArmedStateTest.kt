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
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ScheduleReconciliationArmedStateTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var shadowAlarmManager: ShadowAlarmManager
    private val exactAllowed = AtomicBoolean(true)
    private val scheduleFallbackCalls = AtomicInteger(0)
    private val cancelFallbackCalls = AtomicInteger(0)

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.SEND_SMS)
        context = app
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "schedule_armed_state_test.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        shadowAlarmManager = shadowOf(context.getSystemService(AlarmManager::class.java))
        exactAllowed.set(true)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        scheduleFallbackCalls.set(0)
        cancelFallbackCalls.set(0)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `modifying one trigger timestamp out of 10 re-arms only the modified trigger on FOREGROUND_RESUME`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val coordinator = createCoordinator()
            val uuids = seedPendingScheduledSms(count = 10, now = now)

            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 1_000L)
            assertEquals(10, shadowAlarmManager.scheduledAlarms.size)

            resetCounters()
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 2_000L)
            assertEquals(0, shadowAlarmManager.scheduledAlarms.size)
            assertEquals(0, cancelFallbackCalls.get())

            val edited = database.scheduledMessageLedgerDao().getWithParts(uuids.first())!!.message
            database.scheduledMessageLedgerDao().upsertMessage(
                edited.copy(scheduledForEpochMillis = edited.scheduledForEpochMillis + 300_000L),
            )
            resetCounters()
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 3_000L)
            assertEquals("Only the edited trigger should be re-armed", 1, shadowAlarmManager.scheduledAlarms.size)
            assertEquals(1, cancelFallbackCalls.get())
        }

    @Test
    fun `toggling exact alarm capability re-arms triggers with updated fallback mode`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val coordinator = createCoordinator()
            seedPendingScheduledSms(count = 4, now = now)

            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 1_000L)
            assertEquals(4, shadowAlarmManager.scheduledAlarms.size)
            assertEquals(4, cancelFallbackCalls.get())
            assertEquals(0, scheduleFallbackCalls.get())

            exactAllowed.set(false)
            ShadowAlarmManager.setCanScheduleExactAlarms(false)
            resetCounters()
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 2_000L)
            assertEquals(4, shadowAlarmManager.scheduledAlarms.size)
            assertEquals(4, scheduleFallbackCalls.get())

            resetCounters()
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 3_000L)
            assertEquals("Unchanged inexact mode must skip re-arm", 0, shadowAlarmManager.scheduledAlarms.size)
            assertEquals(0, scheduleFallbackCalls.get())
        }

    @Test
    fun `recovery reconcile reasons force full re-arm even when triggers are unchanged`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val coordinator = createCoordinator()
            seedPendingScheduledSms(count = 3, now = now)
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 1_000L)

            val recoveryReasons =
                listOf(
                    ReconcileReason.APP_STARTUP,
                    ReconcileReason.BOOT_COMPLETED,
                    ReconcileReason.USER_UNLOCKED,
                    ReconcileReason.PACKAGE_REPLACED,
                    ReconcileReason.TIME_OR_TIMEZONE_CHANGED,
                    ReconcileReason.EXACT_ALARM_PERMISSION_CHANGED,
                    ReconcileReason.WORK_MANAGER_FALLBACK,
                    ReconcileReason.BACKUP_RESTORED,
                )
            for (reason in recoveryReasons) {
                resetCounters()
                coordinator.reconcileAll(reason, nowEpochMillis = now + 2_000L)
                assertEquals("Expected full re-arm for $reason", 3, shadowAlarmManager.scheduledAlarms.size)
                assertEquals("Expected fallback sync for $reason", 3, cancelFallbackCalls.get())
            }
        }

    @Test
    fun `cancelling a trigger evicts armed state so re-scheduling same UUID re-arms cleanly`() =
        runBlocking {
            val now = 1_750_000_000_000L
            val coordinator = createCoordinator()
            val uuid = seedPendingScheduledSms(count = 1, now = now).single()

            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 1_000L)
            assertEquals(1, shadowAlarmManager.scheduledAlarms.size)

            coordinator.cancelScheduledSmsTrigger(uuid)
            resetCounters()
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 2_000L)
            assertEquals("Cancelled UUID must be re-armed on next reconcile", 1, shadowAlarmManager.scheduledAlarms.size)

            // Also verify reminder cancel & clearAllScheduledTriggersAndAlarms evict state
            coordinator.scheduleReminder(
                reminderType = ReminderType.CUSTOM,
                title = "Eviction Test",
                eventEpochMillis = now + 7_200_000L,
                triggerEpochMillis = now + 3_600_000L,
                nowEpochMillis = now + 2_000L,
            )
            coordinator.clearAllScheduledTriggersAndAlarms()
            resetCounters()
            coordinator.reconcileAll(ReconcileReason.FOREGROUND_RESUME, nowEpochMillis = now + 3_000L)
            assertEquals(2, shadowAlarmManager.scheduledAlarms.size)
        }

    private fun resetCounters() {
        while (shadowAlarmManager.nextScheduledAlarm != null) {
            // drain previous alarms
        }
        scheduleFallbackCalls.set(0)
        cancelFallbackCalls.set(0)
    }

    private suspend fun seedPendingScheduledSms(
        count: Int,
        now: Long,
    ): List<String> {
        val dao = database.scheduledMessageLedgerDao()
        return (0 until count).map { i ->
            val uuid = UUID.randomUUID().toString()
            dao.upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = uuid,
                    conversationId = i.toLong() + 1L,
                    recipientAddress = "+1555000${i.toString().padStart(4, '0')}",
                    recipientDisplayName = "Recipient $i",
                    bodyText = "Message $i",
                    scheduledForEpochMillis = now + 3_600_000L + i * 60_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            uuid
        }
    }

    private fun createCoordinator(): DirectBootScheduleCoordinator {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = indexStore,
            notificationHelper = ScheduleNotificationHelper(context),
            exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = exactAllowed.get()

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                },
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                },
            fallbackWorkScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) {
                        scheduleFallbackCalls.incrementAndGet()
                    }

                    override fun cancelInexactFallbackWork(uniqueKey: String) {
                        cancelFallbackCalls.incrementAndGet()
                    }
                },
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("No due dispatch expected") },
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}
