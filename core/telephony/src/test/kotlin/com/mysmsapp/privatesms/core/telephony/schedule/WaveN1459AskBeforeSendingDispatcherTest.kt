package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1459AskBeforeSendingDispatcherTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var notificationManager: NotificationManager
    private val radioSendCount = AtomicInteger(0)
    private var userUnlocked: Boolean = true

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        radioSendCount.set(0)
        userUnlocked = true
        context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val pm = shadowOf(context.packageManager)
        val activityInfo =
            ActivityInfo().apply {
                packageName = context.packageName
                name = "${context.packageName}.MainActivity"
                exported = true
            }
        pm.addOrUpdateActivity(activityInfo)
        pm.addIntentFilterForActivity(
            ComponentName(context.packageName, activityInfo.name),
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
        notificationManager = context.getSystemService(NotificationManager::class.java)!!
        notificationManager.cancelAll()

        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "wave_n1459_ask_before_sending_test.db").apply { delete() }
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

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val notificationHelper = ScheduleNotificationHelper(context)
        val smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val providerStore = TelephonySmsProviderStore(context, inboxSorter)
        val smsRadioTransport =
            object : SmsRadioTransport {
                override fun sendSinglePart(
                    subId: Int?,
                    recipientAddress: String,
                    text: String,
                    sentIntent: PendingIntent,
                ) {
                    radioSendCount.incrementAndGet()
                }

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) {
                    radioSendCount.incrementAndGet()
                }
            }

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = userUnlocked
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `due message with askBeforeSending transitions to AWAITING_CONFIRMATION without calling SmsManager`() =
        runTest {
            val now = 1_800_000_000_000L
            val dueAt = now + 60_000L
            val uuid = UUID.randomUUID().toString()
            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 10L,
                recipientAddress = "+15551112222",
                recipientDisplayName = "Alex",
                bodyText = "Check in before sending",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = dueAt,
                nowEpochMillis = now,
                askBeforeSending = true,
            )

            dispatcher.dispatchDueMessage(uuid, nowEpochMillis = dueAt + 1_000L)

            assertEquals("Radio transport must not be called before confirmation", 0, radioSendCount.get())
            val stored = database.scheduledMessageLedgerDao().getWithParts(uuid)
            assertNotNull(stored)
            assertEquals(ScheduledMessageState.AWAITING_CONFIRMATION.name, stored!!.message.state)
            assertTrue(stored.message.askBeforeSending)
            assertEquals(1, notificationManager.activeNotifications.size)
        }

    @Test
    fun `confirmScheduledMessage sends held message and recurring rollover preserves askBeforeSending and custom rule`() =
        runTest {
            val utc = ZoneId.of("UTC")
            val mon = ZonedDateTime.of(2026, 1, 5, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
            val rule = "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR"
            val uuid = UUID.randomUUID().toString()
            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 11L,
                recipientAddress = "+15553334444",
                recipientDisplayName = "Sam",
                bodyText = "Biweekly standup reminder",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = mon,
                nowEpochMillis = mon - 60_000L,
                recurrenceRule = rule,
                askBeforeSending = true,
            )

            // Due time holds in AWAITING_CONFIRMATION
            dispatcher.dispatchDueMessage(uuid, nowEpochMillis = mon + 1_000L)
            assertEquals(0, radioSendCount.get())
            assertEquals(
                ScheduledMessageState.AWAITING_CONFIRMATION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(uuid)!!
                    .message.state,
            )

            // Confirming dispatches to radio
            dispatcher.confirmScheduledMessage(uuid, nowEpochMillis = mon + 2_000L)
            assertEquals(1, radioSendCount.get())

            // Simulate part SENT callback to trigger recurring rollover
            val part =
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(uuid)!!
                    .parts
                    .single()
            dispatcher.onSegmentRadioResult(
                scheduleUuid = uuid,
                partIndex = part.partIndex,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = mon + 3_000L,
            )

            val allRows = database.scheduledMessageLedgerDao().getAllWithParts()
            val nextRollover =
                allRows.firstOrNull {
                    it.message.scheduleUuid != uuid && it.message.state == ScheduledMessageState.SCHEDULED.name
                }
            assertNotNull("Expected recurring rollover row to be scheduled", nextRollover)
            assertEquals(rule, nextRollover!!.message.recurrenceRule)
            assertTrue("Rollover must preserve askBeforeSending=true", nextRollover.message.askBeforeSending)
            val expectedNext =
                ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                    baseEpochMillis = mon,
                    recurrenceRule = rule,
                    nowEpochMillis = mon + 3_000L,
                    zoneId = ZoneId.systemDefault(),
                )
            assertEquals(expectedNext, nextRollover.message.scheduledForEpochMillis)
        }

    @Test
    fun `snoozeScheduledMessage and cancelScheduledMessage handle AWAITING_CONFIRMATION rows cleanly`() =
        runTest {
            val now = 1_800_000_000_000L
            val dueAt = now + 60_000L
            val snoozeUuid = UUID.randomUUID().toString()
            dispatcher.scheduleMessage(
                scheduleUuid = snoozeUuid,
                conversationId = 12L,
                recipientAddress = "+15555556666",
                recipientDisplayName = "Taylor",
                bodyText = "Snooze me",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = dueAt,
                nowEpochMillis = now,
                askBeforeSending = true,
            )
            dispatcher.dispatchDueMessage(snoozeUuid, nowEpochMillis = dueAt + 1_000L)
            assertEquals(
                ScheduledMessageState.AWAITING_CONFIRMATION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(snoozeUuid)!!
                    .message.state,
            )

            val snoozeNow = dueAt + 2_000L
            val snoozed = dispatcher.snoozeScheduledMessage(snoozeUuid, snoozeDurationMillis = 15 * 60_000L, nowEpochMillis = snoozeNow)
            assertNotNull(snoozed)
            assertEquals(ScheduledMessageState.SCHEDULED.name, snoozed!!.message.state)
            assertEquals(snoozeNow + 15 * 60_000L, snoozed.message.scheduledForEpochMillis)
            assertTrue(snoozed.message.askBeforeSending)
            assertEquals(0, notificationManager.activeNotifications.size)

            // Hold again and then cancel
            dispatcher.dispatchDueMessage(snoozeUuid, nowEpochMillis = snoozeNow + 15 * 60_000L + 1_000L)
            assertEquals(
                ScheduledMessageState.AWAITING_CONFIRMATION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(snoozeUuid)!!
                    .message.state,
            )
            val canceled = dispatcher.cancelScheduledMessage(snoozeUuid, nowEpochMillis = snoozeNow + 15 * 60_000L + 2_000L)
            assertTrue(canceled)
            assertNull(database.scheduledMessageLedgerDao().getWithParts(snoozeUuid))
            assertEquals(0, radioSendCount.get())
        }
}
