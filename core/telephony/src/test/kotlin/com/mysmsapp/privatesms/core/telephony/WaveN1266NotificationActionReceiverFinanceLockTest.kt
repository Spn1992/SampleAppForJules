package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1266NotificationActionReceiverFinanceLockTest {
    private lateinit var context: Application
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "wave_n1266_receiver_${System.nanoTime()}.db").apply { delete() }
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
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `stale bill snooze and mark-paid broadcasts are blocked when Finance Lock is locked`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            val reminderId = "11111111-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
            scheduleSampleReminder(coordinator, reminderId, ReminderType.BILL, "HDFC Card Bill")
            val receiver = createReceiver(dispatcher, coordinator, createLockedFinanceAuth())

            dispatchAndJoin(
                receiver,
                Intent(NotificationActionContract.ACTION_SNOOZE_REMINDER).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, 1_800_000L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 42)
                },
            )
            assertNull(
                "Bill snooze must be blocked while Finance Lock is locked",
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(reminderId)!!
                    .schedules
                    .single()
                    .snoozedUntilMillis,
            )

            dispatchAndJoin(
                receiver,
                Intent(NotificationActionContract.ACTION_MARK_REMINDER_DONE).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 42)
                },
            )
            assertEquals(ReminderStatus.ACTIVE.name, currentReminderStatus(reminderId))

            dispatchAndJoin(
                receiver,
                Intent(NotificationActionContract.ACTION_MARK_BILL_PAID).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 42)
                },
            )
            assertEquals(ReminderStatus.ACTIVE.name, currentReminderStatus(reminderId))

            dispatchAndJoin(
                receiver,
                Intent(NotificationActionContract.ACTION_PAY_BILL).apply {
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 42)
                },
            )
            assertNull("Pay Bill activity must not launch while Finance Lock is locked", shadowOf(context).nextStartedActivity)
        }

    private suspend fun dispatchAndJoin(
        receiver: NotificationActionReceiver,
        intent: Intent,
    ) {
        receiver.onReceive(context, intent)
        receiver.lastAsyncJob?.join()
    }

    private suspend fun currentReminderStatus(reminderId: String): String =
        database
            .reminderScheduleDao()
            .getReminderWithSchedules(reminderId)!!
            .reminder.status

    private suspend fun scheduleSampleReminder(
        coordinator: DirectBootScheduleCoordinator,
        reminderId: String,
        type: ReminderType,
        title: String,
    ) {
        val now = System.currentTimeMillis()
        coordinator.scheduleReminder(
            reminderId = reminderId,
            reminderType = type,
            title = title,
            eventEpochMillis = now + 3_600_000L,
            triggerEpochMillis = now + 3_600_000L,
            nowEpochMillis = now,
        )
    }

    @Test
    fun `non-bill reminder actions still succeed while Finance Lock is locked`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            val now = System.currentTimeMillis()
            val reminderId = "22222222-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.TRAVEL,
                title = "Flight to DEL",
                eventEpochMillis = now + 3_600_000L,
                triggerEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )

            val receiver = createReceiver(dispatcher, coordinator, createLockedFinanceAuth())

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_SNOOZE_REMINDER).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, 1_800_000L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 43)
                },
            )
            receiver.lastAsyncJob?.join()
            val afterSnooze = database.reminderScheduleDao().getReminderWithSchedules(reminderId)!!
            assertNotNull(
                "Travel reminder snooze should succeed when Finance Lock is locked",
                afterSnooze.schedules.single().snoozedUntilMillis,
            )

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_MARK_REMINDER_DONE).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 43)
                },
            )
            receiver.lastAsyncJob?.join()
            assertEquals(
                ReminderStatus.COMPLETED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(reminderId)!!
                    .reminder.status,
            )
        }

    @Test
    fun `bill reminder actions succeed when Finance Lock is unlocked`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            val now = System.currentTimeMillis()
            val reminderId = "33333333-cccc-4ccc-8ccc-cccccccccccc"
            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Water Bill",
                eventEpochMillis = now + 3_600_000L,
                triggerEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )

            val financeAuth = createLockedFinanceAuth().apply { unlockWithBiometricSuccess() }
            val receiver = createReceiver(dispatcher, coordinator, financeAuth)

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_SNOOZE_REMINDER).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_REMINDER_TYPE, ReminderType.BILL.name)
                    putExtra(NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS, 1_800_000L)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 44)
                },
            )
            receiver.lastAsyncJob?.join()
            assertNotNull(
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(reminderId)!!
                    .schedules
                    .single()
                    .snoozedUntilMillis,
            )

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_MARK_REMINDER_DONE).apply {
                    putExtra(NotificationActionContract.EXTRA_REMINDER_ID, reminderId)
                    putExtra(NotificationActionContract.EXTRA_REMINDER_TYPE, ReminderType.BILL.name)
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 44)
                },
            )
            receiver.lastAsyncJob?.join()
            assertEquals(
                ReminderStatus.COMPLETED.name,
                database
                    .reminderScheduleDao()
                    .getReminderWithSchedules(reminderId)!!
                    .reminder.status,
            )

            receiver.onReceive(
                context,
                Intent(NotificationActionContract.ACTION_PAY_BILL).apply {
                    putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, 44)
                },
            )
            receiver.lastAsyncJob?.join()
            assertNotNull(shadowOf(context).nextStartedActivity)
        }

    private fun createLockedFinanceAuth(): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            pinStore = InMemoryFinancePinStore(),
            pbkdf2Iterations = 10_000,
        ).apply {
            unlockWithBiometricSuccess()
            configureFinancePin("5678".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        }

    private fun createReceiver(
        dispatcher: CoroutineDispatcher,
        coordinator: DirectBootScheduleCoordinator,
        financeAuth: FinanceAuthSessionManager,
    ): NotificationActionReceiver =
        NotificationActionReceiver(
            vaultAuthSessionManagerOverride = VaultAuthSessionManager(InMemoryVaultPinStore(), pbkdf2Iterations = 10_000),
            asyncDispatcher = dispatcher,
            directBootScheduleCoordinatorOverride = coordinator,
            userUnlockedOverride = { true },
            financeAuthSessionManagerOverride = financeAuth,
        )

    private fun createCoordinator(ioDispatcher: CoroutineDispatcher): DirectBootScheduleCoordinator {
        val notificationHelper = ScheduleNotificationHelper(context)
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        val fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        return DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker = userUnlockedChecker,
            fallbackWorkScheduler = fallbackWorkScheduler,
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Unused in reminder Finance Lock tests") },
            ioDispatcher = ioDispatcher,
            zoneIdProvider = { ZoneId.of("UTC") },
        )
    }
}
