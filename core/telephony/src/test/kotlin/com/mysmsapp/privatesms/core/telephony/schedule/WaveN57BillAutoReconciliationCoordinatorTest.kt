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
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.time.ZoneId
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN57BillAutoReconciliationCoordinatorTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var coordinator: DirectBootScheduleCoordinator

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
        dbFile = File(context.cacheDir, "wave_n57_coordinator_${System.nanoTime()}.db").apply { delete() }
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
        coordinator = buildCoordinator()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `completeAutoReconciledBills marks COMPLETED persists provenance cancels alarms and clears Direct Boot`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * 86_400_000L
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt - 86_400_000L,
                amountPaise = 184_000L,
                referenceCode = "CA 123456",
                nowEpochMillis = now,
            )

            val alarmManager = shadowOf(context.getSystemService(AlarmManager::class.java))
            assertEquals(1, alarmManager.scheduledAlarms.size)
            assertEquals(1, directBootIndexStore.readEntries().size)

            val completedCount =
                coordinator.completeAutoReconciledBills(
                    matchedTransactionIdByReminderId = mapOf(reminderId to "txn-bescom-901"),
                    nowEpochMillis = now + 60_000L,
                )

            assertEquals(1, completedCount)
            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(updated)
            assertEquals(ReminderStatus.COMPLETED.name, updated?.status)
            assertEquals("txn-bescom-901", updated?.matchedTransactionId)
            assertEquals(0, alarmManager.scheduledAlarms.size)
            assertEquals(0, directBootIndexStore.readEntries().size)
        }

    @Test
    fun `completeAutoReconciledBills advances recurring bill to next cycle and clears matchedTransactionId`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 3L * 86_400_000L
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Airtel Broadband Bill",
                providerName = "Airtel",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt,
                amountPaise = 99_900L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_MONTHLY,
                nowEpochMillis = now,
            )

            val completedCount =
                coordinator.completeAutoReconciledBills(
                    matchedTransactionIdByReminderId = mapOf(reminderId to "txn-airtel-1"),
                    nowEpochMillis = now + 60_000L,
                )

            assertEquals(1, completedCount)
            val updated = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertNotNull(updated)
            assertEquals(ReminderStatus.ACTIVE.name, updated?.status)
            assertNull(updated?.matchedTransactionId)
            assertTrue((updated?.eventEpochMillis ?: 0L) > dueAt)
            assertEquals(1, directBootIndexStore.readEntries().size)
        }

    @Test
    fun `reopenReminder restores ACTIVE clears provenance records userModifiedAt and rearms triggers`() =
        runTest {
            val now = 1_795_000_000_000L
            val dueAt = now + 5L * 86_400_000L
            val reminderId = UUID.randomUUID().toString().lowercase()

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "HDFC Credit Card Bill",
                providerName = "HDFC Bank",
                eventEpochMillis = dueAt,
                triggerEpochMillis = dueAt,
                amountPaise = 1_250_000L,
                referenceCode = "Card XX4821",
                nowEpochMillis = now,
            )
            coordinator.completeAutoReconciledBills(
                matchedTransactionIdByReminderId = mapOf(reminderId to "txn-hdfc-4821"),
                nowEpochMillis = now + 10_000L,
            )
            assertEquals(0, directBootIndexStore.readEntries().size)

            val reopenTs = now + 30_000L
            coordinator.reopenReminder(reminderId = reminderId, nowEpochMillis = reopenTs)

            val reopened = database.reminderScheduleDao().getReminderWithSchedules(reminderId)?.reminder
            assertEquals(ReminderStatus.ACTIVE.name, reopened?.status)
            assertNull(reopened?.matchedTransactionId)
            assertEquals(reopenTs, reopened?.userModifiedAtEpochMillis)
            assertEquals(1, directBootIndexStore.readEntries().size)
            val alarmManager = shadowOf(context.getSystemService(AlarmManager::class.java))
            assertEquals(1, alarmManager.scheduledAlarms.size)
        }

    private fun buildCoordinator(): DirectBootScheduleCoordinator {
        val dispatcher = UnconfinedTestDispatcher()
        val notificationHelper = ScheduleNotificationHelper(context)
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun requestDebouncedRefreshIfAuthorized() = Unit
            }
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
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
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
                ioDispatcher = dispatcher,
            )
        coordinatorRef =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = dispatcher,
                zoneIdProvider = { ZoneId.of("UTC") },
            )
        return coordinatorRef
    }
}
