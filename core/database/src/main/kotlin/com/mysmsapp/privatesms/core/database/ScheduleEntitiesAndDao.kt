package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.model.NeedsAttentionReason
import com.mysmsapp.privatesms.core.model.ReminderCategory
import com.mysmsapp.privatesms.core.model.ReminderRecordState
import com.mysmsapp.privatesms.core.model.ScheduleDeliveryTier
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.ScheduledReminderItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsPartItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "alarm_opt_in_reminders",
    indices = [
        Index(value = ["state", "due_at_epoch_millis"]),
        Index(value = ["source_sms_id"]),
    ],
)
data class AlarmOptInReminderEntity(
    @PrimaryKey
    @ColumnInfo(name = "reminder_id")
    val reminderId: String,
    @ColumnInfo(name = "source_sms_id")
    val sourceSmsId: String?,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "subtitle")
    val subtitle: String,
    @ColumnInfo(name = "formatted_time_label")
    val formattedTimeLabel: String,
    @ColumnInfo(name = "category")
    val category: String,
    @ColumnInfo(name = "due_at_epoch_millis")
    val dueAtEpochMillis: Long,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long?,
    @ColumnInfo(name = "pin_as_alarm_clock")
    val pinAsAlarmClock: Boolean,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Entity(
    tableName = "alarm_opt_in_reminder_schedules",
    foreignKeys = [
        ForeignKey(
            entity = AlarmOptInReminderEntity::class,
            parentColumns = ["reminder_id"],
            childColumns = ["reminder_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["reminder_id"]),
        Index(value = ["trigger_epoch_millis"]),
    ],
)
data class AlarmOptInReminderScheduleEntity(
    @PrimaryKey
    @ColumnInfo(name = "schedule_id")
    val scheduleId: String,
    @ColumnInfo(name = "reminder_id")
    val reminderId: String,
    @ColumnInfo(name = "trigger_epoch_millis")
    val triggerEpochMillis: Long,
    @ColumnInfo(name = "pin_as_alarm_clock")
    val pinAsAlarmClock: Boolean,
    @ColumnInfo(name = "delivery_tier")
    val deliveryTier: String,
    @ColumnInfo(name = "exact_alarm_granted")
    val exactAlarmGranted: Boolean,
    @ColumnInfo(name = "fired_at_epoch_millis")
    val firedAtEpochMillis: Long?,
    @ColumnInfo(name = "caught_up_at_epoch_millis")
    val caughtUpAtEpochMillis: Long?,
    @ColumnInfo(name = "snoozed_until_millis")
    val snoozedUntilMillis: Long?,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Entity(
    tableName = "alarm_opt_in_scheduled_messages",
    indices = [
        Index(value = ["state", "scheduled_for_epoch_millis"]),
    ],
)
data class AlarmOptInScheduledMessageEntity(
    @PrimaryKey
    @ColumnInfo(name = "schedule_uuid")
    val scheduleUuid: String,
    @ColumnInfo(name = "conversation_id")
    val conversationId: Long,
    @ColumnInfo(name = "recipient_address")
    val recipientAddress: String,
    @ColumnInfo(name = "recipient_display_name")
    val recipientDisplayName: String,
    @ColumnInfo(name = "sim_label")
    val simLabel: String,
    @ColumnInfo(name = "sub_id")
    val subId: Int?,
    @ColumnInfo(name = "body_text")
    val bodyText: String,
    @ColumnInfo(name = "scheduled_for_epoch_millis")
    val scheduledForEpochMillis: Long,
    @ColumnInfo(name = "formatted_scheduled_time")
    val formattedScheduledTime: String,
    @ColumnInfo(name = "pin_as_alarm_clock")
    val pinAsAlarmClock: Boolean,
    @ColumnInfo(name = "delivery_tier")
    val deliveryTier: String,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "needs_attention_reason")
    val needsAttentionReason: String?,
    @ColumnInfo(name = "attempt_count")
    val attemptCount: Int,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Entity(
    tableName = "alarm_opt_in_scheduled_message_parts",
    primaryKeys = ["schedule_uuid", "part_index"],
    foreignKeys = [
        ForeignKey(
            entity = AlarmOptInScheduledMessageEntity::class,
            parentColumns = ["schedule_uuid"],
            childColumns = ["schedule_uuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["schedule_uuid", "state"]),
        Index(value = ["pending_intent_request_code"]),
    ],
)
data class AlarmOptInScheduledMessagePartEntity(
    @ColumnInfo(name = "schedule_uuid")
    val scheduleUuid: String,
    @ColumnInfo(name = "part_index")
    val partIndex: Int,
    @ColumnInfo(name = "total_parts")
    val totalParts: Int,
    @ColumnInfo(name = "segment_text")
    val segmentText: String,
    @ColumnInfo(name = "pending_intent_request_code")
    val pendingIntentRequestCode: Int,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "last_radio_result_code")
    val lastRadioResultCode: Int?,
    @ColumnInfo(name = "attempt_count")
    val attemptCount: Int,
    @ColumnInfo(name = "dispatched_at_epoch_millis")
    val dispatchedAtEpochMillis: Long?,
    @ColumnInfo(name = "completed_at_epoch_millis")
    val completedAtEpochMillis: Long?,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
) {
    fun toDomainModel(): ScheduledSmsPartItem = ScheduledSmsPartItem(
        scheduleUuid = scheduleUuid,
        partIndex = partIndex,
        totalParts = totalParts,
        segmentText = segmentText,
        pendingIntentRequestCode = pendingIntentRequestCode,
        state = ScheduledMessagePartState.valueOf(state),
        lastRadioResultCode = lastRadioResultCode,
        attemptCount = attemptCount,
        dispatchedAtEpochMillis = dispatchedAtEpochMillis,
        completedAtEpochMillis = completedAtEpochMillis,
    )
}

fun AlarmOptInScheduledMessageEntity.toDomainModel(parts: List<AlarmOptInScheduledMessagePartEntity>): ScheduledSmsWithParts =
    ScheduledSmsWithParts(
        scheduleUuid = scheduleUuid,
        conversationId = conversationId,
        recipientAddress = recipientAddress,
        recipientDisplayName = recipientDisplayName,
        simLabel = simLabel,
        subId = subId,
        bodyText = bodyText,
        scheduledForEpochMillis = scheduledForEpochMillis,
        formattedScheduledTime = formattedScheduledTime,
        pinAsAlarmClock = pinAsAlarmClock,
        deliveryTier = ScheduleDeliveryTier.valueOf(deliveryTier),
        state = ScheduledMessageState.valueOf(state),
        needsAttentionReason = needsAttentionReason?.let(NeedsAttentionReason::valueOf),
        attemptCount = attemptCount,
        parts = parts.sortedBy { it.partIndex }.map(AlarmOptInScheduledMessagePartEntity::toDomainModel),
    )

fun AlarmOptInReminderEntity.toDomainModel(schedule: AlarmOptInReminderScheduleEntity): ScheduledReminderItem =
    ScheduledReminderItem(
        reminderId = reminderId,
        scheduleId = schedule.scheduleId,
        sourceSmsId = sourceSmsId,
        title = title,
        subtitle = subtitle,
        formattedTimeLabel = formattedTimeLabel,
        category = ReminderCategory.valueOf(category),
        triggerEpochMillis = schedule.triggerEpochMillis,
        amountPaise = amountPaise,
        pinAsAlarmClock = schedule.pinAsAlarmClock,
        deliveryTier = ScheduleDeliveryTier.valueOf(schedule.deliveryTier),
        exactAlarmGranted = schedule.exactAlarmGranted,
        state = ReminderRecordState.valueOf(state),
        firedAtEpochMillis = schedule.firedAtEpochMillis,
        caughtUpAtEpochMillis = schedule.caughtUpAtEpochMillis,
    )

data class PostUnlockScanDbResult(
    val newlyCaughtUpReminders: List<ScheduledReminderItem>,
    val pausedScheduledMessages: List<ScheduledSmsWithParts>,
)

data class PreparedDispatchPlan(
    val parent: AlarmOptInScheduledMessageEntity,
    val partsToDispatch: List<AlarmOptInScheduledMessagePartEntity>,
    val allPartsAfterPersist: List<AlarmOptInScheduledMessagePartEntity>,
)

@Dao
interface ScheduleLedgerDao {

    @Query("SELECT * FROM alarm_opt_in_reminders ORDER BY due_at_epoch_millis ASC")
    fun observeReminderEntities(): Flow<List<AlarmOptInReminderEntity>>

    @Query("SELECT * FROM alarm_opt_in_reminder_schedules ORDER BY trigger_epoch_millis ASC")
    fun observeReminderScheduleEntities(): Flow<List<AlarmOptInReminderScheduleEntity>>

    @Query("SELECT * FROM alarm_opt_in_scheduled_messages ORDER BY scheduled_for_epoch_millis ASC")
    fun observeScheduledMessageEntities(): Flow<List<AlarmOptInScheduledMessageEntity>>

    @Query("SELECT * FROM alarm_opt_in_scheduled_message_parts ORDER BY schedule_uuid ASC, part_index ASC")
    fun observeScheduledMessagePartEntities(): Flow<List<AlarmOptInScheduledMessagePartEntity>>

    @Query("SELECT * FROM alarm_opt_in_reminders WHERE reminder_id = :reminderId LIMIT 1")
    suspend fun getReminderById(reminderId: String): AlarmOptInReminderEntity?

    @Query("SELECT * FROM alarm_opt_in_reminder_schedules WHERE reminder_id = :reminderId ORDER BY trigger_epoch_millis ASC")
    suspend fun getSchedulesForReminder(reminderId: String): List<AlarmOptInReminderScheduleEntity>

    @Query("SELECT * FROM alarm_opt_in_reminder_schedules WHERE schedule_id = :scheduleId LIMIT 1")
    suspend fun getReminderScheduleById(scheduleId: String): AlarmOptInReminderScheduleEntity?

    @Query("SELECT * FROM alarm_opt_in_reminder_schedules WHERE fired_at_epoch_millis IS NULL ORDER BY trigger_epoch_millis ASC")
    suspend fun getPendingReminderSchedules(): List<AlarmOptInReminderScheduleEntity>

    @Query("SELECT * FROM alarm_opt_in_reminders")
    suspend fun getAllReminders(): List<AlarmOptInReminderEntity>

    @Query("SELECT * FROM alarm_opt_in_scheduled_messages WHERE schedule_uuid = :scheduleUuid LIMIT 1")
    suspend fun getScheduledMessageById(scheduleUuid: String): AlarmOptInScheduledMessageEntity?

    @Query("SELECT * FROM alarm_opt_in_scheduled_messages ORDER BY scheduled_for_epoch_millis ASC")
    suspend fun getAllScheduledMessages(): List<AlarmOptInScheduledMessageEntity>

    @Query("SELECT * FROM alarm_opt_in_scheduled_messages WHERE state = 'SCHEDULED' ORDER BY scheduled_for_epoch_millis ASC")
    suspend fun getActiveScheduledMessages(): List<AlarmOptInScheduledMessageEntity>

    @Query("SELECT * FROM alarm_opt_in_scheduled_message_parts WHERE schedule_uuid = :scheduleUuid ORDER BY part_index ASC")
    suspend fun getPartsForMessage(scheduleUuid: String): List<AlarmOptInScheduledMessagePartEntity>

    @Query("SELECT * FROM alarm_opt_in_scheduled_message_parts WHERE pending_intent_request_code = :requestCode LIMIT 1")
    suspend fun getPartByRequestCode(requestCode: Int): AlarmOptInScheduledMessagePartEntity?

    @Upsert
    suspend fun upsertReminder(entity: AlarmOptInReminderEntity)

    @Upsert
    suspend fun upsertReminderSchedule(entity: AlarmOptInReminderScheduleEntity)

    @Upsert
    suspend fun upsertScheduledMessage(entity: AlarmOptInScheduledMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScheduledMessageParts(parts: List<AlarmOptInScheduledMessagePartEntity>)

    @Upsert
    suspend fun upsertScheduledMessagePart(part: AlarmOptInScheduledMessagePartEntity)

    @Query("DELETE FROM alarm_opt_in_scheduled_messages WHERE schedule_uuid = :scheduleUuid")
    suspend fun deleteScheduledMessage(scheduleUuid: String)

    @Transaction
    suspend fun insertReminderWithSchedule(
        reminder: AlarmOptInReminderEntity,
        schedule: AlarmOptInReminderScheduleEntity,
    ): ScheduledReminderItem {
        upsertReminder(reminder)
        upsertReminderSchedule(schedule)
        return reminder.toDomainModel(schedule)
    }

    @Transaction
    suspend fun insertScheduledMessageWithParts(
        message: AlarmOptInScheduledMessageEntity,
        parts: List<AlarmOptInScheduledMessagePartEntity>,
    ): ScheduledSmsWithParts {
        upsertScheduledMessage(message)
        upsertScheduledMessageParts(parts)
        return message.toDomainModel(parts)
    }

    @Transaction
    suspend fun updateReminderAlarmClockPin(
        reminderId: String,
        pinAsAlarmClock: Boolean,
        exactAlarmGranted: Boolean,
        nowMillis: Long,
    ): ScheduledReminderItem? {
        val reminder = getReminderById(reminderId) ?: return null
        val schedules = getSchedulesForReminder(reminderId)
        val tier = computeDeliveryTier(pinAsAlarmClock, exactAlarmGranted)
        val updatedReminder = reminder.copy(
            pinAsAlarmClock = pinAsAlarmClock,
            updatedAtEpochMillis = nowMillis,
        )
        upsertReminder(updatedReminder)
        var primaryUpdatedSchedule: AlarmOptInReminderScheduleEntity? = null
        for (schedule in schedules) {
            val updatedSchedule = schedule.copy(
                pinAsAlarmClock = pinAsAlarmClock,
                deliveryTier = tier.name,
                exactAlarmGranted = exactAlarmGranted,
                updatedAtEpochMillis = nowMillis,
            )
            upsertReminderSchedule(updatedSchedule)
            if (primaryUpdatedSchedule == null) {
                primaryUpdatedSchedule = updatedSchedule
            }
        }
        return primaryUpdatedSchedule?.let { updatedReminder.toDomainModel(it) }
    }

    @Transaction
    suspend fun markReminderScheduleFired(
        scheduleId: String,
        nowMillis: Long,
    ): ScheduledReminderItem? {
        val schedule = getReminderScheduleById(scheduleId) ?: return null
        if (schedule.firedAtEpochMillis != null) {
            val existingReminder = getReminderById(schedule.reminderId) ?: return null
            return existingReminder.toDomainModel(schedule)
        }
        val reminder = getReminderById(schedule.reminderId) ?: return null
        val updatedSchedule = schedule.copy(
            firedAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
        )
        upsertReminderSchedule(updatedSchedule)
        return reminder.toDomainModel(updatedSchedule)
    }

    /**
     * Reconciles `canScheduleExactAlarms` across all unfired future reminder schedules and
     * `SCHEDULED` future SMS items. User-pinned `ALARM_CLOCK` items remain on `ALARM_CLOCK`
     * even when `SCHEDULE_EXACT_ALARM` is denied or revoked.
     */
    @Transaction
    suspend fun reconcileDeliveryTiers(
        exactAlarmGranted: Boolean,
        nowMillis: Long,
    ): Pair<List<AlarmOptInReminderScheduleEntity>, List<AlarmOptInScheduledMessageEntity>> {
        val reconciledReminders = mutableListOf<AlarmOptInReminderScheduleEntity>()
        for (schedule in getPendingReminderSchedules()) {
            if (schedule.triggerEpochMillis > nowMillis) {
                val tier = computeDeliveryTier(schedule.pinAsAlarmClock, exactAlarmGranted)
                val updated = schedule.copy(
                    deliveryTier = tier.name,
                    exactAlarmGranted = exactAlarmGranted,
                    updatedAtEpochMillis = nowMillis,
                )
                upsertReminderSchedule(updated)
                reconciledReminders += updated
            }
        }

        val reconciledMessages = mutableListOf<AlarmOptInScheduledMessageEntity>()
        for (message in getActiveScheduledMessages()) {
            if (message.scheduledForEpochMillis > nowMillis) {
                val tier = computeDeliveryTier(message.pinAsAlarmClock, exactAlarmGranted)
                val updated = message.copy(
                    deliveryTier = tier.name,
                    updatedAtEpochMillis = nowMillis,
                )
                upsertScheduledMessage(updated)
                reconciledMessages += updated
            }
        }

        return reconciledReminders to reconciledMessages
    }

    /**
     * Post-unlock catch-up scan executed on `BOOT_COMPLETED` and `ACTION_USER_UNLOCKED`.
     * - Marks unfired overdue reminders (`trigger_epoch_millis <= nowMillis`) as caught up once
     *   so consecutive `USER_UNLOCKED` + `BOOT_COMPLETED` broadcasts never double-notify.
     * - Transitions overdue `SCHEDULED` messages and reboot-interrupted `SENDING` messages to
     *   `NEEDS_ATTENTION` without auto-sending (`SPEC.md` Section 4.8).
     */
    @Transaction
    suspend fun runPostUnlockCatchUpTransaction(
        nowMillis: Long,
        deviceRebooted: Boolean,
    ): PostUnlockScanDbResult {
        val remindersById = getAllReminders().associateBy { it.reminderId }
        val newlyCaughtUpReminders = mutableListOf<ScheduledReminderItem>()

        for (schedule in getPendingReminderSchedules()) {
            if (schedule.triggerEpochMillis <= nowMillis && schedule.caughtUpAtEpochMillis == null) {
                val parent = remindersById[schedule.reminderId] ?: continue
                if (parent.state != ReminderRecordState.ACTIVE.name) continue
                val updatedSchedule = schedule.copy(
                    firedAtEpochMillis = nowMillis,
                    caughtUpAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                )
                upsertReminderSchedule(updatedSchedule)
                newlyCaughtUpReminders += parent.toDomainModel(updatedSchedule)
            }
        }

        val pausedMessages = mutableListOf<ScheduledSmsWithParts>()
        for (message in getAllScheduledMessages()) {
            when (ScheduledMessageState.valueOf(message.state)) {
                ScheduledMessageState.SCHEDULED -> {
                    if (message.scheduledForEpochMillis <= nowMillis) {
                        val parts = getPartsForMessage(message.scheduleUuid)
                        val updatedMessage = message.copy(
                            state = ScheduledMessageState.NEEDS_ATTENTION.name,
                            needsAttentionReason = NeedsAttentionReason.OVERDUE_DURING_LOCK_OR_REBOOT.name,
                            updatedAtEpochMillis = nowMillis,
                        )
                        upsertScheduledMessage(updatedMessage)
                        pausedMessages += updatedMessage.toDomainModel(parts)
                    }
                }

                ScheduledMessageState.SENDING -> {
                    // Only interrupt in-flight SENDING across a genuine OS reboot (which power-cycled the modem)
                    // or if a segment has been abandoned beyond the radio timeout window.
                    val parts = getPartsForMessage(message.scheduleUuid)
                    val isStale = parts.all { part ->
                        val dispatchedAt = part.dispatchedAtEpochMillis ?: message.updatedAtEpochMillis
                        nowMillis - dispatchedAt >= STALE_RADIO_DISPATCH_TIMEOUT_MILLIS
                    }
                    if (deviceRebooted || isStale) {
                        val updatedParts = parts.map { part ->
                            if (part.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name) {
                                part.copy(
                                    state = ScheduledMessagePartState.FAILED.name,
                                    updatedAtEpochMillis = nowMillis,
                                )
                            } else {
                                part
                            }
                        }
                        upsertScheduledMessageParts(updatedParts)
                        val sentAny = updatedParts.any { it.state == ScheduledMessagePartState.SENT.name }
                        val reason = if (sentAny) {
                            NeedsAttentionReason.PARTIAL_MULTIPART_FAILURE
                        } else {
                            NeedsAttentionReason.INTERRUPTED_DURING_SENDING
                        }
                        val updatedMessage = message.copy(
                            state = ScheduledMessageState.NEEDS_ATTENTION.name,
                            needsAttentionReason = reason.name,
                            updatedAtEpochMillis = nowMillis,
                        )
                        upsertScheduledMessage(updatedMessage)
                        pausedMessages += updatedMessage.toDomainModel(updatedParts)
                    }
                }

                ScheduledMessageState.NEEDS_ATTENTION -> {
                    val parts = getPartsForMessage(message.scheduleUuid)
                    pausedMessages += message.toDomainModel(parts)
                }

                ScheduledMessageState.SENT,
                ScheduledMessageState.FAILED,
                -> Unit
            }
        }

        return PostUnlockScanDbResult(
            newlyCaughtUpReminders = newlyCaughtUpReminders,
            pausedScheduledMessages = pausedMessages,
        )
    }

    /**
     * Persists `SENDING` on the parent row and `DISPATCHED_TO_RADIO` on target segments BEFORE
     * calling `SmsManager`.
     *
     * @param retryOnly When true (user confirmed retry from review sheet), selects strictly
     *   non-`SENT` (`FAILED` or unstarted `QUEUED`) segments and leaves `SENT` segments untouched.
     */
    @Transaction
    suspend fun prepareSegmentsForRadioDispatch(
        scheduleUuid: String,
        nowMillis: Long,
        retryOnly: Boolean,
    ): PreparedDispatchPlan? {
        val message = getScheduledMessageById(scheduleUuid) ?: return null
        val currentState = ScheduledMessageState.valueOf(message.state)

        if (currentState == ScheduledMessageState.SENT) {
            return null
        }
        if (!retryOnly && currentState != ScheduledMessageState.SCHEDULED) {
            return null
        }

        val existingParts = getPartsForMessage(scheduleUuid)
        if (existingParts.isEmpty()) return null

        val eligibleParts = existingParts.filter { part ->
            when (ScheduledMessagePartState.valueOf(part.state)) {
                ScheduledMessagePartState.SENT -> false
                ScheduledMessagePartState.DISPATCHED_TO_RADIO -> false
                ScheduledMessagePartState.FAILED -> true
                ScheduledMessagePartState.QUEUED -> true
            }
        }

        if (eligibleParts.isEmpty()) {
            // All segments already SENT or currently in-flight on the radio.
            if (existingParts.all { it.state == ScheduledMessagePartState.SENT.name }) {
                val finalized = message.copy(
                    state = ScheduledMessageState.SENT.name,
                    needsAttentionReason = null,
                    updatedAtEpochMillis = nowMillis,
                )
                upsertScheduledMessage(finalized)
            }
            return null
        }

        val eligibleIndices = eligibleParts.map { it.partIndex }.toSet()
        val dispatchedParts = mutableListOf<AlarmOptInScheduledMessagePartEntity>()
        val allUpdatedParts = existingParts.map { part ->
            if (part.partIndex in eligibleIndices) {
                part.copy(
                    state = ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
                    attemptCount = part.attemptCount + 1,
                    dispatchedAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ).also(dispatchedParts::add)
            } else {
                // CRITICAL INVARIANT: SENT parts remain untouched (same state, attemptCount, timestamps).
                part
            }
        }

        val updatedMessage = message.copy(
            state = ScheduledMessageState.SENDING.name,
            needsAttentionReason = null,
            attemptCount = message.attemptCount + 1,
            updatedAtEpochMillis = nowMillis,
        )

        upsertScheduledMessage(updatedMessage)
        upsertScheduledMessageParts(dispatchedParts)

        return PreparedDispatchPlan(
            parent = updatedMessage,
            partsToDispatch = dispatchedParts,
            allPartsAfterPersist = allUpdatedParts,
        )
    }

    /**
     * Applies a per-segment radio completion callback (`Activity.RESULT_OK` -> `SENT`, else `FAILED`)
     * matched by `(scheduleUuid, partIndex)` or fallback deterministic `requestCode`.
     *
     * Survives background process reclamation: while other segments remain `DISPATCHED_TO_RADIO`,
     * parent state stays `SENDING` (zero false `NEEDS_ATTENTION` transitions). Once all in-flight
     * segments settle, parent transitions to `SENT` if every segment is `SENT`, or `NEEDS_ATTENTION`
     * if any segment failed.
     */
    @Transaction
    suspend fun recordSegmentRadioResult(
        scheduleUuid: String,
        partIndex: Int,
        requestCode: Int,
        radioSucceeded: Boolean,
        radioResultCode: Int,
        nowMillis: Long,
    ): ScheduledMessageState? {
        val targetPart = getPartsForMessage(scheduleUuid).firstOrNull { it.partIndex == partIndex }
            ?: getPartByRequestCode(requestCode)
            ?: return null

        val parent = getScheduledMessageById(targetPart.scheduleUuid) ?: return null

        // Idempotent terminal guard: once a segment is recorded SENT, duplicate broadcasts keep it SENT.
        val updatedPart = if (targetPart.state == ScheduledMessagePartState.SENT.name) {
            targetPart
        } else {
            targetPart.copy(
                state = if (radioSucceeded) {
                    ScheduledMessagePartState.SENT.name
                } else {
                    ScheduledMessagePartState.FAILED.name
                },
                lastRadioResultCode = radioResultCode,
                completedAtEpochMillis = nowMillis,
                updatedAtEpochMillis = nowMillis,
            ).also { upsertScheduledMessagePart(it) }
        }

        val allParts = getPartsForMessage(parent.scheduleUuid).map { existing ->
            if (existing.partIndex == updatedPart.partIndex) updatedPart else existing
        }

        val allSent = allParts.all { it.state == ScheduledMessagePartState.SENT.name }
        val anyInFlight = allParts.any { it.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name }
        val anySent = allParts.any { it.state == ScheduledMessagePartState.SENT.name }

        val (nextParentState, nextReason) = when {
            allSent -> ScheduledMessageState.SENT to null
            anyInFlight -> ScheduledMessageState.SENDING to null
            anySent -> ScheduledMessageState.NEEDS_ATTENTION to NeedsAttentionReason.PARTIAL_MULTIPART_FAILURE
            else -> ScheduledMessageState.NEEDS_ATTENTION to NeedsAttentionReason.RADIO_FAILURE
        }

        val updatedParent = parent.copy(
            state = nextParentState.name,
            needsAttentionReason = nextReason?.name,
            updatedAtEpochMillis = nowMillis,
        )
        upsertScheduledMessage(updatedParent)
        return nextParentState
    }

    companion object {
        const val STALE_RADIO_DISPATCH_TIMEOUT_MILLIS = 10 * 60_000L

        fun computeDeliveryTier(
            pinAsAlarmClock: Boolean,
            exactAlarmGranted: Boolean,
        ): ScheduleDeliveryTier = when {
            pinAsAlarmClock -> ScheduleDeliveryTier.ALARM_CLOCK
            exactAlarmGranted -> ScheduleDeliveryTier.EXACT_ALLOW_WHILE_IDLE
            else -> ScheduleDeliveryTier.INEXACT_WINDOW_AND_WORK
        }
    }
}
