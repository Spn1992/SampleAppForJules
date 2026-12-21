package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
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
import org.robolectric.Shadows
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
class WaveN73RecurringScheduledSmsDispatcherTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "wave_n73_recurring_dispatcher_test.db").apply { delete() }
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
                ) = Unit

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) = Unit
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
    fun `SENT transition enqueues exactly one next occurrence for Daily Weekly Monthly Yearly and is idempotent`() =
        runTest {
            val rules =
                listOf(
                    ReminderRecurrenceCalculator.RULE_DAILY,
                    ReminderRecurrenceCalculator.RULE_WEEKLY,
                    ReminderRecurrenceCalculator.RULE_MONTHLY,
                    ReminderRecurrenceCalculator.RULE_YEARLY,
                )
            val now = 1_800_000_000_000L
            val initialScheduledFor = now + 3_600_000L

            rules.forEachIndexed { idx, rule ->
                verifyRecurringRuleReschedulesIdempotently(idx, rule, now, initialScheduledFor)
            }
        }

    private suspend fun verifyRecurringRuleReschedulesIdempotently(
        idx: Int,
        rule: String,
        now: Long,
        initialScheduledFor: Long,
    ) {
        val uuid = "11111111-1111-4111-8111-11111111110$idx"
        dispatcher.scheduleMessage(
            scheduleUuid = uuid,
            conversationId = 100L + idx,
            recipientAddress = "+1555000000$idx",
            recipientDisplayName = "Recipient $idx",
            bodyText = "Recurring check-in $idx",
            subId = 1,
            simLabel = "SIM 1",
            scheduledForEpochMillis = initialScheduledFor,
            nowEpochMillis = now,
            recurrenceRule = rule,
        )

        val sentAt = initialScheduledFor + 1_000L
        dispatcher.onSegmentRadioResult(uuid, partIndex = 0, resultCode = Activity.RESULT_OK, nowEpochMillis = sentAt)
        dispatcher.onSegmentRadioResult(
            uuid,
            partIndex = 0,
            resultCode = Activity.RESULT_OK,
            nowEpochMillis = sentAt + 500L,
        )

        val expectedNext =
            ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                baseEpochMillis = initialScheduledFor,
                recurrenceRule = rule,
                nowEpochMillis = maxOf(sentAt, initialScheduledFor),
                zoneId = ZoneId.systemDefault(),
            )
        assertNotNull("Expected next occurrence for $rule", expectedNext)

        val rowsForRecipient =
            database
                .scheduledMessageLedgerDao()
                .getAllWithParts()
                .filter { it.message.recipientAddress == "+1555000000$idx" }
        assertEquals("Expected exactly 2 rows (SENT + next SCHEDULED) for $rule", 2, rowsForRecipient.size)

        val sentRow = rowsForRecipient.first { it.message.scheduleUuid == uuid }
        assertEquals(ScheduledMessageState.SENT.name, sentRow.message.state)

        val nextRow = rowsForRecipient.first { it.message.scheduleUuid != uuid }
        assertEquals(ScheduledMessageState.SCHEDULED.name, nextRow.message.state)
        assertEquals(rule, nextRow.message.recurrenceRule)
        assertEquals(expectedNext, nextRow.message.scheduledForEpochMillis)
        assertEquals("Recurring check-in $idx", nextRow.message.bodyText)
        assertTrue(nextRow.orderedParts.isNotEmpty())
        assertTrue(nextRow.orderedParts.all { it.state == ScheduledMessagePartState.QUEUED.name })

        val directBootEntry =
            directBootIndexStore
                .readEntries()
                .firstOrNull { it.scheduleUuid == nextRow.message.scheduleUuid }
        assertNotNull("Direct Boot entry must be synced for $rule", directBootEntry)
        assertEquals(expectedNext, directBootEntry?.triggerEpochMillis)
    }

    @Test
    fun `FAILED recurring message never enqueues a next occurrence`() =
        runTest {
            val now = 1_800_000_000_000L
            val scheduledFor = now + 3_600_000L
            val uuid = "22222222-2222-4222-8222-222222222222"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 200L,
                recipientAddress = "+15559990001",
                recipientDisplayName = "Failure Case",
                bodyText = "Should not reschedule on failure",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = scheduledFor,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
            )

            dispatcher.onSegmentRadioResult(
                scheduleUuid = uuid,
                partIndex = 0,
                resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                nowEpochMillis = scheduledFor + 1_000L,
            )

            val allRows = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(1, allRows.size)
            assertEquals(ScheduledMessageState.FAILED.name, allRows.first().message.state)
        }

    @Test
    fun `DirectBootScheduleCoordinator reboot reconciliation re-arms newly enqueued recurring occurrence`() =
        runTest {
            val now = 1_800_000_000_000L
            val scheduledFor = now + 3_600_000L
            val uuid = "33333333-3333-4333-8333-333333333333"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 300L,
                recipientAddress = "+15559990002",
                recipientDisplayName = "Boot Reconcile",
                bodyText = "Survives reboot",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = scheduledFor,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
            )

            dispatcher.onSegmentRadioResult(
                scheduleUuid = uuid,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = scheduledFor + 1_000L,
            )

            val nextRow =
                database
                    .scheduledMessageLedgerDao()
                    .getAllWithParts()
                    .first { it.message.state == ScheduledMessageState.SCHEDULED.name }

            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val shadowAlarmManager = Shadows.shadowOf(alarmManager)
            shadowAlarmManager.scheduledAlarms.clear()

            coordinator.reconcileAll(
                reason = ReconcileReason.BOOT_COMPLETED,
                nowEpochMillis = scheduledFor + 2_000L,
            )

            val entry =
                directBootIndexStore
                    .readEntries()
                    .firstOrNull { it.scheduleUuid == nextRow.message.scheduleUuid }
            assertNotNull(entry)
            assertTrue(
                "Expected AlarmManager to re-arm alarm for next recurring occurrence on boot",
                shadowAlarmManager.scheduledAlarms.any { it.triggerAtTime == nextRow.message.scheduledForEpochMillis },
            )
        }

    @Test
    fun `updateScheduledMessage updates and clears recurrenceRule and cancel stops future sends`() =
        runTest {
            val now = 1_800_000_000_000L
            val scheduledFor = now + 3_600_000L
            val uuid = "44444444-4444-4444-8444-444444444444"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 400L,
                recipientAddress = "+15559990003",
                recipientDisplayName = "Edit Recurrence",
                bodyText = "Original",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = scheduledFor,
                nowEpochMillis = now,
                recurrenceRule = "  freq=daily;interval=1 ",
            )
            assertEquals(
                ReminderRecurrenceCalculator.RULE_DAILY,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(uuid)
                    ?.message
                    ?.recurrenceRule,
            )

            dispatcher.updateScheduledMessage(
                scheduleUuid = uuid,
                scheduledForEpochMillis = scheduledFor + 1_800_000L,
                bodyText = "Updated weekly",
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                updateRecurrenceRule = true,
                nowEpochMillis = now,
            )
            assertEquals(
                ReminderRecurrenceCalculator.RULE_WEEKLY,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(uuid)
                    ?.message
                    ?.recurrenceRule,
            )

            dispatcher.updateScheduledMessage(
                scheduleUuid = uuid,
                scheduledForEpochMillis = scheduledFor + 3_600_000L,
                bodyText = "Cleared recurrence",
                recurrenceRule = null,
                updateRecurrenceRule = true,
                nowEpochMillis = now,
            )
            assertNull(
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(uuid)
                    ?.message
                    ?.recurrenceRule,
            )

            dispatcher.cancelScheduledMessage(uuid, nowEpochMillis = now + 500L)
            assertNull(database.scheduledMessageLedgerDao().getWithParts(uuid))
            assertNull(directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == uuid })
        }
}
