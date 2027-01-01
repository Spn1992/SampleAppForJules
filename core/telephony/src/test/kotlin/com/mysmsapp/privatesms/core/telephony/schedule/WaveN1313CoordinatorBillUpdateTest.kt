package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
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
import com.mysmsapp.privatesms.core.model.InboxSortingState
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
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1313CoordinatorBillUpdateTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper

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
        dbFile = File(context.cacheDir, "wave_n1313_coord_${System.nanoTime()}.db").apply { delete() }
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
    fun `updateReminder updates amountPaise and providerName while preserving alert offsets and recurrence`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val initialEvent = now + 5 * ONE_DAY_MILLIS
            val earlyOffset = ONE_DAY_MILLIS
            val reminderId = "11111111-1111-4111-8111-111111111313"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "House Rent",
                providerName = "Landlord",
                eventEpochMillis = initialEvent,
                triggerEpochMillisList = listOf(initialEvent - earlyOffset, initialEvent),
                amountPaise = 2_500_000L,
                nowEpochMillis = now,
                recurrenceRule = "FREQ=MONTHLY",
            )

            val updatedEvent = initialEvent + 2 * ONE_DAY_MILLIS
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Monthly Apartment Rent",
                reminderType = ReminderType.BILL,
                eventEpochMillis = updatedEvent,
                recurrenceRule = "FREQ=MONTHLY",
                providerName = "  Sunrise Apartments  ",
                amountPaise = 2_750_050L,
                nowEpochMillis = now + 1_000L,
            )

            val bundle = requireNotNull(database.reminderScheduleDao().getReminderWithSchedules(reminderId))
            assertEquals("Monthly Apartment Rent", bundle.reminder.title)
            assertEquals(ReminderType.BILL.name, bundle.reminder.reminderType)
            assertEquals("Sunrise Apartments", bundle.reminder.providerName)
            assertEquals(2_750_050L, bundle.reminder.amountPaise)
            assertEquals("FREQ=MONTHLY;INTERVAL=1", bundle.reminder.recurrenceRule)
            assertEquals(
                listOf(updatedEvent - earlyOffset, updatedEvent),
                bundle.schedules.map { it.triggerEpochMillis }.sorted(),
            )

            // Direct Boot index stores only schedule UUID, trigger timestamp, and item type (zero bill amount PII)
            val armedEntries = directBootIndexStore.readEntries()
            assertEquals(2, armedEntries.size)
            assertTrue(armedEntries.all { it.itemType == DirectBootItemType.BILL_REMINDER })
        }

    @Test
    fun `updateReminder clears amountPaise and providerName when explicitly cleared or switched away from BILL`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val eventTime = now + 3 * ONE_DAY_MILLIS
            val reminderId = "22222222-2222-4222-8222-222222221313"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Electricity Bill",
                providerName = "BESCOM",
                eventEpochMillis = eventTime,
                triggerEpochMillis = eventTime,
                amountPaise = 184_000L,
                nowEpochMillis = now,
            )

            // Explicit clear while remaining BILL
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Electricity Bill",
                reminderType = ReminderType.BILL,
                eventEpochMillis = eventTime,
                recurrenceRule = null,
                providerName = "   ",
                amountPaise = null,
                nowEpochMillis = now + 1_000L,
            )

            val cleared = requireNotNull(database.reminderScheduleDao().getReminderWithSchedules(reminderId))
            assertNull(cleared.reminder.providerName)
            assertNull(cleared.reminder.amountPaise)

            // Restore values, then switch away from BILL to CUSTOM -> clears both even if passed
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Electricity Bill",
                reminderType = ReminderType.BILL,
                eventEpochMillis = eventTime,
                recurrenceRule = null,
                providerName = "BESCOM",
                amountPaise = 190_000L,
                nowEpochMillis = now + 2_000L,
            )
            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Call electrician",
                reminderType = ReminderType.CUSTOM,
                eventEpochMillis = eventTime,
                recurrenceRule = null,
                providerName = "BESCOM",
                amountPaise = 190_000L,
                nowEpochMillis = now + 3_000L,
            )

            val switched = requireNotNull(database.reminderScheduleDao().getReminderWithSchedules(reminderId))
            assertEquals(ReminderType.CUSTOM.name, switched.reminder.reminderType)
            assertNull(switched.reminder.providerName)
            assertNull(switched.reminder.amountPaise)
        }

    @Test
    fun `legacy updateReminder overload preserves existing bill metadata when staying BILL`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val coordinator = createCoordinator(UnconfinedTestDispatcher(testScheduler), zoneId = utc)
            val now = ZonedDateTime.of(2026, 6, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val eventTime = now + 3 * ONE_DAY_MILLIS
            val reminderId = "33333333-3333-4333-8333-333333331313"

            coordinator.scheduleReminder(
                reminderId = reminderId,
                reminderType = ReminderType.BILL,
                title = "Water Bill",
                providerName = "BWSSB",
                eventEpochMillis = eventTime,
                triggerEpochMillis = eventTime,
                amountPaise = 65_000L,
                nowEpochMillis = now,
            )

            coordinator.updateReminder(
                reminderId = reminderId,
                title = "Water Bill Updated",
                reminderType = ReminderType.BILL,
                eventEpochMillis = eventTime + ONE_HOUR_MILLIS,
                recurrenceRule = null,
                nowEpochMillis = now + 1_000L,
            )

            val updated = requireNotNull(database.reminderScheduleDao().getReminderWithSchedules(reminderId))
            assertEquals("Water Bill Updated", updated.reminder.title)
            assertEquals("BWSSB", updated.reminder.providerName)
            assertEquals(65_000L, updated.reminder.amountPaise)
        }

    private fun createCoordinator(
        ioDispatcher: CoroutineDispatcher,
        zoneId: ZoneId,
    ): DirectBootScheduleCoordinator {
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
        val smsRadioTransport =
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
                smsRadioTransport = smsRadioTransport,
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

    companion object {
        private const val ONE_HOUR_MILLIS = 60L * 60_000L
        private const val ONE_DAY_MILLIS = 24L * ONE_HOUR_MILLIS
    }
}
