package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.database.SuppressionSqlPredicates.REMINDER_NOT_SUPPRESSED_SQL
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID

private const val REMINDER_SQLITE_IN_CHUNK_SIZE = 500

// Each sourceMessageId expands to 4 SQLite bind parameters across the 3 UNION branches
// (1 in suppression_tombstone + 1 in message_meta + 2 candidate messageIds in classification_audit_records).
// 200 * 4 = 800 bind parameters, staying well below SQLite's 999 limit on API 26-30.
internal const val REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE = 200

internal fun buildSpamAuditMessageIds(sourceMessageIds: List<Long>): List<String> =
    ArrayList<String>(sourceMessageIds.size * 2).apply {
        for (id in sourceMessageIds) {
            add("sms:$id")
            add(id.toString())
        }
    }

@Entity(
    tableName = "reminders",
    indices = [
        Index(value = ["status", "event_epoch_millis"], name = "idx_rem_status_time"),
        Index(value = ["source_message_id"], name = "idx_rem_source_msg"),
        Index(value = ["event_epoch_millis"], name = "idx_rem_event_time"),
        Index(value = ["source_thread_id"], name = "idx_rem_source_thread"),
        Index(value = ["normalized_sender_key"], name = "idx_rem_norm_sender"),
        Index(value = ["matched_transaction_id"], name = "idx_rem_matched_txn"),
    ],
)
data class ReminderEntity(
    @PrimaryKey
    @ColumnInfo(name = "reminder_id")
    val reminderId: String,
    @ColumnInfo(name = "source_message_id")
    val sourceMessageId: Long? = null,
    @ColumnInfo(name = "reminder_type")
    val reminderType: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "provider_name")
    val providerName: String? = null,
    @ColumnInfo(name = "event_epoch_millis")
    val eventEpochMillis: Long,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long? = null,
    @ColumnInfo(name = "reference_code")
    val referenceCode: String? = null,
    @ColumnInfo(name = "status")
    val status: String,
    @ColumnInfo(name = "recurrence_rule")
    val recurrenceRule: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "user_modified_at_epoch_millis")
    val userModifiedAtEpochMillis: Long? = null,
    @ColumnInfo(name = "matched_transaction_id")
    val matchedTransactionId: String? = null,
    @ColumnInfo(name = "last_reconciled_payment_epoch_millis")
    val lastReconciledPaymentEpochMillis: Long? = null,
    @ColumnInfo(name = "last_reconciled_transaction_id")
    val lastReconciledTransactionId: String? = null,
    @ColumnInfo(name = "delivery_stage")
    val deliveryStage: String? = null,
    @ColumnInfo(name = "source_thread_id")
    val sourceThreadId: Long? = null,
    @ColumnInfo(name = "normalized_sender_key")
    val normalizedSenderKey: String? = null,
    @ColumnInfo(name = "conversation_sender")
    val conversationSender: String? = null,
)

