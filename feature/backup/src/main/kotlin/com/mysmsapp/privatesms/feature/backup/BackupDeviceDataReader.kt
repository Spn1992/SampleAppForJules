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

    fun readTelephonySmsMessages(contentResolver: ContentResolver): List<SmsMessageRecord> {
        val cursor =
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
            } ?: return emptyList()

        val results = ArrayList<SmsMessageRecord>()
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getLongOrNull(Telephony.Sms._ID)
                val address = c.getStringOrEmpty(Telephony.Sms.ADDRESS).trim()
                val body = c.getStringOrEmpty(Telephony.Sms.BODY)
                val date = c.getLongOrDefault(Telephony.Sms.DATE, 0L)
                val dateSent = c.getLongOrDefault(Telephony.Sms.DATE_SENT, 0L)
                val effectiveDate = if (date > 0L) date else dateSent
                val messageType = c.getIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                val isIncoming =
                    messageType != Telephony.Sms.MESSAGE_TYPE_SENT &&
                        messageType != Telephony.Sms.MESSAGE_TYPE_OUTBOX &&
                        messageType != Telephony.Sms.MESSAGE_TYPE_QUEUED &&
                        messageType != Telephony.Sms.MESSAGE_TYPE_FAILED &&
                        messageType != Telephony.Sms.MESSAGE_TYPE_DRAFT
                val subId = c.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, 1)
                val locked = c.getIntOrDefault(Telephony.Sms.LOCKED, 0) != 0
                val isRead = c.getIntOrDefault(Telephony.Sms.READ, 1) != 0
                val isSeen = c.getIntOrDefault(Telephony.Sms.SEEN, 1) != 0

                results +=
                    SmsMessageRecord(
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
        }
        return results
    }

    private fun Cursor.getStringOrEmpty(column: String): String {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return ""
        return getString(idx).orEmpty()
    }

    private fun Cursor.getLongOrDefault(
        column: String,
        default: Long,
    ): Long {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return default
        return getLong(idx)
    }

    private fun Cursor.getLongOrNull(column: String): Long? {
        val idx = getColumnIndex(column)
        if (idx < 0 || isNull(idx)) return null
        return getLong(idx)
    }

    private fun Cursor.getIntOrDefault(
        column: String,
        default: Int,
    ): Int {
        val idx = getColumnIndex(column)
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
