package com.mysmsapp.privatesms.core.model

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Delivery mechanism selected after reconciling per-item user alarm-clock opt-in
 * against `AlarmManager.canScheduleExactAlarms()`.
 */
enum class ScheduleDeliveryTier {
    /**
     * Explicit per-item user opt-in via `AlarmManager.setAlarmClock`.
     * Never enabled globally by default so routine bills do not clutter the status bar.
     */
    ALARM_CLOCK,

    /**
     * Standard exact wake alarm (`AlarmManager.setExactAndAllowWhileIdle`) when
     * `SCHEDULE_EXACT_ALARM` is granted.
     */
    EXACT_ALLOW_WHILE_IDLE,

    /**
     * Degraded fallback (`AlarmManager.setWindow` 10-minute window + `WorkManager`)
     * when `SCHEDULE_EXACT_ALARM` is denied or revoked and the item is not pinned as an alarm clock.
     */
    INEXACT_WINDOW_AND_WORK,
}

enum class ReminderCategory {
    TRAVEL,
    BILL,
    AUTOPAY,
    APPOINTMENT,
    CUSTOM,
}

enum class ReminderRecordState {
    ACTIVE,
    COMPLETED,
    EXPIRED,
    DISMISSED,
}

/**
 * Whole-message lifecycle states (`SPEC.md` Section 4.8).
 */
enum class ScheduledMessageState {
    SCHEDULED,
    SENDING,
    SENT,
    FAILED,
    NEEDS_ATTENTION,
}

/**
 * Per-segment radio transmission states stored in `scheduled_message_parts`.
 */
enum class ScheduledMessagePartState {
    QUEUED,
    DISPATCHED_TO_RADIO,
    SENT,
    FAILED,
}

enum class NeedsAttentionReason {
    OVERDUE_DURING_LOCK_OR_REBOOT,
    INTERRUPTED_DURING_SENDING,
    PARTIAL_MULTIPART_FAILURE,
    RADIO_FAILURE,
}

/**
 * Computes deterministic, non-negative 31-bit `PendingIntent` request codes from stable IDs
 * so radio completion callbacks and alarm triggers survive background process reclamation.
 */
object DeterministicPartRequestCode {
    private const val DOMAIN_SEGMENT = "privatesms:scheduled-part:v1"
    private const val DOMAIN_REMINDER_ALARM = "privatesms:reminder-alarm:v1"
    private const val DOMAIN_MESSAGE_ALARM = "privatesms:message-alarm:v1"

    fun forSegment(scheduleUuid: String, partIndex: Int): Int {
        require(scheduleUuid.isNotBlank()) { "scheduleUuid must not be blank" }
        require(partIndex >= 0) { "partIndex must be non-negative" }
        return positive31BitSha256("$DOMAIN_SEGMENT:$scheduleUuid:$partIndex")
    }

    fun forReminderSchedule(scheduleId: String): Int {
        require(scheduleId.isNotBlank()) { "scheduleId must not be blank" }
        return positive31BitSha256("$DOMAIN_REMINDER_ALARM:$scheduleId")
    }

    fun forScheduledMessage(scheduleUuid: String): Int {
        require(scheduleUuid.isNotBlank()) { "scheduleUuid must not be blank" }
        return positive31BitSha256("$DOMAIN_MESSAGE_ALARM:$scheduleUuid")
    }

    private fun positive31BitSha256(input: String): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        val raw = ((digest[0].toInt() and 0x7F) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        return if (raw == 0) 1 else raw
    }
}

data class ScheduledReminderItem(
    val reminderId: String,
    val scheduleId: String,
    val sourceSmsId: String?,
    val title: String,
    val subtitle: String,
    val formattedTimeLabel: String,
    val category: ReminderCategory,
    val triggerEpochMillis: Long,
    val amountPaise: Long?,
    val pinAsAlarmClock: Boolean,
    val deliveryTier: ScheduleDeliveryTier,
    val exactAlarmGranted: Boolean,
    val state: ReminderRecordState,
    val firedAtEpochMillis: Long?,
    val caughtUpAtEpochMillis: Long?,
)

data class ScheduledSmsPartItem(
    val scheduleUuid: String,
    val partIndex: Int,
    val totalParts: Int,
    val segmentText: String,
    val pendingIntentRequestCode: Int,
    val state: ScheduledMessagePartState,
    val lastRadioResultCode: Int?,
    val attemptCount: Int,
    val dispatchedAtEpochMillis: Long?,
    val completedAtEpochMillis: Long?,
)

data class ScheduledSmsWithParts(
    val scheduleUuid: String,
    val conversationId: Long,
    val recipientAddress: String,
    val recipientDisplayName: String,
    val simLabel: String,
    val subId: Int?,
    val bodyText: String,
    val scheduledForEpochMillis: Long,
    val formattedScheduledTime: String,
    val pinAsAlarmClock: Boolean,
    val deliveryTier: ScheduleDeliveryTier,
    val state: ScheduledMessageState,
    val needsAttentionReason: NeedsAttentionReason?,
    val attemptCount: Int,
    val parts: List<ScheduledSmsPartItem>,
) {
    val totalParts: Int
        get() = if (parts.isNotEmpty()) parts.size else 1

    val sentPartsCount: Int
        get() = parts.count { it.state == ScheduledMessagePartState.SENT }

    val failedPartsCount: Int
        get() = parts.count { it.state == ScheduledMessagePartState.FAILED }

    val queuedPartsCount: Int
        get() = parts.count { it.state == ScheduledMessagePartState.QUEUED }

    val firstUnsentOneBasedPartNumber: Int?
        get() = parts
            .filter { it.state != ScheduledMessagePartState.SENT }
            .minByOrNull { it.partIndex }
            ?.let { it.partIndex + 1 }

    val unsentPartsCount: Int
        get() = parts.count { it.state != ScheduledMessagePartState.SENT }
}

data class PostUnlockCatchUpReport(
    val scannedAtEpochMillis: Long,
    val overdueReminders: List<ScheduledReminderItem>,
    val pausedScheduledMessages: List<ScheduledSmsWithParts>,
    val notificationPosted: Boolean,
) {
    val hasItemsRequiringReview: Boolean
        get() = overdueReminders.isNotEmpty() || pausedScheduledMessages.isNotEmpty()
}