@Entity(
    tableName = "reminder_schedules",
    foreignKeys = [
        ForeignKey(
            entity = ReminderEntity::class,
            parentColumns = ["reminder_id"],
            childColumns = ["reminder_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["reminder_id"], name = "idx_rem_sched_reminder"),
        Index(value = ["trigger_epoch_millis"], name = "idx_rem_sched_trigger"),
        Index(value = ["fired_at_epoch_millis", "reminder_id"], name = "idx_rem_sched_fired_reminder"),
    ],
)
data class ReminderScheduleEntity(
    @PrimaryKey
    @ColumnInfo(name = "schedule_id")
    val scheduleId: String,
    @ColumnInfo(name = "reminder_id")
    val reminderId: String,
    @ColumnInfo(name = "trigger_epoch_millis")
    val triggerEpochMillis: Long,
    @ColumnInfo(name = "exact_alarm_granted")
    val exactAlarmGranted: Boolean,
    @ColumnInfo(name = "fired_at_epoch_millis")
    val firedAtEpochMillis: Long? = null,
    @ColumnInfo(name = "fired_in_direct_boot")
    val firedInDirectBoot: Boolean = false,
    @ColumnInfo(name = "snoozed_until_millis")
    val snoozedUntilMillis: Long? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

object ReminderPaymentSource {
    const val MANUAL: String = "MANUAL"
    const val AUTO_RECONCILED: String = "AUTO_RECONCILED"
}

@Entity(
    tableName = "reminder_payments",
    foreignKeys = [
        ForeignKey(
            entity = ReminderEntity::class,
            parentColumns = ["reminder_id"],
            childColumns = ["reminder_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["reminder_id", "paid_at_epoch_millis"], name = "idx_rem_pay_reminder_time"),
        Index(
            value = ["reminder_id", "linked_transaction_id"],
            unique = true,
            name = "idx_rem_pay_reminder_txn",
        ),
        Index(value = ["linked_transaction_id"], name = "idx_rem_pay_linked_txn"),
    ],
)
data class ReminderPaymentEntity(
    @PrimaryKey
    @ColumnInfo(name = "payment_id")
    val paymentId: String,
    @ColumnInfo(name = "reminder_id")
    val reminderId: String,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long,
    @ColumnInfo(name = "paid_at_epoch_millis")
    val paidAtEpochMillis: Long,
    @ColumnInfo(name = "source_type")
    val sourceType: String,
    @ColumnInfo(name = "note")
    val note: String? = null,
    @ColumnInfo(name = "linked_transaction_id")
    val linkedTransactionId: String? = null,
    @ColumnInfo(name = "cycle_event_epoch_millis")
    val cycleEventEpochMillis: Long,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
)

data class ReminderWithSchedules(
    @Embedded
    val reminder: ReminderEntity,
    @Relation(
        parentColumn = "reminder_id",
        entityColumn = "reminder_id",
    )
    val schedules: List<ReminderScheduleEntity>,
    @Relation(
        parentColumn = "reminder_id",
        entityColumn = "reminder_id",
    )
    val payments: List<ReminderPaymentEntity> = emptyList(),
) {
    val currentCyclePayments: List<ReminderPaymentEntity>
        get() =
            payments
                .filter { it.cycleEventEpochMillis == reminder.eventEpochMillis }
                .sortedWith(
                    compareByDescending<ReminderPaymentEntity> { it.paidAtEpochMillis }
                        .thenByDescending { it.createdAtEpochMillis }
                        .thenBy { it.paymentId },
                )

    val pastCyclePayments: List<ReminderPaymentEntity>
        get() =
            payments
                .filter { it.cycleEventEpochMillis != reminder.eventEpochMillis }
                .sortedWith(
                    compareByDescending<ReminderPaymentEntity> { it.cycleEventEpochMillis }
                        .thenByDescending { it.paidAtEpochMillis }
                        .thenByDescending { it.createdAtEpochMillis }
                        .thenByDescending { it.paymentId },
                )

    val paidAmountPaise: Long
        get() = currentCyclePayments.sumOf { it.amountPaise.coerceAtLeast(0L) }

    val remainingAmountPaise: Long?
        get() = reminder.amountPaise?.let { total -> (total - paidAmountPaise).coerceAtLeast(0L) }
}

/**
 * Lightweight projection for active bill reminders and their current-cycle payment totals,
 * avoiding `reminder_schedules` joins and `SUGGESTED`/`COMPLETED` union branches.
 */
data class ActiveBillReminderSummary(
    @ColumnInfo(name = "reminder_id")
    val reminderId: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "provider_name")
    val providerName: String? = null,
    @ColumnInfo(name = "event_epoch_millis")
    val eventEpochMillis: Long,
    @ColumnInfo(name = "amount_paise")
    val amountPaise: Long? = null,
    @ColumnInfo(name = "paid_amount_paise")
    val paidAmountPaise: Long = 0L,
    @ColumnInfo(name = "source_thread_id")
    val sourceThreadId: Long? = null,
    @ColumnInfo(name = "normalized_sender_key")
    val normalizedSenderKey: String? = null,
    @ColumnInfo(name = "conversation_sender")
    val conversationSender: String? = null,
) {
    val remainingAmountPaise: Long?
        get() = amountPaise?.let { total -> (total - paidAmountPaise).coerceAtLeast(0L) }
}

data class AutoReconciledPaymentsBatchResult(
    val existingPayments: List<ReminderPaymentEntity>,
    val insertedRowIds: List<Long>,
)

data class PendingActiveReminderSchedule(
    @Embedded
    val schedule: ReminderScheduleEntity,
    @ColumnInfo(name = "reminder_type")
    val reminderType: String,
)

@Entity(
    tableName = "scheduled_messages",
    indices = [
        Index(value = ["state", "scheduled_for_epoch_millis"], name = "idx_sched_state_time"),
        Index(
            value = ["state", "conversation_id", "scheduled_for_epoch_millis"],
            name = "idx_sched_state_conv_time",
        ),
        Index(value = ["provider_mms_id"], name = "idx_sched_provider_mms_id"),
        Index(value = ["scheduled_for_epoch_millis"], name = "idx_sched_time"),
    ],
)
data class ScheduledMessageEntity(
    @PrimaryKey
    @ColumnInfo(name = "schedule_uuid")
    val scheduleUuid: String,
    @ColumnInfo(name = "conversation_id")
    val conversationId: Long,
    @ColumnInfo(name = "recipient_address")
    val recipientAddress: String,
    @ColumnInfo(name = "recipient_display_name")
    val recipientDisplayName: String,
    @ColumnInfo(name = "body_text")
    val bodyText: String,
    @ColumnInfo(name = "sub_id")
    val subId: Int? = null,
    @ColumnInfo(name = "sim_label")
    val simLabel: String? = null,
    @ColumnInfo(name = "scheduled_for_epoch_millis")
    val scheduledForEpochMillis: Long,
    @ColumnInfo(name = "exact_alarm_granted")
    val exactAlarmGranted: Boolean,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "attempt_count")
    val attemptCount: Int,
    @ColumnInfo(name = "provider_message_uri")
    val providerMessageUri: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "recurrence_rule")
    val recurrenceRule: String? = null,
    @ColumnInfo(name = "recurrence_end_epoch_millis")
    val recurrenceEndEpochMillis: Long? = null,
    @ColumnInfo(name = "recurrence_max_occurrences")
    val recurrenceMaxOccurrences: Int? = null,
    @ColumnInfo(name = "recurrence_completed_count")
    val recurrenceCompletedCount: Int? = null,
    @ColumnInfo(name = "is_mms", defaultValue = "0")
    val isMms: Boolean = false,
    @ColumnInfo(name = "mms_subject")
    val mmsSubject: String? = null,
    @ColumnInfo(name = "group_recipients_json")
    val groupRecipientsJson: String? = null,
    @ColumnInfo(name = "attachment_count", defaultValue = "0")
    val attachmentCount: Int = 0,
    @ColumnInfo(name = "mms_transfer_id")
    val mmsTransferId: String? = null,
    @ColumnInfo(name = "provider_mms_id")
    val providerMmsId: Long? = null,
    @ColumnInfo(name = "ask_before_sending", defaultValue = "0")
    val askBeforeSending: Boolean = false,
) {
    fun resolvedRecipients(): List<String> {
        val parsed = ScheduledMessageRecipientsCodec.decode(groupRecipientsJson)
        if (parsed.isNotEmpty()) return parsed
        return recipientAddress
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let(::listOf)
            .orEmpty()
    }
}

/**
 * Pure-Kotlin JSON string array codec for ordered scheduled Group MMS recipient addresses.
 */
object ScheduledMessageRecipientsCodec {
    fun encode(recipients: List<String>): String? {
        val cleaned = recipients.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return null
        return buildString {
            append('[')
            cleaned.forEachIndexed { index, value ->
                if (index > 0) append(',')
                append('"')
                for (ch in value) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> append("\\r")
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
                append('"')
            }
            append(']')
        }
    }

    @Suppress("NestedBlockDepth", "CyclomaticComplexMethod")
    fun decode(rawJson: String?): List<String> {
        val input = rawJson?.trim().orEmpty()
        if (input.length < 2 || !input.startsWith('[') || !input.endsWith(']')) {
            return emptyList()
        }
        val result = ArrayList<String>()
        var i = 1
        val end = input.length - 1
        while (i < end) {
            while (i < end && (input[i].isWhitespace() || input[i] == ',')) i++
            if (i >= end || input[i] != '"') break
            i++
            val sb = StringBuilder()
            var escaped = false
            while (i < end) {
                val ch = input[i++]
                if (escaped) {
                    when (ch) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> sb.append(ch)
                    }
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    break
                } else {
                    sb.append(ch)
                }
            }
            val item = sb.toString().trim()
            if (item.isNotEmpty()) {
                result += item
            }
        }
        return result
    }
}

/**
 * Normalized recipient lookup rows for [ScheduledMessageEntity] (`docs/DATABASE_SCHEMA.md`).
 *
 * Stores one row per distinct normalized recipient address across `recipient_address` and decoded
 * `group_recipients_json` using [SenderAddressNormalizer.DEFAULT] so SQLite `NOT EXISTS` vault
 * isolation queries match formatted phone variants and Group MMS members via indexed lookups.
 */
@Entity(
    tableName = "scheduled_message_recipients",
    primaryKeys = ["schedule_uuid", "normalized_address_key"],
    foreignKeys = [
        ForeignKey(
            entity = ScheduledMessageEntity::class,
            parentColumns = ["schedule_uuid"],
            childColumns = ["schedule_uuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["normalized_address_key", "schedule_uuid"],
            name = "idx_sched_recip_addr_uuid",
        ),
    ],
)
data class ScheduledMessageRecipientEntity(
    @ColumnInfo(name = "schedule_uuid")
    val scheduleUuid: String,
    @ColumnInfo(name = "normalized_address_key")
    val normalizedAddressKey: String,
)

/**
 * Metadata for an encrypted staged MMS attachment belonging to a scheduled message.
 * Binary payloads reside in app-private files storage encrypted via `TinkStreamingAttachmentCrypto`.
 */
@Entity(
    tableName = "scheduled_message_attachments",
    foreignKeys = [
        ForeignKey(
            entity = ScheduledMessageEntity::class,
            parentColumns = ["schedule_uuid"],
            childColumns = ["schedule_uuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["schedule_uuid"], name = "idx_sched_att_uuid"),
    ],
)
data class ScheduledMessageAttachmentEntity(
    @PrimaryKey
    @ColumnInfo(name = "attachment_uuid")
    val attachmentUuid: String,
    @ColumnInfo(name = "schedule_uuid")
    val scheduleUuid: String,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "content_type")
    val contentType: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "relative_file_path")
    val relativeFilePath: String,
    @ColumnInfo(name = "plaintext_sha256")
    val plaintextSha256: String,
    @ColumnInfo(name = "ciphertext_sha256")
    val ciphertextSha256: String,
    @ColumnInfo(name = "plaintext_byte_size")
    val plaintextByteSize: Long,
    @ColumnInfo(name = "associated_data")
    val associatedData: String,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
)

/**
 * Per-segment scheduled SMS radio ledger (`docs/DATABASE_SCHEMA.md`).
 *
 * Tracks every multipart segment across `QUEUED`, `DISPATCHED_TO_RADIO`, `SENT`, and `FAILED`
 * using deterministic [requestCode]s per `(schedule_uuid, part_index)` and character slice offsets
 * into [ScheduledMessageEntity.bodyText] so SMS body text is not duplicated across tables.
 */
@Entity(
    tableName = "scheduled_message_parts",
    primaryKeys = ["schedule_uuid", "part_index"],
    foreignKeys = [
        ForeignKey(
            entity = ScheduledMessageEntity::class,
            parentColumns = ["schedule_uuid"],
            childColumns = ["schedule_uuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["schedule_uuid"], name = "idx_sched_parts_uuid"),
        Index(value = ["state"], name = "idx_sched_parts_state"),
        Index(value = ["request_code"], name = "idx_sched_parts_req_code"),
    ],
)
data class ScheduledMessagePartEntity(
    @ColumnInfo(name = "schedule_uuid")
    val scheduleUuid: String,
    @ColumnInfo(name = "part_index")
    val partIndex: Int,
    @ColumnInfo(name = "total_parts")
    val totalParts: Int,
    @ColumnInfo(name = "char_start_offset")
    val charStartOffset: Int,
    @ColumnInfo(name = "char_end_offset")
    val charEndOffset: Int,
    @ColumnInfo(name = "state")
    val state: String,
    @ColumnInfo(name = "request_code")
    val requestCode: Int,
    @ColumnInfo(name = "attempt_count")
    val attemptCount: Int,
    @ColumnInfo(name = "dispatched_at_epoch_millis")
    val dispatchedAtEpochMillis: Long? = null,
    @ColumnInfo(name = "completed_at_epoch_millis")
    val completedAtEpochMillis: Long? = null,
    @ColumnInfo(name = "radio_result_code")
    val radioResultCode: Int? = null,
    @ColumnInfo(name = "failure_reason")
    val failureReason: String? = null,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

data class ScheduledMessageWithParts(
    @Embedded
    val message: ScheduledMessageEntity,
    @Relation(
        parentColumn = "schedule_uuid",
        entityColumn = "schedule_uuid",
    )
    val parts: List<ScheduledMessagePartEntity>,
    @Relation(
        parentColumn = "schedule_uuid",
        entityColumn = "schedule_uuid",
    )
    val attachments: List<ScheduledMessageAttachmentEntity> = emptyList(),
) {
    val orderedParts: List<ScheduledMessagePartEntity>
        get() = parts.sortedBy { it.partIndex }

    val orderedAttachments: List<ScheduledMessageAttachmentEntity>
        get() = attachments.sortedBy { it.sortOrder }

    fun slicePartText(part: ScheduledMessagePartEntity): String {
        val start = part.charStartOffset.coerceIn(0, message.bodyText.length)
        val end = part.charEndOffset.coerceIn(start, message.bodyText.length)
        return message.bodyText.substring(start, end)
    }
}

@Dao
@Suppress("TooManyFunctions", "LargeClass")
interface ReminderScheduleDao {
    @Upsert
    suspend fun upsertReminder(reminder: ReminderEntity)

    @Upsert
    suspend fun upsertReminders(reminders: List<ReminderEntity>)

    @Upsert
    suspend fun upsertSchedule(schedule: ReminderScheduleEntity)

    @Upsert
    suspend fun upsertSchedules(schedules: List<ReminderScheduleEntity>)

    @Transaction
    suspend fun upsertReminderWithSchedule(
        reminder: ReminderEntity,
        schedule: ReminderScheduleEntity,
    ) {
        upsertReminder(reminder)
        upsertSchedule(schedule)
    }

    @Transaction
    suspend fun upsertRemindersWithSchedulesBatch(
        reminders: List<ReminderEntity>,
        schedules: List<ReminderScheduleEntity>,
    ) {
        if (reminders.isNotEmpty()) {
            upsertReminders(reminders)
        }
        if (schedules.isNotEmpty()) {
            upsertSchedules(schedules)
        }
    }

    @Transaction
    suspend fun upsertRemindersWithSchedulesAndPaymentsBatch(
        reminders: List<ReminderEntity>,
        schedules: List<ReminderScheduleEntity>,
        payments: List<ReminderPaymentEntity>,
    ) {
        if (reminders.isNotEmpty()) {
            upsertReminders(reminders)
        }
        if (schedules.isNotEmpty()) {
            upsertSchedules(schedules)
        }
        if (payments.isNotEmpty()) {
            insertReminderPaymentsIgnoreConflict(payments)
        }
    }

    @Query("SELECT * FROM reminder_schedules WHERE reminder_id IN (:reminderIds)")
    suspend fun getSchedulesByReminderIds(reminderIds: List<String>): List<ReminderScheduleEntity>

    @Query("SELECT COUNT(*) FROM reminders")
    suspend fun countAll(): Int

    @Query("SELECT COALESCE(MAX(updated_at_epoch_millis), 0) FROM reminders")
    suspend fun getMaxUpdatedAt(): Long

    @Query("DELETE FROM reminder_schedules WHERE schedule_id IN (:scheduleIds)")
    suspend fun deleteSchedulesByIds(scheduleIds: List<String>)

    @Transaction
    suspend fun upsertRemindersAndReplaceStaleSchedulesBatch(
        reminders: List<ReminderEntity>,
        schedules: List<ReminderScheduleEntity>,
        staleScheduleIds: List<String>,
    ) {
        for (chunk in staleScheduleIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            deleteSchedulesByIds(chunk)
        }
        if (reminders.isNotEmpty()) {
            upsertReminders(reminders)
        }
        if (schedules.isNotEmpty()) {
            upsertSchedules(schedules)
        }
    }

    @Query("DELETE FROM reminder_schedules WHERE reminder_id = :reminderId")
    suspend fun deleteSchedulesForReminder(reminderId: String)

    @Query(
        """
        UPDATE reminders
        SET title = :title,
            reminder_type = :reminderType,
            event_epoch_millis = :eventEpochMillis,
            delivery_stage = CASE
                WHEN :reminderType != 'DELIVERY' THEN NULL
                WHEN delivery_stage IS NULL THEN 'SCHEDULED'
                ELSE delivery_stage
            END,
            updated_at_epoch_millis = :updatedAtEpochMillis,
            user_modified_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id = :reminderId
        """,
    )
    suspend fun updateReminderDetails(
        reminderId: String,
        title: String,
        reminderType: String,
        eventEpochMillis: Long,
        updatedAtEpochMillis: Long,
    )

    @Transaction
    @Query(
        """
        SELECT r.* FROM reminders r
        WHERE $REMINDER_NOT_SUPPRESSED_SQL
        ORDER BY r.event_epoch_millis ASC
        """,
    )
    fun observeAllRemindersWithSchedules(): Flow<List<ReminderWithSchedules>>

    @Transaction
    @Query(
        """
        SELECT r.* FROM reminders r
        WHERE r.status = 'SUGGESTED'
          AND $REMINDER_NOT_SUPPRESSED_SQL
        UNION ALL
        SELECT r.* FROM reminders r
        WHERE r.status = 'ACTIVE'
          AND $REMINDER_NOT_SUPPRESSED_SQL
        UNION ALL
        SELECT r.* FROM reminders r
        WHERE r.status = 'COMPLETED'
          AND $REMINDER_NOT_SUPPRESSED_SQL
        ORDER BY event_epoch_millis ASC
        """,
    )
    fun observeNonDismissedRemindersWithSchedules(): Flow<List<ReminderWithSchedules>>

    @Query(
        """
        SELECT
            r.reminder_id,
            r.title,
            r.provider_name,
            r.event_epoch_millis,
            r.amount_paise,
            COALESCE(
                (
                    SELECT SUM(CASE WHEN p.amount_paise > 0 THEN p.amount_paise ELSE 0 END)
                    FROM reminder_payments p
                    WHERE p.reminder_id = r.reminder_id
                      AND p.cycle_event_epoch_millis = r.event_epoch_millis
                ),
                0
            ) AS paid_amount_paise,
            r.source_thread_id,
            r.normalized_sender_key,
            r.conversation_sender
        FROM reminders r
        WHERE r.status = 'ACTIVE'
          AND r.reminder_type = 'BILL'
          AND $REMINDER_NOT_SUPPRESSED_SQL
        ORDER BY r.event_epoch_millis ASC
        """,
    )
    fun observeActiveBillSummaries(): Flow<List<ActiveBillReminderSummary>>

    @Transaction
    @Query(
        """
        SELECT r.* FROM reminders r
        WHERE r.reminder_id = :reminderId
          AND $REMINDER_NOT_SUPPRESSED_SQL
        LIMIT 1
        """,
    )
    suspend fun getReminderWithSchedules(reminderId: String): ReminderWithSchedules?

    @Transaction
    @Query(
        """
        SELECT r.* FROM reminders r
        WHERE r.reminder_id IN (:reminderIds)
          AND $REMINDER_NOT_SUPPRESSED_SQL
        """,
    )
    suspend fun getRemindersWithSchedulesByIdsChunk(reminderIds: List<String>): List<ReminderWithSchedules>

    @Transaction
    suspend fun getRemindersWithSchedulesByIds(reminderIds: List<String>): List<ReminderWithSchedules> {
        val distinctIds = reminderIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= REMINDER_SQLITE_IN_CHUNK_SIZE) {
            return getRemindersWithSchedulesByIdsChunk(distinctIds)
        }
        return distinctIds.chunked(REMINDER_SQLITE_IN_CHUNK_SIZE).flatMap { chunk ->
            getRemindersWithSchedulesByIdsChunk(chunk)
        }
    }

    @Query(
        """
        SELECT r.* FROM reminders r
        WHERE r.reminder_id IN (:reminderIds)
          AND $REMINDER_NOT_SUPPRESSED_SQL
        """,
    )
    suspend fun getRemindersByIds(reminderIds: List<String>): List<ReminderEntity>

    @Transaction
    @Query("SELECT * FROM reminders WHERE source_message_id IN (:sourceMessageIds)")
    suspend fun getRemindersWithSchedulesBySourceMessageIdsChunk(sourceMessageIds: List<Long>): List<ReminderWithSchedules>

    @Transaction
    suspend fun getRemindersWithSchedulesBySourceMessageIds(sourceMessageIds: List<Long>): List<ReminderWithSchedules> {
        if (sourceMessageIds.isEmpty()) return emptyList()
        val distinctIds = sourceMessageIds.distinct()
        if (distinctIds.size <= REMINDER_SQLITE_IN_CHUNK_SIZE) {
            return getRemindersWithSchedulesBySourceMessageIdsChunk(distinctIds)
        }
        return distinctIds.chunked(REMINDER_SQLITE_IN_CHUNK_SIZE).flatMap { chunk ->
            getRemindersWithSchedulesBySourceMessageIdsChunk(chunk)
        }
    }

    @Query("DELETE FROM reminders WHERE source_message_id IN (:sourceMessageIds)")
    suspend fun deleteRemindersBySourceMessageIdsChunk(sourceMessageIds: List<Long>): Int

    @Transaction
    suspend fun deleteRemindersBySourceMessageIds(sourceMessageIds: List<Long>): Int {
        if (sourceMessageIds.isEmpty()) return 0
        val distinctIds = sourceMessageIds.distinct()
        if (distinctIds.size <= REMINDER_SQLITE_IN_CHUNK_SIZE) {
            return deleteRemindersBySourceMessageIdsChunk(distinctIds)
        }
        var totalDeleted = 0
        for (chunk in distinctIds.chunked(REMINDER_SQLITE_IN_CHUNK_SIZE)) {
            totalDeleted += deleteRemindersBySourceMessageIdsChunk(chunk)
        }
        return totalDeleted
    }

    @Query(
        """
        SELECT DISTINCT suppressed_provider_id FROM suppression_tombstone
        WHERE protocol = 'SMS'
          AND ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
          AND suppressed_provider_id IN (:sourceMessageIds)
        UNION
        SELECT DISTINCT provider_message_id FROM message_meta
        WHERE protocol = 'SMS'
          AND storage_state != 'PROVIDER_BACKED'
          AND provider_message_id IN (:sourceMessageIds)
        UNION
        SELECT DISTINCT CASE
            WHEN ca.messageId LIKE 'sms:%' THEN CAST(SUBSTR(ca.messageId, 5) AS INTEGER)
            ELSE CAST(ca.messageId AS INTEGER)
        END
        FROM classification_audit_records ca
        WHERE ca.messageId IN (:auditMessageIds)
          AND +ca.category = 'SPAM'
        """,
    )
    suspend fun getSuppressedSourceMessageIdsChunk(
        sourceMessageIds: List<Long>,
        auditMessageIds: List<String>,
    ): List<Long>

    suspend fun getSuppressedSourceMessageIds(sourceMessageIds: List<Long>): List<Long> {
        if (sourceMessageIds.isEmpty()) return emptyList()
        val distinctIds = sourceMessageIds.distinct()
        if (distinctIds.size <= REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE) {
            return getSuppressedSourceMessageIdsChunk(
                sourceMessageIds = distinctIds,
                auditMessageIds = buildSpamAuditMessageIds(distinctIds),
            )
        }
        val suppressed = LinkedHashSet<Long>()
        for (chunk in distinctIds.chunked(REMINDER_SUPPRESSION_QUERY_CHUNK_SIZE)) {
            suppressed.addAll(
                getSuppressedSourceMessageIdsChunk(
                    sourceMessageIds = chunk,
                    auditMessageIds = buildSpamAuditMessageIds(chunk),
                ),
            )
        }
        return suppressed.toList()
    }

    @Query("SELECT DISTINCT source_message_id FROM reminders WHERE source_message_id IS NOT NULL AND source_message_id > 0")
    suspend fun getDistinctReminderSourceMessageIds(): List<Long>

    @Transaction
    @Query("SELECT * FROM reminders WHERE source_thread_id IN (:sourceThreadIds)")
    suspend fun getRemindersWithSchedulesBySourceThreadIdsChunk(sourceThreadIds: List<Long>): List<ReminderWithSchedules>

    @Transaction
    suspend fun getRemindersWithSchedulesBySourceThreadIds(sourceThreadIds: List<Long>): List<ReminderWithSchedules> {
        if (sourceThreadIds.isEmpty()) return emptyList()
        val distinctIds = sourceThreadIds.distinct()
        if (distinctIds.size <= REMINDER_SQLITE_IN_CHUNK_SIZE) {
            return getRemindersWithSchedulesBySourceThreadIdsChunk(distinctIds)
        }
        return distinctIds.chunked(REMINDER_SQLITE_IN_CHUNK_SIZE).flatMap { chunk ->
            getRemindersWithSchedulesBySourceThreadIdsChunk(chunk)
        }
    }

    @Query("DELETE FROM reminders WHERE source_thread_id IN (:sourceThreadIds)")
    suspend fun deleteRemindersBySourceThreadIdsChunk(sourceThreadIds: List<Long>): Int

    @Transaction
    suspend fun deleteRemindersBySourceThreadIds(sourceThreadIds: List<Long>): Int {
        if (sourceThreadIds.isEmpty()) return 0
        val distinctIds = sourceThreadIds.distinct()
        if (distinctIds.size <= REMINDER_SQLITE_IN_CHUNK_SIZE) {
            return deleteRemindersBySourceThreadIdsChunk(distinctIds)
        }
        var totalDeleted = 0
        for (chunk in distinctIds.chunked(REMINDER_SQLITE_IN_CHUNK_SIZE)) {
            totalDeleted += deleteRemindersBySourceThreadIdsChunk(chunk)
        }
        return totalDeleted
    }

    @Transaction
    @Query("SELECT * FROM reminders WHERE normalized_sender_key IN (:normalizedSenderKeys)")
    suspend fun getRemindersWithSchedulesByNormalizedSenderKeysChunk(normalizedSenderKeys: List<String>): List<ReminderWithSchedules>

    @Transaction
    suspend fun getRemindersWithSchedulesByNormalizedSenderKeys(normalizedSenderKeys: List<String>): List<ReminderWithSchedules> {
        if (normalizedSenderKeys.isEmpty()) return emptyList()
        val distinctKeys = normalizedSenderKeys.distinct()
        if (distinctKeys.size <= REMINDER_SQLITE_IN_CHUNK_SIZE) {
            return getRemindersWithSchedulesByNormalizedSenderKeysChunk(distinctKeys)
        }
        return distinctKeys.chunked(REMINDER_SQLITE_IN_CHUNK_SIZE).flatMap { chunk ->
            getRemindersWithSchedulesByNormalizedSenderKeysChunk(chunk)
        }
    }

    @Query("DELETE FROM reminders WHERE normalized_sender_key IN (:normalizedSenderKeys)")
    suspend fun deleteRemindersByNormalizedSenderKeysChunk(normalizedSenderKeys: List<String>): Int

    @Transaction
    suspend fun deleteRemindersByNormalizedSenderKeys(normalizedSenderKeys: List<String>): Int {
        if (normalizedSenderKeys.isEmpty()) return 0
        val distinctKeys = normalizedSenderKeys.distinct()
        if (distinctKeys.size <= REMINDER_SQLITE_IN_CHUNK_SIZE) {
            return deleteRemindersByNormalizedSenderKeysChunk(distinctKeys)
        }
        var totalDeleted = 0
        for (chunk in distinctKeys.chunked(REMINDER_SQLITE_IN_CHUNK_SIZE)) {
            totalDeleted += deleteRemindersByNormalizedSenderKeysChunk(chunk)
        }
        return totalDeleted
    }

    @Query("SELECT DISTINCT normalized_sender_key FROM reminders WHERE normalized_sender_key IS NOT NULL AND normalized_sender_key != ''")
    suspend fun getDistinctReminderNormalizedSenderKeys(): List<String>

    @Query(
        """
        SELECT EXISTS (
            SELECT 1 FROM vaulted_thread_rule vtr
            WHERE (:sourceThreadId IS NOT NULL AND vtr.thread_id = :sourceThreadId)
               OR (:normalizedSenderKey IS NOT NULL AND vtr.normalized_address_key = :normalizedSenderKey)
        )
        OR EXISTS (
            SELECT 1 FROM block_rules br
            WHERE :normalizedSenderKey IS NOT NULL
              AND br.is_enabled = 1
              AND br.rule_type IN ('SENDER', 'HEADER')
              AND br.normalized_pattern = :normalizedSenderKey
        )
        """,
    )
    suspend fun isThreadOrSenderSuppressed(
        sourceThreadId: Long?,
        normalizedSenderKey: String?,
    ): Boolean

    @Query("SELECT * FROM reminder_schedules WHERE schedule_id = :scheduleId LIMIT 1")
    suspend fun getScheduleById(scheduleId: String): ReminderScheduleEntity?

    @Query(
        """
        SELECT rs.*, r.reminder_type AS reminder_type
        FROM reminder_schedules rs
        INNER JOIN reminders r ON r.reminder_id = rs.reminder_id
        WHERE r.status = 'ACTIVE'
          AND rs.fired_at_epoch_millis IS NULL
          AND $REMINDER_NOT_SUPPRESSED_SQL
        """,
    )
    suspend fun getPendingActiveSchedulesWithReminderTypeUnsorted(): List<PendingActiveReminderSchedule>

    suspend fun getPendingActiveSchedulesWithReminderType(): List<PendingActiveReminderSchedule> =
        getPendingActiveSchedulesWithReminderTypeUnsorted().sortedBy { item ->
            item.schedule.snoozedUntilMillis ?: item.schedule.triggerEpochMillis
        }

    @Query(
        """
        UPDATE reminder_schedules
        SET exact_alarm_granted = :exactAlarmGranted,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE fired_at_epoch_millis IS NULL
          AND exact_alarm_granted != :exactAlarmGranted
        """,
    )
    suspend fun updatePendingExactAlarmFlag(
        exactAlarmGranted: Boolean,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE reminder_schedules
        SET fired_at_epoch_millis = :firedAtEpochMillis,
            fired_in_direct_boot = :firedInDirectBoot,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE schedule_id = :scheduleId
        """,
    )
    suspend fun markScheduleFired(
        scheduleId: String,
        firedAtEpochMillis: Long,
        firedInDirectBoot: Boolean,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE reminders
        SET status = :status,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id = :reminderId
        """,
    )
    suspend fun updateReminderStatus(
        reminderId: String,
        status: String,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE reminders
        SET status = :status,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id IN (:reminderIds)
        """,
    )
    suspend fun updateReminderStatusByIdsChunk(
        reminderIds: List<String>,
        status: String,
        updatedAtEpochMillis: Long,
    ): Int

    @Transaction
    suspend fun updateReminderStatusByIds(
        reminderIds: List<String>,
        status: String,
        updatedAtEpochMillis: Long,
    ): Int {
        val distinctIds = reminderIds.distinct()
        if (distinctIds.isEmpty()) return 0
        if (distinctIds.size <= SQLITE_BIND_CHUNK_SIZE) {
            return updateReminderStatusByIdsChunk(
                reminderIds = distinctIds,
                status = status,
                updatedAtEpochMillis = updatedAtEpochMillis,
            )
        }
        var updated = 0
        for (chunk in distinctIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            updated +=
                updateReminderStatusByIdsChunk(
                    reminderIds = chunk,
                    status = status,
                    updatedAtEpochMillis = updatedAtEpochMillis,
                )
        }
        return updated
    }

    @Transaction
    @Query(
        """
        SELECT r.* FROM reminders r
        WHERE r.status = 'ACTIVE'
          AND r.reminder_type = 'BILL'
          AND r.amount_paise IS NOT NULL
          AND r.amount_paise > 0
          AND $REMINDER_NOT_SUPPRESSED_SQL
        UNION ALL
        SELECT r.* FROM reminders r
        WHERE r.status = 'SUGGESTED'
          AND r.reminder_type = 'BILL'
          AND r.amount_paise IS NOT NULL
          AND r.amount_paise > 0
          AND $REMINDER_NOT_SUPPRESSED_SQL
        ORDER BY event_epoch_millis ASC
        """,
    )
    suspend fun getOpenBillRemindersWithSchedules(): List<ReminderWithSchedules>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReminderPaymentIgnoreConflict(payment: ReminderPaymentEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReminderPaymentsIgnoreConflict(payments: List<ReminderPaymentEntity>): List<Long>

    @Query("SELECT * FROM reminder_payments WHERE reminder_id IN (:reminderIds)")
    suspend fun getPaymentsByReminderIdsChunk(reminderIds: List<String>): List<ReminderPaymentEntity>

    @Query(
        """
        UPDATE reminders
        SET updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id IN (:reminderIds)
        """,
    )
    suspend fun touchReminderUpdatedAtByIdsChunk(
        reminderIds: List<String>,
        updatedAtEpochMillis: Long,
    )

    @Transaction
    suspend fun recordAutoReconciledPaymentsBatch(
        eligibleRemindersById: Map<String, ReminderEntity>,
        candidatePayments: List<ReminderPaymentEntity>,
        updatedAtEpochMillis: Long,
    ): AutoReconciledPaymentsBatchResult {
        if (candidatePayments.isEmpty()) {
            return AutoReconciledPaymentsBatchResult(emptyList(), emptyList())
        }
        val distinctReminderIds = candidatePayments.map { it.reminderId }.distinct()
        val existingPayments =
            if (distinctReminderIds.size <= SQLITE_BIND_CHUNK_SIZE) {
                getPaymentsByReminderIdsChunk(distinctReminderIds)
            } else {
                distinctReminderIds.chunked(SQLITE_BIND_CHUNK_SIZE).flatMap { chunk ->
                    getPaymentsByReminderIdsChunk(chunk)
                }
            }
        val insertedRowIds = insertReminderPaymentsIgnoreConflict(candidatePayments)
        val partiallyPaidIds =
            computePartiallyPaidReminderIds(
                eligibleRemindersById = eligibleRemindersById,
                existingPayments = existingPayments,
                candidatePayments = candidatePayments,
                insertedRowIds = insertedRowIds,
            )
        for (chunk in partiallyPaidIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            touchReminderUpdatedAtByIdsChunk(chunk, updatedAtEpochMillis)
        }
        return AutoReconciledPaymentsBatchResult(
            existingPayments = existingPayments,
            insertedRowIds = insertedRowIds,
        )
    }

    @Query(
        """
        SELECT * FROM reminder_payments
        WHERE reminder_id = :reminderId
        ORDER BY paid_at_epoch_millis DESC, created_at_epoch_millis DESC, payment_id ASC
        """,
    )
    suspend fun getPaymentsForReminder(reminderId: String): List<ReminderPaymentEntity>

    @Query("SELECT * FROM reminder_payments WHERE payment_id = :paymentId LIMIT 1")
    suspend fun getPaymentById(paymentId: String): ReminderPaymentEntity?

    @Query("DELETE FROM reminder_payments WHERE payment_id = :paymentId")
    suspend fun deletePaymentById(paymentId: String): Int

    @Query(
        """
        UPDATE reminder_payments
        SET cycle_event_epoch_millis = :newCycleEventEpochMillis
        WHERE reminder_id = :reminderId
          AND cycle_event_epoch_millis = :oldCycleEventEpochMillis
        """,
    )
    suspend fun updatePaymentCycleEventEpochMillis(
        reminderId: String,
        oldCycleEventEpochMillis: Long,
        newCycleEventEpochMillis: Long,
    )

    @Query(
        """
        UPDATE reminders
        SET updated_at_epoch_millis = :updatedAtEpochMillis,
            user_modified_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id = :reminderId
        """,
    )
    suspend fun markReminderUserModified(
        reminderId: String,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        SELECT r.* FROM reminders r
        WHERE r.status = 'ACTIVE'
          AND r.reminder_type = 'DELIVERY'
          AND $REMINDER_NOT_SUPPRESSED_SQL
        UNION ALL
        SELECT r.* FROM reminders r
        WHERE r.status = 'SUGGESTED'
          AND r.reminder_type = 'DELIVERY'
          AND $REMINDER_NOT_SUPPRESSED_SQL
        ORDER BY event_epoch_millis ASC
        """,
    )
    suspend fun getOpenDeliveryReminders(): List<ReminderEntity>

    @Query(
        """
        UPDATE reminders
        SET status = :status,
            matched_transaction_id = :matchedTransactionId,
            delivery_stage = CASE WHEN reminder_type = 'DELIVERY' THEN 'DELIVERED' ELSE delivery_stage END,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id = :reminderId
        """,
    )
    suspend fun markReminderCompletedWithTransaction(
        reminderId: String,
        status: String,
        matchedTransactionId: String?,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE reminders
        SET status = :status,
            matched_transaction_id = NULL,
            delivery_stage = CASE WHEN reminder_type = 'DELIVERY' THEN 'SCHEDULED' ELSE delivery_stage END,
            updated_at_epoch_millis = :updatedAtEpochMillis,
            user_modified_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id = :reminderId
        """,
    )
    suspend fun reopenReminderByUser(
        reminderId: String,
        status: String,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE reminders
        SET title = :title,
            status = :status,
            matched_transaction_id = NULL,
            delivery_stage = CASE WHEN reminder_type = 'DELIVERY' THEN 'SCHEDULED' ELSE delivery_stage END,
            updated_at_epoch_millis = :updatedAtEpochMillis,
            user_modified_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id = :reminderId
        """,
    )
    suspend fun reopenReminderByUserWithTitle(
        reminderId: String,
        title: String,
        status: String,
        updatedAtEpochMillis: Long,
    )

    @Transaction
    @Query("SELECT * FROM reminders WHERE status = 'COMPLETED'")
    suspend fun getCompletedRemindersWithSchedules(): List<ReminderWithSchedules>

    @Query(
        """
        DELETE FROM reminder_schedules
        WHERE reminder_id IN (
            SELECT reminder_id FROM reminders WHERE status = 'COMPLETED'
        )
        """,
    )
    suspend fun deleteSchedulesForCompletedReminders()

    @Query(
        """
        UPDATE reminders
        SET status = 'DISMISSED',
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE status = 'COMPLETED'
        """,
    )
    suspend fun markCompletedRemindersDismissed(updatedAtEpochMillis: Long): Int

    @Transaction
    suspend fun dismissCompletedReminders(updatedAtEpochMillis: Long): Int {
        deleteSchedulesForCompletedReminders()
        return markCompletedRemindersDismissed(updatedAtEpochMillis)
    }

    @Query(
        """
        DELETE FROM reminder_schedules
        WHERE reminder_id IN (
            SELECT reminder_id FROM reminders
            WHERE reminder_id IN (:reminderIds) AND status = 'COMPLETED'
        )
        """,
    )
    suspend fun deleteSchedulesForReminders(reminderIds: List<String>)

    @Query(
        """
        UPDATE reminders
        SET status = 'DISMISSED',
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE reminder_id IN (:reminderIds) AND status = 'COMPLETED'
        """,
    )
    suspend fun markRemindersDismissedByIds(
        reminderIds: List<String>,
        updatedAtEpochMillis: Long,
    ): Int

    @Transaction
    suspend fun dismissCompletedRemindersByIds(
        reminderIds: List<String>,
        updatedAtEpochMillis: Long,
    ): Int {
        if (reminderIds.isEmpty()) return 0
        var dismissedCount = 0
        for (chunk in reminderIds.distinct().chunked(SQLITE_BIND_CHUNK_SIZE)) {
            deleteSchedulesForReminders(chunk)
            dismissedCount += markRemindersDismissedByIds(chunk, updatedAtEpochMillis)
        }
        return dismissedCount
    }

    companion object {
        private const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}

private fun computePartiallyPaidReminderIds(
    eligibleRemindersById: Map<String, ReminderEntity>,
    existingPayments: List<ReminderPaymentEntity>,
    candidatePayments: List<ReminderPaymentEntity>,
    insertedRowIds: List<Long>,
): List<String> {
    val cumulativePaidByReminderId = sumCurrentCyclePaymentsByReminderId(eligibleRemindersById, existingPayments)
    val insertedReminderIds = LinkedHashSet<String>()
    for (index in candidatePayments.indices) {
        if ((insertedRowIds.getOrNull(index) ?: -1L) == -1L) continue
        val payment = candidatePayments[index]
        val reminder = eligibleRemindersById[payment.reminderId] ?: continue
        insertedReminderIds += payment.reminderId
        addIfCurrentCycle(cumulativePaidByReminderId, reminder, payment)
    }
    return insertedReminderIds.filter { reminderId ->
        val requiredTotalPaise = eligibleRemindersById[reminderId]?.amountPaise
        val cumulativePaidPaise = cumulativePaidByReminderId[reminderId] ?: 0L
        requiredTotalPaise != null && cumulativePaidPaise < requiredTotalPaise
    }
}

private fun sumCurrentCyclePaymentsByReminderId(
    eligibleRemindersById: Map<String, ReminderEntity>,
    payments: List<ReminderPaymentEntity>,
): MutableMap<String, Long> {
    val totals = HashMap<String, Long>(eligibleRemindersById.size)
    for (payment in payments) {
        val reminder = eligibleRemindersById[payment.reminderId] ?: continue
        addIfCurrentCycle(totals, reminder, payment)
    }
    return totals
}

private fun addIfCurrentCycle(
    totals: MutableMap<String, Long>,
    reminder: ReminderEntity,
    payment: ReminderPaymentEntity,
) {
    if (payment.cycleEventEpochMillis == reminder.eventEpochMillis) {
        totals[payment.reminderId] = (totals[payment.reminderId] ?: 0L) + payment.amountPaise.coerceAtLeast(0L)
    }
}

@Dao
@Suppress("TooManyFunctions")
interface ScheduledMessageLedgerDao : VaultedThreadLookupDao {
    @Upsert
    suspend fun upsertMessageRow(message: ScheduledMessageEntity)

    @Upsert
    suspend fun upsertRecipients(recipients: List<ScheduledMessageRecipientEntity>)

    @Query("DELETE FROM scheduled_message_recipients WHERE schedule_uuid = :scheduleUuid")
    suspend fun deleteRecipientsForMessage(scheduleUuid: String)

    @Query(
        """
        SELECT * FROM scheduled_message_recipients
        WHERE schedule_uuid = :scheduleUuid
        ORDER BY normalized_address_key ASC
        """,
    )
    suspend fun getRecipientsForMessage(scheduleUuid: String): List<ScheduledMessageRecipientEntity>

    @Transaction
    suspend fun upsertMessage(message: ScheduledMessageEntity) {
        upsertMessageRow(message)
        replaceRecipientsForMessage(message)
    }

    suspend fun replaceRecipientsForMessage(message: ScheduledMessageEntity) {
        deleteRecipientsForMessage(message.scheduleUuid)
        val recipients =
            ScheduledMessageVaultMatcher
                .extractNormalizedRecipientKeys(
                    recipientAddress = message.recipientAddress,
                    groupRecipientsJson = message.groupRecipientsJson,
                ).map { normalizedKey ->
                    ScheduledMessageRecipientEntity(
                        scheduleUuid = message.scheduleUuid,
                        normalizedAddressKey = normalizedKey,
                    )
                }
        if (recipients.isNotEmpty()) {
            upsertRecipients(recipients)
        }
    }

    @Upsert
    suspend fun upsertParts(parts: List<ScheduledMessagePartEntity>)

    @Upsert
    suspend fun upsertAttachments(attachments: List<ScheduledMessageAttachmentEntity>)

    @Query("DELETE FROM scheduled_message_parts WHERE schedule_uuid = :scheduleUuid")
    suspend fun deletePartsForMessage(scheduleUuid: String)

    @Query("DELETE FROM scheduled_message_attachments WHERE schedule_uuid = :scheduleUuid")
    suspend fun deleteAttachmentsForMessage(scheduleUuid: String)

    @Query("SELECT * FROM scheduled_message_attachments WHERE schedule_uuid = :scheduleUuid ORDER BY sort_order ASC")
    suspend fun getAttachmentsForMessage(scheduleUuid: String): List<ScheduledMessageAttachmentEntity>

    @Transaction
    suspend fun insertScheduledMessageWithParts(
        message: ScheduledMessageEntity,
        parts: List<ScheduledMessagePartEntity>,
    ) {
        upsertMessage(message)
        upsertParts(parts)
    }

    @Transaction
    suspend fun insertScheduledMessageWithPartsAndAttachments(
        message: ScheduledMessageEntity,
        parts: List<ScheduledMessagePartEntity>,
        attachments: List<ScheduledMessageAttachmentEntity>,
    ) {
        upsertMessage(message)
        upsertParts(parts)
        if (attachments.isNotEmpty()) {
            upsertAttachments(attachments)
        }
    }

    @Transaction
    suspend fun replaceScheduledMessageWithParts(
        message: ScheduledMessageEntity,
        parts: List<ScheduledMessagePartEntity>,
    ) {
        upsertMessage(message)
        deletePartsForMessage(message.scheduleUuid)
        upsertParts(parts)
    }

    @Transaction
    suspend fun replaceScheduledMessageWithPartsAndAttachments(
        message: ScheduledMessageEntity,
        parts: List<ScheduledMessagePartEntity>,
        attachments: List<ScheduledMessageAttachmentEntity>,
    ) {
        upsertMessage(message)
        deletePartsForMessage(message.scheduleUuid)
        upsertParts(parts)
        deleteAttachmentsForMessage(message.scheduleUuid)
        if (attachments.isNotEmpty()) {
            upsertAttachments(attachments)
        }
    }

    @Transaction
    @Query(
        """
        SELECT sm.* FROM scheduled_messages sm
        WHERE NOT EXISTS (
            SELECT 1 FROM vaulted_thread_rule vtr
            WHERE sm.conversation_id > 0
              AND vtr.thread_id = sm.conversation_id
        )
          AND NOT EXISTS (
            SELECT 1
            FROM scheduled_message_recipients smr
            INNER JOIN vaulted_thread_rule vtr
              ON vtr.normalized_address_key = smr.normalized_address_key
            WHERE smr.schedule_uuid = sm.schedule_uuid
              AND vtr.normalized_address_key != ''
          )
        ORDER BY sm.scheduled_for_epoch_millis ASC
        """,
    )
    fun observeAllWithParts(): Flow<List<ScheduledMessageWithParts>>

    @Transaction
    @Query(
        """
        SELECT * FROM scheduled_messages
        WHERE state IN (:states)
          AND NOT EXISTS (
            SELECT 1 FROM vaulted_thread_rule vtr
            WHERE scheduled_messages.conversation_id > 0
              AND vtr.thread_id = scheduled_messages.conversation_id
          )
          AND NOT EXISTS (
            SELECT 1
            FROM scheduled_message_recipients smr
            INNER JOIN vaulted_thread_rule vtr
              ON vtr.normalized_address_key = smr.normalized_address_key
            WHERE smr.schedule_uuid = scheduled_messages.schedule_uuid
              AND vtr.normalized_address_key != ''
          )
        ORDER BY scheduled_for_epoch_millis ASC
        """,
    )
    fun observeWithPartsByStates(states: List<String>): Flow<List<ScheduledMessageWithParts>>

    @Query(
        """
        SELECT sm.* FROM (
            SELECT * FROM scheduled_messages
            WHERE state = :state
              AND conversation_id = :conversationId
            UNION ALL
            SELECT sm_unattached.*
            FROM scheduled_message_recipients smr_match
            CROSS JOIN scheduled_messages sm_unattached
              ON sm_unattached.schedule_uuid = smr_match.schedule_uuid
            WHERE :normalizedRecipientAddress != ''
              AND smr_match.normalized_address_key = :normalizedRecipientAddress
              AND sm_unattached.state = :state
              AND sm_unattached.conversation_id <= 0
              AND sm_unattached.conversation_id != :conversationId
        ) sm
        WHERE NOT EXISTS (
            SELECT 1 FROM vaulted_thread_rule vtr
            WHERE sm.conversation_id > 0
              AND vtr.thread_id = sm.conversation_id
        )
          AND NOT EXISTS (
            SELECT 1
            FROM scheduled_message_recipients smr
            INNER JOIN vaulted_thread_rule vtr
              ON vtr.normalized_address_key = smr.normalized_address_key
            WHERE smr.schedule_uuid = sm.schedule_uuid
              AND vtr.normalized_address_key != ''
          )
        ORDER BY sm.scheduled_for_epoch_millis ASC
        """,
    )
    fun observeScheduledMessagesForConversation(
        state: String,
        conversationId: Long,
        normalizedRecipientAddress: String,
    ): Flow<List<ScheduledMessageEntity>>

    @Query(
        """
        SELECT sm.*
        FROM scheduled_message_recipients smr_match
        CROSS JOIN scheduled_messages sm
          ON sm.schedule_uuid = smr_match.schedule_uuid
        WHERE sm.state = :state
          AND :normalizedRecipientAddress != ''
          AND smr_match.normalized_address_key = :normalizedRecipientAddress
          AND NOT EXISTS (
            SELECT 1 FROM vaulted_thread_rule vtr
            WHERE sm.conversation_id > 0
              AND vtr.thread_id = sm.conversation_id
          )
          AND NOT EXISTS (
            SELECT 1
            FROM scheduled_message_recipients smr
            INNER JOIN vaulted_thread_rule vtr
              ON vtr.normalized_address_key = smr.normalized_address_key
            WHERE smr.schedule_uuid = sm.schedule_uuid
              AND vtr.normalized_address_key != ''
          )
        ORDER BY sm.scheduled_for_epoch_millis ASC
        """,
    )
    fun observeScheduledMessagesForRecipient(
        state: String,
        normalizedRecipientAddress: String,
    ): Flow<List<ScheduledMessageEntity>>

    @Query(
        """
        SELECT sm.* FROM scheduled_messages sm
        WHERE sm.state = :state
          AND NOT EXISTS (
            SELECT 1 FROM vaulted_thread_rule vtr
            WHERE sm.conversation_id > 0
              AND vtr.thread_id = sm.conversation_id
          )
          AND NOT EXISTS (
            SELECT 1
            FROM scheduled_message_recipients smr
            INNER JOIN vaulted_thread_rule vtr
              ON vtr.normalized_address_key = smr.normalized_address_key
            WHERE smr.schedule_uuid = sm.schedule_uuid
              AND vtr.normalized_address_key != ''
          )
        ORDER BY sm.scheduled_for_epoch_millis ASC
        """,
    )
    fun observeScheduledMessagesByState(state: String): Flow<List<ScheduledMessageEntity>>

    @Transaction
    @Query("SELECT * FROM scheduled_messages ORDER BY scheduled_for_epoch_millis ASC")
    suspend fun getAllWithParts(): List<ScheduledMessageWithParts>

    @Query(
        """
        SELECT schedule_uuid
        FROM scheduled_messages
        WHERE state IN (:nonSentStates)
          AND conversation_id IN (:threadIds)
        """,
    )
    suspend fun getNonSentScheduleUuidsByThreadIdsChunk(
        nonSentStates: List<String>,
        threadIds: List<Long>,
    ): List<String>

    @Query(
        """
        SELECT sm.schedule_uuid
        FROM scheduled_message_recipients smr
        INNER JOIN scheduled_messages sm
          ON sm.schedule_uuid = smr.schedule_uuid
        WHERE smr.normalized_address_key IN (:normalizedAddresses)
          AND sm.state != 'SENT'
        """,
    )
    suspend fun getNonSentScheduleUuidsByNormalizedAddressesChunk(normalizedAddresses: List<String>): List<String>

    suspend fun getNonSentScheduleUuidsForVaultedTargets(
        threadIds: Collection<Long>,
        normalizedAddresses: Collection<String>,
        nonSentStates: List<String> =
            ScheduledMessageState.entries
                .filter { it != ScheduledMessageState.SENT }
                .map { it.name },
    ): List<String> {
        val validThreadIds =
            threadIds
                .asSequence()
                .filter { it > 0L }
                .distinct()
                .toList()
        val validAddresses =
            normalizedAddresses
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        val distinctNonSentStates = nonSentStates.distinct()
        if (validThreadIds.isEmpty() && validAddresses.isEmpty()) return emptyList()

        val matchedUuids = LinkedHashSet<String>()
        if (validThreadIds.isNotEmpty() && distinctNonSentStates.isNotEmpty()) {
            for (chunk in validThreadIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
                matchedUuids +=
                    getNonSentScheduleUuidsByThreadIdsChunk(
                        nonSentStates = distinctNonSentStates,
                        threadIds = chunk,
                    )
            }
        }
        if (validAddresses.isNotEmpty()) {
            for (chunk in validAddresses.chunked(SQLITE_BIND_CHUNK_SIZE)) {
                matchedUuids += getNonSentScheduleUuidsByNormalizedAddressesChunk(chunk)
            }
        }
        return matchedUuids.toList()
    }

    @Transaction
    @Query("SELECT * FROM scheduled_messages WHERE state = 'SENDING' ORDER BY scheduled_for_epoch_millis ASC")
    suspend fun getInFlightSendingMessagesWithParts(): List<ScheduledMessageWithParts>

    @Transaction
    @Query("SELECT * FROM scheduled_messages WHERE schedule_uuid = :scheduleUuid LIMIT 1")
    suspend fun getWithParts(scheduleUuid: String): ScheduledMessageWithParts?

    @Transaction
    @Query("SELECT * FROM scheduled_messages WHERE provider_mms_id = :providerMmsId LIMIT 1")
    suspend fun getWithPartsByProviderMmsId(providerMmsId: Long): ScheduledMessageWithParts?

    @Query(
        """
        SELECT * FROM scheduled_messages
        WHERE state = 'SCHEDULED'
          AND NOT EXISTS (
            SELECT 1 FROM vaulted_thread_rule vtr
            WHERE scheduled_messages.conversation_id > 0
              AND vtr.thread_id = scheduled_messages.conversation_id
          )
          AND NOT EXISTS (
            SELECT 1
            FROM scheduled_message_recipients smr
            INNER JOIN vaulted_thread_rule vtr
              ON vtr.normalized_address_key = smr.normalized_address_key
            WHERE smr.schedule_uuid = scheduled_messages.schedule_uuid
              AND vtr.normalized_address_key != ''
          )
        ORDER BY scheduled_for_epoch_millis ASC
        """,
    )
    suspend fun getPendingScheduledMessages(): List<ScheduledMessageEntity>

    @Query(
        """
        UPDATE scheduled_messages
        SET exact_alarm_granted = :exactAlarmGranted,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE state = 'SCHEDULED'
          AND exact_alarm_granted != :exactAlarmGranted
        """,
    )
    suspend fun updatePendingExactAlarmFlag(
        exactAlarmGranted: Boolean,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE scheduled_messages
        SET is_mms = 1,
            state = :state,
            attempt_count = :attemptCount,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid
          AND state = :expectedState
        """,
    )
    suspend fun promoteMessageToMmsAndMarkSending(
        scheduleUuid: String,
        expectedState: String,
        state: String,
        attemptCount: Int,
        updatedAtEpochMillis: Long,
    ): Int

    @Query(
        """
        UPDATE scheduled_messages
        SET state = :state,
            attempt_count = :attemptCount,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid
          AND state = :expectedState
        """,
    )
    suspend fun updateMessageStateAndAttempts(
        scheduleUuid: String,
        expectedState: String,
        state: String,
        attemptCount: Int,
        updatedAtEpochMillis: Long,
    ): Int

    @Query(
        """
        UPDATE scheduled_messages
        SET state = :state,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid
        """,
    )
    suspend fun updateMessageState(
        scheduleUuid: String,
        state: String,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE scheduled_messages
        SET provider_message_uri = :providerMessageUri,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid
        """,
    )
    suspend fun updateProviderMessageUri(
        scheduleUuid: String,
        providerMessageUri: String?,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE scheduled_messages
        SET mms_transfer_id = :mmsTransferId,
            provider_mms_id = :providerMmsId,
            updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid
        """,
    )
    suspend fun updateMmsTransferCorrelation(
        scheduleUuid: String,
        mmsTransferId: String?,
        providerMmsId: Long?,
        updatedAtEpochMillis: Long,
    )

    @Query(
        """
        UPDATE scheduled_message_parts
        SET state = :state,
            attempt_count = attempt_count + 1,
            dispatched_at_epoch_millis = :dispatchedAtEpochMillis,
            radio_result_code = NULL,
            failure_reason = NULL,
            updated_at_epoch_millis = :dispatchedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid
          AND part_index IN (:partIndices)
          AND state = :expectedPartState
        """,
    )
    suspend fun markPartsDispatchedToRadio(
        scheduleUuid: String,
        partIndices: List<Int>,
        expectedPartState: String,
        state: String = ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
        dispatchedAtEpochMillis: Long,
    ): Int

    @Query(
        """
        UPDATE scheduled_message_parts
        SET state = :state,
            completed_at_epoch_millis = :completedAtEpochMillis,
            radio_result_code = :radioResultCode,
            failure_reason = :failureReason,
            updated_at_epoch_millis = :completedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid AND part_index = :partIndex
        """,
    )
    suspend fun updatePartRadioOutcome(
        scheduleUuid: String,
        partIndex: Int,
        state: String,
        completedAtEpochMillis: Long,
        radioResultCode: Int,
        failureReason: String?,
    )

    @Query(
        """
        UPDATE scheduled_message_parts
        SET state = :state,
            completed_at_epoch_millis = :completedAtEpochMillis,
            radio_result_code = :radioResultCode,
            failure_reason = :failureReason,
            updated_at_epoch_millis = :completedAtEpochMillis
        WHERE schedule_uuid = :scheduleUuid
        """,
    )
    suspend fun updateAllPartsRadioOutcome(
        scheduleUuid: String,
        state: String,
        completedAtEpochMillis: Long,
        radioResultCode: Int,
        failureReason: String?,
    ): Int

    @Query("SELECT * FROM vaulted_thread_rule")
    fun observeAllVaultedThreads(): Flow<List<VaultedThreadEntity>>

    @Query("DELETE FROM scheduled_messages WHERE schedule_uuid = :scheduleUuid")
    suspend fun deleteScheduledMessage(scheduleUuid: String)

    @Transaction
    suspend fun markPartsDispatchedBeforeSend(
        scheduleUuid: String,
        partIndices: List<Int>,
        expectedMessageState: String,
        expectedPartState: String,
        dispatchedAtEpochMillis: Long,
    ): Boolean {
        val distinctPartIndices = partIndices.distinct()
        if (distinctPartIndices.isEmpty()) return false
        val current = getWithParts(scheduleUuid) ?: return false
        if (current.message.state != expectedMessageState) return false
        val eligiblePartCount =
            current.parts.count { part ->
                part.partIndex in distinctPartIndices && part.state == expectedPartState
            }
        if (eligiblePartCount != distinctPartIndices.size) return false

        val claimedMessageRows =
            updateMessageStateAndAttempts(
                scheduleUuid = scheduleUuid,
                expectedState = expectedMessageState,
                state = ScheduledMessageState.SENDING.name,
                attemptCount = current.message.attemptCount + 1,
                updatedAtEpochMillis = dispatchedAtEpochMillis,
            )
        if (claimedMessageRows != 1) return false

        val claimedPartRows =
            markPartsDispatchedToRadio(
                scheduleUuid = scheduleUuid,
                partIndices = distinctPartIndices,
                expectedPartState = expectedPartState,
                dispatchedAtEpochMillis = dispatchedAtEpochMillis,
            )
        return claimedPartRows == distinctPartIndices.size
    }

    @Transaction
    @Suppress("ReturnCount")
    suspend fun promoteScheduledSmsToMmsBeforeSend(
        scheduleUuid: String,
        requestCode: Int,
        dispatchedAtEpochMillis: Long,
    ): ScheduledMessageWithParts? {
        val current = getWithParts(scheduleUuid) ?: return null
        if (current.message.isMms || current.parts.isEmpty()) return null
        val isScheduledQueued =
            current.message.state == ScheduledMessageState.SCHEDULED.name &&
                current.parts.all { it.state == ScheduledMessagePartState.QUEUED.name }
        val isNeverDispatchedFailed =
            current.message.state == ScheduledMessageState.FAILED.name &&
                current.message.attemptCount == 0 &&
                current.parts.all { part ->
                    part.state == ScheduledMessagePartState.FAILED.name &&
                        part.attemptCount == 0 &&
                        part.dispatchedAtEpochMillis == null
                }
        if (!isScheduledQueued && !isNeverDispatchedFailed) return null

        val nextAttemptCount = current.message.attemptCount + 1
        val claimedMessageRows =
            promoteMessageToMmsAndMarkSending(
                scheduleUuid = scheduleUuid,
                expectedState = current.message.state,
                state = ScheduledMessageState.SENDING.name,
                attemptCount = nextAttemptCount,
                updatedAtEpochMillis = dispatchedAtEpochMillis,
            )
        if (claimedMessageRows != 1) return null

        deletePartsForMessage(scheduleUuid)
        val canonicalPart =
            ScheduledMessagePartEntity(
                scheduleUuid = scheduleUuid,
                partIndex = 0,
                totalParts = 1,
                charStartOffset = 0,
                charEndOffset = current.message.bodyText.length,
                state = ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
                requestCode = requestCode,
                attemptCount = 1,
                dispatchedAtEpochMillis = dispatchedAtEpochMillis,
                completedAtEpochMillis = null,
                radioResultCode = null,
                failureReason = null,
                createdAtEpochMillis = dispatchedAtEpochMillis,
                updatedAtEpochMillis = dispatchedAtEpochMillis,
            )
        upsertParts(listOf(canonicalPart))
        return current.copy(
            message =
                current.message.copy(
                    isMms = true,
                    state = ScheduledMessageState.SENDING.name,
                    attemptCount = nextAttemptCount,
                    updatedAtEpochMillis = dispatchedAtEpochMillis,
                ),
            parts = listOf(canonicalPart),
        )
    }

    companion object {
        internal const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}

/**
 * Matches a [ScheduledMessageEntity] against `vaulted_thread_rule` entries by `conversation_id`,
 * normalized `recipient_address`, and every normalized recipient in `group_recipients_json`
 * using [SenderAddressNormalizer.DEFAULT].
 */
object ScheduledMessageVaultMatcher {
    fun extractNormalizedRecipientKeys(
        recipientAddress: String,
        groupRecipientsJson: String?,
    ): Set<String> {
        val keys = LinkedHashSet<String>()
        val normalizedPrimary = SenderAddressNormalizer.DEFAULT.normalize(recipientAddress)
        if (normalizedPrimary.isNotEmpty()) {
            keys += normalizedPrimary
        }
        val groupRecipients =
            runCatching { ScheduledMessageRecipientsCodec.decode(groupRecipientsJson) }
                .getOrDefault(emptyList())
        for (recipient in groupRecipients) {
            val normalizedRecipient = SenderAddressNormalizer.DEFAULT.normalize(recipient)
            if (normalizedRecipient.isNotEmpty()) {
                keys += normalizedRecipient
            }
        }
        return keys
    }

    fun isVaulted(
        message: ScheduledMessageEntity,
        snapshot: VaultMembershipSnapshot,
    ): Boolean {
        if (snapshot.isEmpty) return false
        return matchesVaultedTargets(
            message = message,
            vaultedThreadIds = snapshot.vaultedThreadIds,
            vaultedNormalizedAddresses = snapshot.vaultedNormalizedAddresses,
        )
    }

    fun isVaulted(
        message: ScheduledMessageEntity,
        vaultedThreads: Collection<VaultedThreadEntity>,
    ): Boolean {
        if (vaultedThreads.isEmpty()) return false
        val vaultedThreadIds = HashSet<Long>(vaultedThreads.size)
        val vaultedAddresses = HashSet<String>(vaultedThreads.size)
        for (rule in vaultedThreads) {
            if (rule.threadId > 0L) {
                vaultedThreadIds += rule.threadId
            }
            val normalizedRuleAddress = SenderAddressNormalizer.DEFAULT.normalize(rule.normalizedAddressKey)
            if (normalizedRuleAddress.isNotEmpty()) {
                vaultedAddresses += normalizedRuleAddress
            }
        }
        return matchesVaultedTargets(
            message = message,
            vaultedThreadIds = vaultedThreadIds,
            vaultedNormalizedAddresses = vaultedAddresses,
        )
    }

    fun matchesVaultedTargets(
        message: ScheduledMessageEntity,
        vaultedThreadIds: Set<Long>,
        vaultedNormalizedAddresses: Set<String>,
    ): Boolean {
        if (vaultedThreadIds.isEmpty() && vaultedNormalizedAddresses.isEmpty()) return false
        if (message.conversationId > 0L && message.conversationId in vaultedThreadIds) {
            return true
        }
        if (vaultedNormalizedAddresses.isEmpty()) return false
        val normalizedPrimary = SenderAddressNormalizer.DEFAULT.normalize(message.recipientAddress)
        if (normalizedPrimary.isNotEmpty() && normalizedPrimary in vaultedNormalizedAddresses) {
            return true
        }
        val groupRecipients = ScheduledMessageRecipientsCodec.decode(message.groupRecipientsJson)
        for (recipient in groupRecipients) {
            val normalizedRecipient = SenderAddressNormalizer.DEFAULT.normalize(recipient)
            if (normalizedRecipient.isNotEmpty() && normalizedRecipient in vaultedNormalizedAddresses) {
                return true
            }
        }
        return false
    }

    fun filterNonVaulted(
        messages: List<ScheduledMessageWithParts>,
        snapshot: VaultMembershipSnapshot,
    ): List<ScheduledMessageWithParts> {
        if (messages.isEmpty() || snapshot.isEmpty) return messages
        return messages.filterNot { bundle ->
            matchesVaultedTargets(
                message = bundle.message,
                vaultedThreadIds = snapshot.vaultedThreadIds,
                vaultedNormalizedAddresses = snapshot.vaultedNormalizedAddresses,
            )
        }
    }

    fun filterNonVaulted(
        messages: List<ScheduledMessageWithParts>,
        vaultedThreads: Collection<VaultedThreadEntity>,
    ): List<ScheduledMessageWithParts> {
        if (messages.isEmpty() || vaultedThreads.isEmpty()) return messages
        val vaultedThreadIds = HashSet<Long>(vaultedThreads.size)
        val vaultedAddresses = HashSet<String>(vaultedThreads.size)
        for (rule in vaultedThreads) {
            if (rule.threadId > 0L) {
                vaultedThreadIds += rule.threadId
            }
            val normalizedRuleAddress = SenderAddressNormalizer.DEFAULT.normalize(rule.normalizedAddressKey)
            if (normalizedRuleAddress.isNotEmpty()) {
                vaultedAddresses += normalizedRuleAddress
            }
        }
        if (vaultedThreadIds.isEmpty() && vaultedAddresses.isEmpty()) return messages
        return messages.filterNot { bundle ->
            matchesVaultedTargets(
                message = bundle.message,
                vaultedThreadIds = vaultedThreadIds,
                vaultedNormalizedAddresses = vaultedAddresses,
            )
        }
    }
}

/**
 * Shared fail-closed Private Vault isolation guard for scheduled-message screens
 * (e.g. Reminders and Scheduler).
 */
class ScheduledMessageVaultGuard(
    private val ledgerDao: ScheduledMessageLedgerDao,
    private val vaultAuthSessionManager: VaultAuthSessionManager?,
    private val vaultTrashDao: VaultTrashDao?,
    private val ioDispatcher: CoroutineDispatcher,
    private val vaultMembershipResolver: VaultMembershipResolver? = null,
) {
    val isVaultLockedFlow: Flow<Boolean> =
        vaultAuthSessionManager
            ?.isUnlocked
            ?.map { unlocked -> !unlocked }
            ?.distinctUntilChanged()
            ?: flowOf(true)

    val vaultedThreadsFlow: Flow<List<VaultedThreadEntity>?> =
        ledgerDao
            .observeAllVaultedThreads()
            .map<List<VaultedThreadEntity>, List<VaultedThreadEntity>?> { fromLedger ->
                vaultTrashDao?.let { dao ->
                    runCatching { dao.getAllVaultedThreads() }
                        .onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }.getOrDefault(fromLedger)
                } ?: fromLedger
            }.distinctUntilChanged()
            .catch { throwable ->
                if (throwable is CancellationException) throw throwable
                emit(null)
            }

    /**
     * Reactive fail-closed union of `vaulted_thread_rule` and pre-registered Private Vault
     * contacts from [VaultMembershipResolver]. Emits `null` on database or JSON decode errors so
     * callers hide scheduled messages while Private Vault is locked.
     */
    val vaultMembershipSnapshotFlow: Flow<VaultMembershipSnapshot?> =
        if (vaultMembershipResolver != null) {
            vaultMembershipResolver
                .observeSnapshot(
                    ledgerDao
                        .observeAllVaultedThreads()
                        .map { fromLedger ->
                            vaultTrashDao?.getAllVaultedThreads() ?: fromLedger
                        },
                ).map<VaultMembershipSnapshot, VaultMembershipSnapshot?> { it }
                .catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    emit(null)
                }
        } else {
            vaultedThreadsFlow.map { threads ->
                threads?.let { VaultMembershipResolver.buildSnapshot(it, emptyList()) }
            }
        }

    fun isVaultLocked(): Boolean = vaultAuthSessionManager?.isUnlocked?.value != true

    suspend fun loadVaultedThreads(): List<VaultedThreadEntity> = vaultTrashDao?.getAllVaultedThreads() ?: ledgerDao.getAllVaultedThreads()

    suspend fun loadVaultMembershipSnapshot(): VaultMembershipSnapshot =
        vaultMembershipResolver?.loadSnapshot()
            ?: VaultMembershipResolver.buildSnapshot(loadVaultedThreads(), emptyList())

    suspend fun isScheduleUuidVaulted(scheduleUuid: String): Boolean =
        withContext(ioDispatcher) {
            val canonicalUuid =
                runCatching { UUID.fromString(scheduleUuid).toString().lowercase() }
                    .getOrElse { scheduleUuid }
            val bundle = ledgerDao.getWithParts(canonicalUuid) ?: return@withContext false
            val snapshot = loadVaultMembershipSnapshot()
            ScheduledMessageVaultMatcher.isVaulted(bundle.message, snapshot)
        }
}
