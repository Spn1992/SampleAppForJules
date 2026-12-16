package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderScheduleRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection

internal object BackupDeviceDataReader {
    private val SMS_PROJECTION =
        arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ,
            Telephony.Sms.SEEN,
            Telephony.Sms.SUBSCRIPTION_ID,
            Telephony.Sms.LOCKED,
        )

    fun streamTelephonySmsMessages(contentResolver: ContentResolver): Sequence<SmsMessageRecord> =
        sequence {
            val cursor = querySmsCursor(contentResolver) ?: return@sequence
            cursor.use { c ->
                val cols = SmsCursorColumns.from(c)
                while (c.moveToNext()) {
                    yield(readSmsRow(c, cols))
                }
            }
        }

    fun readTelephonySmsMessages(contentResolver: ContentResolver): List<SmsMessageRecord> =
        streamTelephonySmsMessages(contentResolver).toList()

    private fun querySmsCursor(contentResolver: ContentResolver): Cursor? =
        try {
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_PROJECTION,
                null,
                null,
                "${Telephony.Sms.DATE} ASC",
            )
        } catch (_: IllegalArgumentException) {
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                null,
                null,
                null,
                null,
            )
        }

    private data class SmsCursorColumns(
        val idCol: Int,
        val addressCol: Int,
        val bodyCol: Int,
        val dateCol: Int,
        val dateSentCol: Int,
        val typeCol: Int,
        val subIdCol: Int,
        val lockedCol: Int,
        val readCol: Int,
        val seenCol: Int,
    ) {
        companion object {
            fun from(c: Cursor): SmsCursorColumns =
                SmsCursorColumns(
                    idCol = c.getColumnIndex(Telephony.Sms._ID),
                    addressCol = c.getColumnIndex(Telephony.Sms.ADDRESS),
                    bodyCol = c.getColumnIndex(Telephony.Sms.BODY),
                    dateCol = c.getColumnIndex(Telephony.Sms.DATE),
                    dateSentCol = c.getColumnIndex(Telephony.Sms.DATE_SENT),
                    typeCol = c.getColumnIndex(Telephony.Sms.TYPE),
                    subIdCol = c.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID),
                    lockedCol = c.getColumnIndex(Telephony.Sms.LOCKED),
                    readCol = c.getColumnIndex(Telephony.Sms.READ),
                    seenCol = c.getColumnIndex(Telephony.Sms.SEEN),
                )
        }
    }

    private fun readSmsRow(
        c: Cursor,
        cols: SmsCursorColumns,
    ): SmsMessageRecord {
        val id = c.getLongOrNull(cols.idCol)
        val address = c.getStringOrEmpty(cols.addressCol).trim()
        val body = c.getStringOrEmpty(cols.bodyCol)
        val date = c.getLongOrDefault(cols.dateCol, 0L)
        val dateSent = c.getLongOrDefault(cols.dateSentCol, 0L)
        val effectiveDate = if (date > 0L) date else dateSent
        val messageType = c.getIntOrDefault(cols.typeCol, Telephony.Sms.MESSAGE_TYPE_INBOX)
        val isIncoming =
            messageType != Telephony.Sms.MESSAGE_TYPE_SENT &&
                messageType != Telephony.Sms.MESSAGE_TYPE_OUTBOX &&
                messageType != Telephony.Sms.MESSAGE_TYPE_QUEUED &&
                messageType != Telephony.Sms.MESSAGE_TYPE_FAILED &&
                messageType != Telephony.Sms.MESSAGE_TYPE_DRAFT
        val subId = c.getIntOrDefault(cols.subIdCol, 1)
        val locked = c.getIntOrDefault(cols.lockedCol, 0) != 0
        val isRead = c.getIntOrDefault(cols.readCol, 1) != 0
        val isSeen = c.getIntOrDefault(cols.seenCol, 1) != 0

        return SmsMessageRecord(
            address = address,
            timestampEpochMs = effectiveDate,
            body = body,
            isIncoming = isIncoming,
            simSlot = if (subId >= 0) subId else 1,
            isStarred = locked,
            providerMessageId = id,
            smsType = messageType,
            isRead = isRead,
            isSeen = isSeen,
        )
    }

    private fun Cursor.getStringOrEmpty(idx: Int): String {
        if (idx < 0 || isNull(idx)) return ""
        return getString(idx).orEmpty()
    }

    private fun Cursor.getLongOrDefault(
        idx: Int,
        default: Long,
    ): Long {
        if (idx < 0 || isNull(idx)) return default
        return getLong(idx)
    }

    private fun Cursor.getLongOrNull(idx: Int): Long? {
        if (idx < 0 || isNull(idx)) return null
        return getLong(idx)
    }

    private fun Cursor.getIntOrDefault(
        idx: Int,
        default: Int,
    ): Int {
        if (idx < 0 || isNull(idx)) return default
        return getInt(idx)
    }
}

internal fun ScopedMoveRuleEntity.toSenderRuleRecord(): SenderRuleRecord =
    SenderRuleRecord(
        senderPattern = normalizedSender,
        targetCategory = targetCategory,
        updatedAtEpochMs = updatedAtEpochMs,
    )

internal fun ReminderEntity.toReminderRecord(schedules: List<ReminderScheduleEntity> = emptyList()): ReminderRecord =
    ReminderRecord(
        id = reminderId,
        title = title,
        dueEpochMs = eventEpochMillis,
        amountMinorUnits = amountPaise,
        sourceMessageFingerprint = referenceCode,
        reminderType = reminderType,
        status = status,
        providerName = providerName,
        recurrenceRule = recurrenceRule,
        schedules =
            schedules.map { sched ->
                ReminderScheduleRecord(
                    scheduleId = sched.scheduleId,
                    triggerEpochMillis = sched.triggerEpochMillis,
                    firedAtEpochMillis = sched.firedAtEpochMillis,
                    snoozedUntilMillis = sched.snoozedUntilMillis,
                )
            },
    )

internal fun ReminderWithSchedules.toReminderRecord(): ReminderRecord = reminder.toReminderRecord(schedules)

internal fun FinancialTransactionEntity.toFinanceTransactionRecord(): FinanceTransactionRecord =
    FinanceTransactionRecord(
        id = id,
        institution = institution,
        isCredit = direction == TransactionDirection.CREDIT,
        amountMinorUnits = amountPaise,
        currency = "INR",
        maskedAccountLast4 = last4,
        timestampEpochMs = occurredAtEpochMillis,
        sourceMessageFingerprint = sourceSmsId,
        merchantOrPayee = merchantDisplayName.ifBlank { merchantRaw }.ifBlank { null },
        availableBalancePaise = reportedBalanceAfterPaise,
        referenceId = rrn ?: umnOrMandateRef,
        accountKind = accountKind.name,
        state = state.name,
        mandateStatus = mandateStatus.name,
        paymentRail = paymentRail.name,
        availableLimitAfterPaise = availableLimitAfterPaise,
        maxMandateCapPaise = maxMandateCapPaise,
        scheduledDebitEpochMillis = scheduledDebitEpochMillis,
        umnOrMandateRef = umnOrMandateRef,
        rrn = rrn,
        counterpartyLast4 = counterpartyLast4,
        userOverridden = userOverridden,
    )
