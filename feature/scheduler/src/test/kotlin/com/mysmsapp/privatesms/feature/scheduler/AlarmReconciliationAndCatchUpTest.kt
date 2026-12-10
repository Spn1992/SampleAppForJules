package com.mysmsapp.privatesms.feature.scheduler

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.AlarmOptInScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.model.DeterministicPartRequestCode
import com.mysmsapp.privatesms.core.model.NeedsAttentionReason
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ScheduleDeliveryTier
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.AndroidPostUnlockCatchUpNotifier
import com.mysmsapp.privatesms.domain.CreateReminderRequest
import com.mysmsapp.privatesms.domain.CreateScheduledSmsRequest
import com.mysmsapp.privatesms.domain.LifecycleReconcileTrigger
import com.mysmsapp.privatesms.feature.scheduler.engine.AlarmSchedulerGateway
import com.mysmsapp.privatesms.feature.scheduler.engine.AndroidAlarmSchedulerGateway
import com.mysmsapp.privatesms.feature.scheduler.engine.AndroidScheduleOrchestrator
import com.mysmsapp.privatesms.feature.scheduler.engine.AndroidSmsRadioGateway
import com.mysmsapp.privatesms.feature.scheduler.engine.ExactAlarmCapabilityChecker
import com.mysmsapp.privatesms.feature.scheduler.engine.SmsRadioGateway
import com.mysmsapp.privatesms.feature.scheduler.engine.SmsSegmentSplitter
import com.mysmsapp.privatesms.feature.scheduler.engine.UserUnlockChecker
import com.mysmsapp.privatesms.feature.scheduler.receiver.ScheduleOrchestratorLocator
import com.mysmsapp.privatesms.feature.scheduler.receiver.SmsSegmentSentReceiver
import java.io.File
import javax.inject.Provider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmReconciliationAndCatchUpTest {

    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    private class FakeExactAlarmChecker(var granted: Boolean) : ExactAlarmCapabilityChecker {
        override fun canScheduleExactAlarms(): Boolean = granted
    }

    private class FakeUserUnlockChecker(var unlocked: Boolean = true) : UserUnlockChecker {
        override fun isUserUnlocked(): Boolean = unlocked
    }

    private data class RecordedRadioDispatch(
        val subId: Int?,
        val recipientAddress: String,
        val totalParts: Int,
        val dispatchedParts: List<AlarmOptInScheduledMessagePartEntity>,
    )

    private class RecordingSmsRadioGateway(
        private val fixedSegments: List<String>? = null,
    ) : SmsRadioGateway {
        val dispatchCalls = mutableListOf<RecordedRadioDispatch>()

        override fun divideMessage(bodyText: String, subId: Int?): List<String> {
            return fixedSegments ?: SmsSegmentSplitter.splitDeterministic(bodyText)
        }

        override fun dispatchSegments(
            subId: Int?,
            recipientAddress: String,
            totalParts: Int,
            partsToDispatch: List<AlarmOptInScheduledMessagePartEntity>,
        ) {
            dispatchCalls += RecordedRadioDispatch(
                subId = subId,
                recipientAddress = recipientAddress,
                totalParts = totalParts,
                dispatchedParts = partsToDispatch,
            )
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        dbFile = context.getDatabasePath("scheduler_verification_test.db")
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) {
            dbFile.delete()
        }
        database = Room.databaseBuilder(
            context,
            PrivateSmsDatabase::class.java,
            dbFile.name,
        )
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        ScheduleOrchestratorLocator.testOverride = null
        database.close()
        if (dbFile.exists()) {
            dbFile.delete()
        }
    }

    @Test
    fun `revoking SCHEDULE_EXACT_ALARM degrades standard schedules to setWindow plus WorkManager while preserving user-pinned setAlarmClock items`() = runTest {
        val nowMillis = 1_765_000_000_000L
        val exactChecker = FakeExactAlarmChecker(granted = true)
        val unlockChecker = FakeUserUnlockChecker(unlocked = true)
        val alarmGateway = AndroidAlarmSchedulerGateway(context)
        val radioGateway = RecordingSmsRadioGateway()
        val notifier = AndroidPostUnlockCatchUpNotifier(context)

        val orchestrator = AndroidScheduleOrchestrator(
            ledgerDaoProvider = Provider { database.scheduleLedgerDao() },
            userUnlockChecker = unlockChecker,
            exactAlarmCapabilityChecker = exactChecker,
            alarmSchedulerGateway = alarmGateway,
            smsRadioGateway = radioGateway,
            catchUpNotifier = notifier,
        )

        // Guardrail check: default CreateReminderRequest never pins setAlarmClock globally
        val standardReminderReq = CreateReminderRequest(
            reminderId = "rem-standard-bill",
            scheduleId = "sched-standard-bill",
            title = "Electricity Bill · BESCOM",
            subtitle = "Due 10:00 AM",
            formattedTimeLabel = "09:00 AM",
            category = ReminderCategory.BILL,
            triggerEpochMillis = nowMillis + 3_600_000L,
        )
        assertFalse(standardReminderReq.pinAsAlarmClock)

        val pinnedTravelReq = CreateReminderRequest(
            reminderId = "rem-irctc-pinned",
            scheduleId = "sched-irctc-pinned",
            title = "IRCTC Train 12951 · Mumbai Rajdhani",
            subtitle = "Departs 06:15 AM · Alert 90 min before",
            formattedTimeLabel = "04:45 AM",
            category = ReminderCategory.TRAVEL,
            triggerEpochMillis = nowMillis + 7_200_000L,
            pinAsAlarmClock = true,
        )

        val standardSmsReq = CreateScheduledSmsRequest(
            scheduleUuid = "sms-standard-1",
            conversationId = 42L,
            recipientAddress = "+91 98201 44120",
            recipientDisplayName = "Maa",
            simLabel = "Airtel SIM 1",
            subId = 1,
            bodyText = "Good morning Maa!",
            scheduledForEpochMillis = nowMillis + 5_400_000L,
            formattedScheduledTime = "07:00 AM",
        )
        assertFalse(standardSmsReq.pinAsAlarmClock)

        val savedStandardReminder = orchestrator.scheduleReminder(standardReminderReq, nowMillis)
        val savedPinnedReminder = orchestrator.scheduleReminder(pinnedTravelReq, nowMillis)
        val savedStandardSms = orchestrator.scheduleSms(standardSmsReq, nowMillis)

        assertEquals(ScheduleDeliveryTier.EXACT_ALLOW_WHILE_IDLE, savedStandardReminder.deliveryTier)
        assertEquals(ScheduleDeliveryTier.ALARM_CLOCK, savedPinnedReminder.deliveryTier)
        assertEquals(ScheduleDeliveryTier.EXACT_ALLOW_WHILE_IDLE, savedStandardSms.deliveryTier)

        // Revoke SCHEDULE_EXACT_ALARM and simulate next startup reconciliation
        exactChecker.granted = false
        orchestrator.reconcileAlarms(
            trigger = LifecycleReconcileTrigger.APP_STARTUP,
            nowMillis = nowMillis + 60_000L,
        )
        assertFalse(orchestrator.canScheduleExactAlarms.value)

        val dao = database.scheduleLedgerDao()
        val standardScheduleAfter = dao.getReminderScheduleById("sched-standard-bill")!!
        val pinnedScheduleAfter = dao.getReminderScheduleById("sched-irctc-pinned")!!
        val standardSmsAfter = dao.getScheduledMessageById("sms-standard-1")!!

        // Standard schedules degraded to 10-min window + WorkManager
        assertEquals(
            ScheduleDeliveryTier.INEXACT_WINDOW_AND_WORK.name,
            standardScheduleAfter.deliveryTier,
        )
        assertFalse(standardScheduleAfter.exactAlarmGranted)
        assertEquals(
            ScheduleDeliveryTier.INEXACT_WINDOW_AND_WORK.name,
            standardSmsAfter.deliveryTier,
        )

        // User-pinned setAlarmClock travel reminder preserved on ALARM_CLOCK tier
        assertEquals(
            ScheduleDeliveryTier.ALARM_CLOCK.name,
            pinnedScheduleAfter.deliveryTier,
        )
        assertTrue(pinnedScheduleAfter.pinAsAlarmClock)

        // Verify OS AlarmManager holds setAlarmClock for the pinned reminder + setWindow(10 min) for standard schedules
        val alarmManager = context.getSystemService(AlarmManager::class.java)!!
        assertNotNull(alarmManager.nextAlarmClock)
        assertEquals(pinnedTravelReq.triggerEpochMillis, alarmManager.nextAlarmClock.triggerTime)

        val shadowAlarmManager = Shadows.shadowOf(alarmManager)
        val scheduledAlarms = shadowAlarmManager.scheduledAlarms
        assertTrue(
            "Expected setWindow alarms with 10-minute window for degraded standard items",
            scheduledAlarms.any { it.windowLengthMs == AlarmSchedulerGateway.INEXACT_WINDOW_MILLIS },
        )

        // Verify WorkManager fallback jobs are enqueued ONLY for degraded standard schedules, never for pinned setAlarmClock
        val workManager = WorkManager.getInstance(context)
        val standardReminderWork = workManager.getWorkInfosForUniqueWork(
            AndroidAlarmSchedulerGateway.reminderFallbackWorkName("sched-standard-bill"),
        ).get()
        assertEquals(1, standardReminderWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, standardReminderWork.single().state)

        val standardSmsWork = workManager.getWorkInfosForUniqueWork(
            AndroidAlarmSchedulerGateway.messageFallbackWorkName("sms-standard-1"),
        ).get()
        assertEquals(1, standardSmsWork.size)
        assertEquals(WorkInfo.State.ENQUEUED, standardSmsWork.single().state)

        val pinnedReminderWork = workManager.getWorkInfosForUniqueWork(
            AndroidAlarmSchedulerGateway.reminderFallbackWorkName("sched-irctc-pinned"),
        ).get()
        assertTrue(
            "Pinned setAlarmClock item must not enqueue degraded fallback work",
            pinnedReminderWork.isEmpty() || pinnedReminderWork.all { it.state == WorkInfo.State.CANCELLED },
        )
    }

    @Test
    fun `unlocking after unattended reboot posts a single grouped catch-up notification and pauses overdue scheduled SMS in Needs attention`() = runTest {
        val beforeRebootMillis = 1_765_000_000_000L
        val afterUnlockMillis = beforeRebootMillis + 8 * 3_600_000L // 8 hours later after overnight reboot

        val exactChecker = FakeExactAlarmChecker(granted = false)
        val unlockChecker = FakeUserUnlockChecker(unlocked = true)
        val alarmGateway = AndroidAlarmSchedulerGateway(context)
        val radioGateway = RecordingSmsRadioGateway(
            fixedSegments = listOf("Part 1 text ", "Part 2 text ", "Part 3 text"),
        )
        val notifier = AndroidPostUnlockCatchUpNotifier(context)

        val orchestrator = AndroidScheduleOrchestrator(
            ledgerDaoProvider = Provider { database.scheduleLedgerDao() },
            userUnlockChecker = unlockChecker,
            exactAlarmCapabilityChecker = exactChecker,
            alarmSchedulerGateway = alarmGateway,
            smsRadioGateway = radioGateway,
            catchUpNotifier = notifier,
        )

        // Schedule 2 reminders and 1 multipart SMS due during the overnight window
        orchestrator.scheduleReminder(
            request = CreateReminderRequest(
                reminderId = "rem-overdue-1",
                scheduleId = "sched-overdue-1",
                title = "IRCTC Train 12951 · Mumbai Rajdhani",
                subtitle = "Departs 06:15 AM · Alert 90 min before",
                formattedTimeLabel = "04:45 AM",
                category = ReminderCategory.TRAVEL,
                triggerEpochMillis = beforeRebootMillis + 2 * 3_600_000L,
                pinAsAlarmClock = true,
            ),
            nowMillis = beforeRebootMillis,
        )
        orchestrator.scheduleReminder(
            request = CreateReminderRequest(
                reminderId = "rem-overdue-2",
                scheduleId = "sched-overdue-2",
                title = "BESCOM Electricity Bill",
                subtitle = "Due 06:00 AM",
                formattedTimeLabel = "06:00 AM",
                category = ReminderCategory.BILL,
                triggerEpochMillis = beforeRebootMillis + 3 * 3_600_000L,
                pinAsAlarmClock = false,
            ),
            nowMillis = beforeRebootMillis,
        )
        orchestrator.scheduleSms(
            request = CreateScheduledSmsRequest(
                scheduleUuid = "sms-overdue-maa",
                conversationId = 99L,
                recipientAddress = "+91 98201 44120",
                recipientDisplayName = "Maa",
                simLabel = "Airtel SIM 1",
                subId = 1,
                bodyText = "Reached station safely. Boarding coach B2 now, call you soon.",
                scheduledForEpochMillis = beforeRebootMillis + 4 * 3_600_000L,
                formattedScheduledTime = "07:00 AM",
            ),
            nowMillis = beforeRebootMillis,
        )

        // Simulate Direct Boot lockout first: scan during lock does nothing and posts zero notifications
        unlockChecker.unlocked = false
        val lockedReport = orchestrator.runPostUnlockCatchUpScan(
            trigger = LifecycleReconcileTrigger.BOOT_COMPLETED,
            nowMillis = afterUnlockMillis - 5_000L,
        )
        assertFalse(lockedReport.notificationPosted)

        // Now user unlocks phone: Android fires ACTION_USER_UNLOCKED followed by BOOT_COMPLETED
        unlockChecker.unlocked = true
        val unlockReport = orchestrator.runPostUnlockCatchUpScan(
            trigger = LifecycleReconcileTrigger.USER_UNLOCKED,
            nowMillis = afterUnlockMillis,
        )
        val duplicateBootReport = orchestrator.runPostUnlockCatchUpScan(
            trigger = LifecycleReconcileTrigger.BOOT_COMPLETED,
            nowMillis = afterUnlockMillis + 500L,
        )

        assertEquals(2, unlockReport.overdueReminders.size)
        assertEquals(1, unlockReport.pausedScheduledMessages.size)
        assertEquals(2, duplicateBootReport.overdueReminders.size)
        assertEquals(1, duplicateBootReport.pausedScheduledMessages.size)

        // Guardrail: overdue scheduled SMS NEVER auto-sends after reboot/lockout
        assertTrue(
            "Overdue scheduled SMS must never auto-send without explicit user confirmation",
            radioGateway.dispatchCalls.isEmpty(),
        )
        val pausedSms = database.scheduleLedgerDao().getScheduledMessageById("sms-overdue-maa")!!
        assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, pausedSms.state)
        assertEquals(NeedsAttentionReason.OVERDUE_DURING_LOCK_OR_REBOOT.name, pausedSms.needsAttentionReason)

        // Notification Manager received ONLY a single grouped catch-up notification with lock-screen redaction
        val notificationManager = context.getSystemService(NotificationManager::class.java)!!
        val postedNotifications = Shadows.shadowOf(notificationManager).allNotifications
        assertEquals(
            "Expected exactly 1 grouped post-unlock catch-up notification across USER_UNLOCKED + BOOT_COMPLETED",
            1,
            postedNotifications.size,
        )
        val notification = postedNotifications.single()
        assertEquals("reminders", notification.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertNotNull("Lock-screen redacted publicVersion is required", notification.publicVersion)
    }

    @Test
    fun `radio completion callbacks delivered after background process death mark transmitted segments SENT without false NEEDS_ATTENTION transitions`() = runTest {
        val nowMillis = 1_765_100_000_000L
        val scheduleUuid = "sms-process-death-resilient"
        val threeSegments = listOf(
            "Segment 1: Boarding train 12951 at Mumbai Central.",
            "Segment 2: Coach A1 Berth 19 confirmed.",
            "Segment 3: Will reach New Delhi tomorrow morning.",
        )

        val radioGateway1 = RecordingSmsRadioGateway(fixedSegments = threeSegments)
        val orchestratorBeforeKill = AndroidScheduleOrchestrator(
            ledgerDaoProvider = Provider { database.scheduleLedgerDao() },
            userUnlockChecker = FakeUserUnlockChecker(unlocked = true),
            exactAlarmCapabilityChecker = FakeExactAlarmChecker(granted = true),
            alarmSchedulerGateway = AndroidAlarmSchedulerGateway(context),
            smsRadioGateway = radioGateway1,
            catchUpNotifier = AndroidPostUnlockCatchUpNotifier(context),
        )

        orchestratorBeforeKill.scheduleSms(
            request = CreateScheduledSmsRequest(
                scheduleUuid = scheduleUuid,
                conversationId = 7L,
                recipientAddress = "+91 98201 44120",
                recipientDisplayName = "Maa",
                simLabel = "Airtel SIM 1",
                subId = 1,
                bodyText = threeSegments.joinToString(" "),
                scheduledForEpochMillis = nowMillis + 60_000L,
                formattedScheduledTime = "06:00 AM",
            ),
            nowMillis = nowMillis,
        )

        // Due alarm triggers dispatch -> all 3 segments persisted as DISPATCHED_TO_RADIO on disk
        val dispatchedState = orchestratorBeforeKill.dispatchDueScheduledSms(
            scheduleUuid = scheduleUuid,
            nowMillis = nowMillis + 60_000L,
        )!!
        assertEquals(ScheduledMessageState.SENDING, dispatchedState.state)
        assertEquals(1, radioGateway1.dispatchCalls.size)
        val persistedParts = database.scheduleLedgerDao().getPartsForMessage(scheduleUuid)
        assertEquals(3, persistedParts.size)
        assertTrue(persistedParts.all { it.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name })

        // Verify deterministic PendingIntent request codes match recomputed values in a brand-new process
        persistedParts.forEach { part ->
            assertEquals(
                DeterministicPartRequestCode.forSegment(scheduleUuid, part.partIndex),
                part.pendingIntentRequestCode,
            )
        }

        // Simulate background OS process reclamation while cellular radio is still transmitting:
        // create a brand-new orchestrator instance against the persisted Room database and run APP_STARTUP reconciliation.
        val orchestratorAfterProcessRestart = AndroidScheduleOrchestrator(
            ledgerDaoProvider = Provider { database.scheduleLedgerDao() },
            userUnlockChecker = FakeUserUnlockChecker(unlocked = true),
            exactAlarmCapabilityChecker = FakeExactAlarmChecker(granted = true),
            alarmSchedulerGateway = AndroidAlarmSchedulerGateway(context),
            smsRadioGateway = RecordingSmsRadioGateway(fixedSegments = threeSegments),
            catchUpNotifier = AndroidPostUnlockCatchUpNotifier(context),
        )
        ScheduleOrchestratorLocator.testOverride = orchestratorAfterProcessRestart

        orchestratorAfterProcessRestart.reconcileAlarms(
            trigger = LifecycleReconcileTrigger.APP_STARTUP,
            nowMillis = nowMillis + 62_000L,
        )

        // Must NOT falsely downgrade in-flight SENDING segments to NEEDS_ATTENTION on process restart
        val afterStartupParent = database.scheduleLedgerDao().getScheduledMessageById(scheduleUuid)!!
        assertEquals(ScheduledMessageState.SENDING.name, afterStartupParent.state)

        // Deliver radio completion broadcasts via SmsSegmentSentReceiver using deterministic PendingIntent intents
        val androidRadioIntentBuilder = AndroidSmsRadioGateway(context)
        for ((idx, part) in persistedParts.withIndex()) {
            val pendingIntent = androidRadioIntentBuilder.buildSegmentSentPendingIntent(part)
            val shadowPendingIntent = Shadows.shadowOf(pendingIntent)
            assertEquals(part.pendingIntentRequestCode, shadowPendingIntent.requestCode)

            val savedIntent: Intent = shadowPendingIntent.savedIntent
            // Verify SmsSegmentSentReceiver URI/extras contract and record completion on restarted orchestrator
            assertEquals(SmsSegmentSentReceiver.ACTION_SMS_SEGMENT_SENT, savedIntent.action)
            assertEquals(scheduleUuid, savedIntent.getStringExtra(SmsSegmentSentReceiver.EXTRA_SCHEDULE_UUID))
            assertEquals(part.partIndex, savedIntent.getIntExtra(SmsSegmentSentReceiver.EXTRA_PART_INDEX, -1))

            val updatedParentState = orchestratorAfterProcessRestart.onSegmentRadioCompletion(
                scheduleUuid = savedIntent.getStringExtra(SmsSegmentSentReceiver.EXTRA_SCHEDULE_UUID)!!,
                partIndex = savedIntent.getIntExtra(SmsSegmentSentReceiver.EXTRA_PART_INDEX, -1),
                requestCode = savedIntent.getIntExtra(SmsSegmentSentReceiver.EXTRA_REQUEST_CODE, 0),
                radioSucceeded = true,
                radioResultCode = Activity.RESULT_OK,
                nowMillis = nowMillis + 63_000L + idx * 250L,
            )

            if (idx < 2) {
                assertEquals(
                    "Parent must stay SENDING without false NEEDS_ATTENTION while remaining parts are in flight",
                    ScheduledMessageState.SENDING,
                    updatedParentState,
                )
            } else {
                assertEquals(
                    "Parent must transition cleanly to SENT once final segment callback arrives",
                    ScheduledMessageState.SENT,
                    updatedParentState,
                )
            }
        }

        val finalParts = database.scheduleLedgerDao().getPartsForMessage(scheduleUuid)
        assertTrue(finalParts.all { it.state == ScheduledMessagePartState.SENT.name })
    }

    @Test
    fun `confirming retry sends ONLY FAILED segments and preserves SENT segments untouched`() = runTest {
        val nowMillis = 1_765_200_000_000L
        val scheduleUuid = "sms-maa-partial-failure"
        val threeSegments = listOf(
            "Maa, reached Mumbai Central safely.",
            "Train 12951 departed on time from Platform 1.",
            "Call me once you wake up — network dropping near tunnel.",
        )

        val radioGateway = RecordingSmsRadioGateway(fixedSegments = threeSegments)
        val orchestrator = AndroidScheduleOrchestrator(
            ledgerDaoProvider = Provider { database.scheduleLedgerDao() },
            userUnlockChecker = FakeUserUnlockChecker(unlocked = true),
            exactAlarmCapabilityChecker = FakeExactAlarmChecker(granted = false),
            alarmSchedulerGateway = AndroidAlarmSchedulerGateway(context),
            smsRadioGateway = radioGateway,
            catchUpNotifier = AndroidPostUnlockCatchUpNotifier(context),
        )

        orchestrator.scheduleSms(
            request = CreateScheduledSmsRequest(
                scheduleUuid = scheduleUuid,
                conversationId = 108L,
                recipientAddress = "+91 98201 44120",
                recipientDisplayName = "Maa",
                simLabel = "Airtel SIM 1",
                subId = 1,
                bodyText = threeSegments.joinToString(" "),
                scheduledForEpochMillis = nowMillis + 60_000L,
                formattedScheduledTime = "07:00 AM",
            ),
            nowMillis = nowMillis,
        )

        // Initial full dispatch sends all 3 parts
        orchestrator.dispatchDueScheduledSms(scheduleUuid, nowMillis + 60_000L)
        assertEquals(1, radioGateway.dispatchCalls.size)
        assertEquals(listOf(0, 1, 2), radioGateway.dispatchCalls.single().dispatchedParts.map { it.partIndex })

        val initialParts = database.scheduleLedgerDao().getPartsForMessage(scheduleUuid)
        val part0SentTime = nowMillis + 61_000L
        val part1SentTime = nowMillis + 61_200L
        val part2FailTime = nowMillis + 61_500L

        // Parts 0 and 1 succeed; Part 2 fails due to signal drop
        assertEquals(
            ScheduledMessageState.SENDING,
            orchestrator.onSegmentRadioCompletion(
                scheduleUuid = scheduleUuid,
                partIndex = 0,
                requestCode = initialParts[0].pendingIntentRequestCode,
                radioSucceeded = true,
                radioResultCode = Activity.RESULT_OK,
                nowMillis = part0SentTime,
            ),
        )
        assertEquals(
            ScheduledMessageState.SENDING,
            orchestrator.onSegmentRadioCompletion(
                scheduleUuid = scheduleUuid,
                partIndex = 1,
                requestCode = initialParts[1].pendingIntentRequestCode,
                radioSucceeded = true,
                radioResultCode = Activity.RESULT_OK,
                nowMillis = part1SentTime,
            ),
        )
        assertEquals(
            ScheduledMessageState.NEEDS_ATTENTION,
            orchestrator.onSegmentRadioCompletion(
                scheduleUuid = scheduleUuid,
                partIndex = 2,
                requestCode = initialParts[2].pendingIntentRequestCode,
                radioSucceeded = false,
                radioResultCode = SmsManager.RESULT_ERROR_NO_SERVICE,
                nowMillis = part2FailTime,
            ),
        )

        val pausedParent = database.scheduleLedgerDao().getScheduledMessageById(scheduleUuid)!!
        assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, pausedParent.state)
        assertEquals(NeedsAttentionReason.PARTIAL_MULTIPART_FAILURE.name, pausedParent.needsAttentionReason)

        // User opens messages/scheduler review sheet and confirms retry
        radioGateway.dispatchCalls.clear()
        val retryTime = nowMillis + 120_000L
        val retriedModel = orchestrator.confirmRetryUnsentSegments(
            scheduleUuid = scheduleUuid,
            nowMillis = retryTime,
        )!!

        assertEquals(ScheduledMessageState.SENDING, retriedModel.state)
        assertEquals("Expected exactly 1 retry radio call", 1, radioGateway.dispatchCalls.size)
        val retryCall = radioGateway.dispatchCalls.single()
        assertEquals(
            "Retry must dispatch ONLY FAILED segment index 2 and never re-send SENT segments 0 or 1",
            listOf(2),
            retryCall.dispatchedParts.map { it.partIndex },
        )
        assertEquals(threeSegments[2], retryCall.dispatchedParts.single().segmentText)

        // Verify SENT segments 0 & 1 were preserved completely untouched in Room ledger
        val partsDuringRetry = database.scheduleLedgerDao().getPartsForMessage(scheduleUuid)
        assertEquals(ScheduledMessagePartState.SENT.name, partsDuringRetry[0].state)
        assertEquals(1, partsDuringRetry[0].attemptCount)
        assertEquals(part0SentTime, partsDuringRetry[0].completedAtEpochMillis)

        assertEquals(ScheduledMessagePartState.SENT.name, partsDuringRetry[1].state)
        assertEquals(1, partsDuringRetry[1].attemptCount)
        assertEquals(part1SentTime, partsDuringRetry[1].completedAtEpochMillis)

        assertEquals(ScheduledMessagePartState.DISPATCHED_TO_RADIO.name, partsDuringRetry[2].state)
        assertEquals(2, partsDuringRetry[2].attemptCount)

        // Deliver radio RESULT_OK for retried Part 2 -> entire message transitions to SENT
        val finalParentState = orchestrator.onSegmentRadioCompletion(
            scheduleUuid = scheduleUuid,
            partIndex = 2,
            requestCode = partsDuringRetry[2].pendingIntentRequestCode,
            radioSucceeded = true,
            radioResultCode = Activity.RESULT_OK,
            nowMillis = retryTime + 500L,
        )
        assertEquals(ScheduledMessageState.SENT, finalParentState)
    }
}
