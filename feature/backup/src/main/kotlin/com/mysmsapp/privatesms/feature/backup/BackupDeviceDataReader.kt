package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.provider.Telephony
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ReminderWithSchedules
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderPaymentRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderScheduleRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.telephony.CloseableSequence
import com.mysmsapp.privatesms.core.telephony.getIntOrDefault
import com.mysmsapp.privatesms.core.telephony.getLongOrDefault
import com.mysmsapp.privatesms.core.telephony.getLongOrNull
import com.mysmsapp.privatesms.core.telephony.getStringOrEmpty
import java.util.concurrent.atomic.AtomicBoolean

internal data class SmsRecordWithThread(
    val record: SmsMessageRecord,
    val threadId: Long?,
)

internal object BackupDeviceDataReader {
    private val SMS_ID_PROJECTION = arrayOf(Telephony.Sms._ID)
    private val SMS_DATE_PROJECTION = arrayOf(Telephony.Sms.DATE, Telephony.Sms.DATE_SENT)

    private val SMS_PROJECTION =
        arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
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

    fun openTelephonySmsStream(contentResolver: ContentResolver): CloseableSequence<SmsMessageRecord> =
        CursorBackedSmsRecordStream(
            cursor = querySmsCursor(contentResolver),
            readRow = { c, cols -> readSmsRow(c, cols).record },
        )

    fun openTelephonySmsStreamWithThreadId(
        contentResolver: ContentResolver,
        selection: String? = null,
        selectionArgs: Array<String>? = null,
    ): CloseableSequence<SmsRecordWithThread> =
        CursorBackedSmsRecordStream(
            cursor = querySmsCursor(contentResolver, selection, selectionArgs),
            readRow = ::readSmsRow,
        )

    fun readTelephonySmsMessages(contentResolver: ContentResolver): List<SmsMessageRecord> =
        openTelephonySmsStream(contentResolver).use { it.asSequence().toList() }

    fun countTelephonySmsMessages(
        contentResolver: ContentResolver,
        dateRangeFilter: ExportDateRangeFilter? = null,
    ): Int {
        if (dateRangeFilter == null || dateRangeFilter.isUnfiltered) {
            return querySmsCountCursor(contentResolver)?.use { it.count } ?: 0
        }
        val (startEpochMs, endEpochMs) = dateRangeFilter.normalizedBounds
        val cursor =
            queryFilteredSmsDatesCursor(
                contentResolver = contentResolver,
                startEpochMs = startEpochMs,
                endEpochMs = endEpochMs,
            ) ?: return 0
        return cursor.use { c ->
            val dateCol = c.getColumnIndex(Telephony.Sms.DATE)
            val dateSentCol = c.getColumnIndex(Telephony.Sms.DATE_SENT)
            var count = 0
            while (c.moveToNext()) {
                val date = c.getLongOrDefault(dateCol, 0L)
                val dateSent = c.getLongOrDefault(dateSentCol, 0L)
                val effectiveDate = if (date > 0L) date else dateSent
                if (dateRangeFilter.matches(effectiveDate)) {
                    count++
                }
            }
            count
        }
    }

    private fun querySmsCountCursor(contentResolver: ContentResolver): Cursor? =
        try {
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_ID_PROJECTION,
                null,
                null,
                null,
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

    private fun queryFilteredSmsDatesCursor(
        contentResolver: ContentResolver,
        startEpochMs: Long?,
        endEpochMs: Long?,
    ): Cursor? {
        val clauses = ArrayList<String>(2)
        val args = ArrayList<String>(4)
        if (startEpochMs != null) {
            clauses.add(
                "((${Telephony.Sms.DATE} > 0 AND ${Telephony.Sms.DATE} >= ?) " +
                    "OR ((${Telephony.Sms.DATE} IS NULL OR ${Telephony.Sms.DATE} <= 0) AND ${Telephony.Sms.DATE_SENT} >= ?))",
            )
            args.add(startEpochMs.toString())
            args.add(startEpochMs.toString())
        }
        if (endEpochMs != null) {
            clauses.add(
                "((${Telephony.Sms.DATE} > 0 AND ${Telephony.Sms.DATE} <= ?) " +
                    "OR ((${Telephony.Sms.DATE} IS NULL OR ${Telephony.Sms.DATE} <= 0) AND ${Telephony.Sms.DATE_SENT} <= ?))",
            )
            args.add(endEpochMs.toString())
            args.add(endEpochMs.toString())
        }
        val selection = clauses.joinToString(" AND ").takeIf { it.isNotEmpty() }
        val selectionArgs = args.takeIf { it.isNotEmpty() }?.toTypedArray()
        return try {
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_DATE_PROJECTION,
                selection,
                selectionArgs,
                null,
            )
        } catch (_: IllegalArgumentException) {
            try {
                contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_DATE_PROJECTION,
                    null,
                    null,
                    null,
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
        }
    }

    private fun querySmsCursor(
        contentResolver: ContentResolver,
        selection: String? = null,
        selectionArgs: Array<String>? = null,
    ): Cursor? {
        try {
            return contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_PROJECTION,
                selection,
                selectionArgs,
                "${Telephony.Sms.DATE} ASC",
            )
        } catch (_: IllegalArgumentException) {
            // Fall back below when an OEM TelephonyProvider rejects SQL selection or projection.
        } catch (_: SQLiteException) {
            // Fall back below when an OEM TelephonyProvider rejects SQL selection or projection.
        }
        return querySmsCursorFallback(contentResolver, hadSelection = selection != null)
    }

