package com.mysmsapp.privatesms.feature.backup.worker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderScheduleRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

fun interface BackupPayloadProvider {
    fun collectPayload(nowEpochMs: Long): BackupPayload
}

/**
 * Production [BackupPayloadProvider] that reads SMS rows from [Telephony.Sms] and
 * sender rules, classification metadata, and finance passbook records from the
 * SQLCipher-encrypted [PrivateSmsDatabase].
 */
@Singleton
class DeviceBackupPayloadProvider
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val databaseProvider: Provider<PrivateSmsDatabase>,
    ) : BackupPayloadProvider {
        override fun collectPayload(nowEpochMs: Long): BackupPayload {
            if (!hasReadSmsPermission()) {
                throw SecurityException(
                    "SMS read permission (READ_SMS) is required to back up messages. " +
                        "Grant SMS permission or set MySMSApp as the default SMS app and try again.",
                )
            }

            val db = databaseProvider.get()
            val dbData =
                runBlocking(Dispatchers.IO) {
                    val rules =
                        db.scopedMoveRuleDao().getAllRules().map { entity ->
                            SenderRuleRecord(
                                senderPattern = entity.normalizedSender,
                                targetCategory = entity.targetCategory,
                                updatedAtEpochMs = entity.updatedAtEpochMs,
                            )
                        }
                    val reminders =
                        db
                            .reminderScheduleDao()
                            .observeAllRemindersWithSchedules()
                            .first()
                            .map { bundle ->
                                val entity = bundle.reminder
                                ReminderRecord(
                                    id = entity.reminderId,
                                    title = entity.title,
                                    dueEpochMs = entity.eventEpochMillis,
                                    amountMinorUnits = entity.amountPaise,
                                    sourceMessageFingerprint = entity.referenceCode,
                                    reminderType = entity.reminderType,
                                    status = entity.status,
                                    providerName = entity.providerName,
                                    recurrenceRule = entity.recurrenceRule,
                                    schedules =
                                        bundle.schedules.map { sched ->
                                            ReminderScheduleRecord(
                                                scheduleId = sched.scheduleId,
                                                triggerEpochMillis = sched.triggerEpochMillis,
                                                firedAtEpochMillis = sched.firedAtEpochMillis,
                                                snoozedUntilMillis = sched.snoozedUntilMillis,
                                            )
                                        },
                                )
                            }
                    val finance =
                        db.passbookDao().getTransactionsSnapshot().map { entity ->
                            FinanceTransactionRecord(
                                id = entity.id,
                                institution = entity.institution,
                                isCredit = entity.direction == TransactionDirection.CREDIT,
                                amountMinorUnits = entity.amountPaise,
                                currency = "INR",
                                maskedAccountLast4 = entity.last4,
                                timestampEpochMs = entity.occurredAtEpochMillis,
                                sourceMessageFingerprint = entity.sourceSmsId,
                                merchantOrPayee = entity.merchantDisplayName.ifBlank { entity.merchantRaw }.ifBlank { null },
                                availableBalancePaise = entity.reportedBalanceAfterPaise,
                                referenceId = entity.rrn ?: entity.umnOrMandateRef,
                                accountKind = entity.accountKind.name,
                                state = entity.state.name,
                                mandateStatus = entity.mandateStatus.name,
                                paymentRail = entity.paymentRail.name,
                                availableLimitAfterPaise = entity.availableLimitAfterPaise,
                                maxMandateCapPaise = entity.maxMandateCapPaise,
                                scheduledDebitEpochMillis = entity.scheduledDebitEpochMillis,
                                umnOrMandateRef = entity.umnOrMandateRef,
                                rrn = entity.rrn,
                                counterpartyLast4 = entity.counterpartyLast4,
                                userOverridden = entity.userOverridden,
                            )
                        }
                    val audits =
                        db
                            .classificationAuditDao()
                            .getAllReachableInAllMessages()
                            .associateBy { it.messageId }
                    DbBackupSnapshot(rules, reminders, finance, audits)
                }

            val messages =
                readTelephonySmsMessages().map { record ->
                    val audit = record.providerMessageId?.let { dbData.auditByMessageId[it.toString()] }
                    if (audit != null) {
                        val parsedLabels =
                            audit.labelsCsv
                                .split(",")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                        record.copy(
                            category = audit.category,
                            labels = parsedLabels,
                        )
                    } else {
                        record
                    }
                }

            return BackupPayload(
                createdAtEpochMs = nowEpochMs,
                messages = messages,
                senderRules = dbData.senderRules,
                reminders = dbData.reminders,
                financeTransactions = dbData.financeTransactions,
            )
        }

        private fun hasReadSmsPermission(): Boolean =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_SMS,
            ) == PackageManager.PERMISSION_GRANTED

        private fun readTelephonySmsMessages(): List<SmsMessageRecord> {
            val cursor =
                try {
                    context.contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        SMS_PROJECTION,
                        null,
                        null,
                        "${Telephony.Sms.DATE} ASC",
                    )
                } catch (_: IllegalArgumentException) {
                    context.contentResolver.query(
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

        private data class DbBackupSnapshot(
            val senderRules: List<SenderRuleRecord>,
            val reminders: List<ReminderRecord>,
            val financeTransactions: List<FinanceTransactionRecord>,
            val auditByMessageId: Map<String, com.mysmsapp.privatesms.core.database.ClassificationAuditEntity>,
        )

        companion object {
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
    }
