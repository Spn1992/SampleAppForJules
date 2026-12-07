package com.mysmsapp.privatesms.domain

import com.mysmsapp.privatesms.core.model.PostUnlockCatchUpReport
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.ScheduledReminderItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class LifecycleReconcileTrigger {
    APP_STARTUP,
    ACTIVITY_RESUME,
    BOOT_COMPLETED,
    USER_UNLOCKED,
    PACKAGE_REPLACED,
    TIME_CHANGED,
    TIMEZONE_CHANGED,
    EXACT_ALARM_PERMISSION_CHANGED,
}

data class CreateReminderRequest(
    val reminderId: String,
    val scheduleId: String,
    val sourceSmsId: String? = null,
    val title: String,
    val subtitle: String,
    val formattedTimeLabel: String,
    val category: ReminderCategory,
    val triggerEpochMillis: Long,
    val amountPaise: Long? = null,
    val pinAsAlarmClock: Boolean = false,
)

data class CreateScheduledSmsRequest(
    val scheduleUuid: String,
    val conversationId: Long,
    val recipientAddress: String,
    val recipientDisplayName: String,
    val simLabel: String = "Default SIM",
    val subId: Int? = null,
    val bodyText: String,
    val scheduledForEpochMillis: Long,
    val formattedScheduledTime: String,
    val pinAsAlarmClock: Boolean = false,
)

/**
 * Architectural boundary coordinating exact-alarm capability reconciliation, per-item
 * `AlarmManager.setAlarmClock` opt-in, post-unlock catch-up scans, and per-segment
 * multipart scheduled SMS dispatch/retry.
 */
interface ScheduleOrchestrator {
    val canScheduleExactAlarms: StateFlow<Boolean>
    val latestCatchUpReport: StateFlow<PostUnlockCatchUpReport?>

    fun observeReminders(): Flow<List<ScheduledReminderItem>>
    fun observeScheduledMessages(): Flow<List<ScheduledSmsWithParts>>

    suspend fun scheduleReminder(request: CreateReminderRequest, nowMillis: Long = System.currentTimeMillis()): ScheduledReminderItem
    suspend fun setReminderAlarmClockPin(
        reminderId: String,
        pinAsAlarmClock: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ): ScheduledReminderItem?

    suspend fun scheduleSms(request: CreateScheduledSmsRequest, nowMillis: Long = System.currentTimeMillis()): ScheduledSmsWithParts
    suspend fun cancelScheduledSms(scheduleUuid: String, nowMillis: Long = System.currentTimeMillis())

    /**
     * Reconciles `AlarmManager.canScheduleExactAlarms()` across all active reminders and
     * scheduled messages, degrading non-pinned schedules to `setWindow` + `WorkManager`
     * while preserving user-pinned `setAlarmClock` items.
     */
    suspend fun reconcileAlarms(
        trigger: LifecycleReconcileTrigger,
        nowMillis: Long = System.currentTimeMillis(),
    )

    /**
     * Runs an idempotent post-unlock catch-up scan on `BOOT_COMPLETED` and `ACTION_USER_UNLOCKED`,
     * grouping overdue reminders into a single catch-up notification and holding overdue or
     * reboot-interrupted scheduled SMS in `NEEDS_ATTENTION`.
     */
    suspend fun runPostUnlockCatchUpScan(
        trigger: LifecycleReconcileTrigger,
        nowMillis: Long = System.currentTimeMillis(),
    ): PostUnlockCatchUpReport

    /**
     * Dispatches a due scheduled SMS by persisting `SENDING` and per-segment `DISPATCHED_TO_RADIO`
     * rows before invoking the radio gateway.
     */
    suspend fun dispatchDueScheduledSms(
        scheduleUuid: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): ScheduledSmsWithParts?

    /**
     * Records a radio completion callback delivered via deterministic per-segment `PendingIntent`,
     * even if background process death occurred while segments were in-flight.
     */
    suspend fun onSegmentRadioCompletion(
        scheduleUuid: String,
        partIndex: Int,
        requestCode: Int,
        radioSucceeded: Boolean,
        radioResultCode: Int,
        nowMillis: Long = System.currentTimeMillis(),
    ): ScheduledMessageState?

    /**
     * User-confirmed retry from the review or catch-up sheet: sends ONLY `FAILED` segments
     * (or `QUEUED` segments for an unstarted message paused during reboot/lockout) while
     * preserving `SENT` segments untouched.
     */
    suspend fun confirmRetryUnsentSegments(
        scheduleUuid: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): ScheduledSmsWithParts?

    fun dismissCatchUpSheet()
}