    private fun querySmsCursorFallback(
        contentResolver: ContentResolver,
        hadSelection: Boolean,
    ): Cursor? {
        if (hadSelection) {
            try {
                return contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_PROJECTION,
                    null,
                    null,
                    "${Telephony.Sms.DATE} ASC",
                )
            } catch (_: IllegalArgumentException) {
                // Fall back to unfiltered null projection below.
            } catch (_: SQLiteException) {
                // Fall back to unfiltered null projection below.
            }
        }
        return contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            null,
            null,
            null,
            null,
        )
    }

    private data class SmsCursorColumns(
        val idCol: Int,
        val threadIdCol: Int,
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
                    threadIdCol = c.getColumnIndex(Telephony.Sms.THREAD_ID),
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
    ): SmsRecordWithThread {
        val id = c.getLongOrNull(cols.idCol)
        val threadId = c.getLongOrNull(cols.threadIdCol)?.takeIf { it > 0L }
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

        return SmsRecordWithThread(
            record =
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
                ),
            threadId = threadId,
        )
    }

    private class CursorBackedSmsRecordStream<T>(
        private val cursor: Cursor?,
        private val readRow: (Cursor, SmsCursorColumns) -> T,
    ) : CloseableSequence<T> {
        private val closed = AtomicBoolean(false)

        override fun asSequence(): Sequence<T> =
            if (cursor == null) {
                emptySequence()
            } else {
                Sequence { SmsCursorIterator(cursor, SmsCursorColumns.from(cursor)) }
            }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                cursor?.let { c -> runCatching { if (!c.isClosed) c.close() } }
            }
        }

        private inner class SmsCursorIterator(
            private val c: Cursor,
            private val cols: SmsCursorColumns,
        ) : Iterator<T> {
            private var nextItem: T? = null
            private var computed = false

            private fun advance() {
                computed = true
                nextItem = null
                if (closed.get() || c.isClosed) return
                var stepSucceeded = false
                try {
                    if (c.moveToNext()) {
                        nextItem = readRow(c, cols)
                    } else {
                        close()
                    }
                    stepSucceeded = true
                } finally {
                    if (!stepSucceeded) {
                        close()
                    }
                }
            }

            override fun hasNext(): Boolean {
                if (!computed) advance()
                return nextItem != null
            }

            override fun next(): T {
                if (!computed) advance()
                val item = nextItem ?: throw NoSuchElementException()
                nextItem = null
                computed = false
                return item
            }
        }
    }
}

internal fun ScopedMoveRuleEntity.toSenderRuleRecord(): SenderRuleRecord =
    SenderRuleRecord(
        senderPattern = normalizedSender,
        targetCategory = targetCategory,
        updatedAtEpochMs = updatedAtEpochMs,
    )

internal fun ScopedMoveRuleEntity.toScopedSenderRuleBackupRecord(): ScopedSenderRuleBackupRecord =
    ScopedSenderRuleBackupRecord(
        ruleId = ruleId,
        normalizedSender = normalizedSender,
        displaySender = displaySender,
        targetCategory = targetCategory,
        scope = scope,
        customFolderName = customFolderName,
        normalizedTemplateHash = normalizedTemplateHash,
        scopedCompositeKey = scopedCompositeKey,
        intentLabelsCsv = intentLabelsCsv,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    )

internal fun KeywordSortingRuleEntity.toKeywordSortingRuleBackupRecord(): KeywordSortingRuleBackupRecord =
    KeywordSortingRuleBackupRecord(
        ruleId = ruleId,
        keyword = keyword,
        targetCategory = targetCategory,
        customFolderName = customFolderName,
        matchMode = matchMode,
        isEnabled = isEnabled,
        priority = priority,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    )

internal fun ReminderEntity.toReminderRecord(
    schedules: List<ReminderScheduleEntity> = emptyList(),
    payments: List<ReminderPaymentEntity> = emptyList(),
): ReminderRecord =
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
        payments =
            payments.map { payment ->
                ReminderPaymentRecord(
                    paymentId = payment.paymentId,
                    amountPaise = payment.amountPaise,
                    paidAtEpochMillis = payment.paidAtEpochMillis,
                    sourceType = payment.sourceType,
                    note = payment.note,
                    linkedTransactionId = payment.linkedTransactionId,
                    cycleEventEpochMillis = payment.cycleEventEpochMillis,
                    createdAtEpochMillis = payment.createdAtEpochMillis,
                )
            },
        lastReconciledPaymentEpochMillis = lastReconciledPaymentEpochMillis,
        lastReconciledTransactionId = lastReconciledTransactionId,
        matchedTransactionId = matchedTransactionId,
        deliveryStage = deliveryStage,
    )

internal fun ReminderWithSchedules.toReminderRecord(): ReminderRecord =
    reminder.toReminderRecord(
        schedules = schedules,
        payments = payments,
    )

internal fun FinancialTransactionEntity.toFinanceTransactionRecord(account: FinancialAccountEntity? = null): FinanceTransactionRecord =
    FinanceTransactionRecord(
        id = id,
        institution = institution,
        isCredit = direction == TransactionDirection.CREDIT,
        amountMinorUnits = amountPaise,
        currency = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode),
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
        totalCreditLimitPaise = account?.totalCreditLimitPaise,
        billingCycleDay = account?.billingCycleDay,
        maxMandateCapPaise = maxMandateCapPaise,
        scheduledDebitEpochMillis = scheduledDebitEpochMillis,
        umnOrMandateRef = umnOrMandateRef,
        rrn = rrn,
        counterpartyLast4 = counterpartyLast4,
        userOverridden = userOverridden,
        pairedSourceSmsId = pairedSourceSmsId,
        counterpartyAccountId = counterpartyAccountId,
        supersededByTransactionId = supersededByTransactionId,
        matchedMandateId = matchedMandateId,
        parsedAmountPaise = parsedAmountPaise,
    )
