package com.mysmsapp.privatesms.feature.backup.worker

import android.content.Context
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.SmsAppDatabase
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import javax.inject.Provider

/**
 * Collects real backup payloads from Android's `Telephony.Sms` provider (strictly guarded by
 * [TelephonyAccessGuard]) and the encrypted SQLCipher [SmsAppDatabase] (`ScopedMoveRuleDao`,
 * `PassbookDao`, `ClassificationAuditDao`).
 */
class TelephonyAndDatabaseBackupPayloadProvider(
    private val context: Context,
    private val telephonyAccessGuard: TelephonyAccessGuard,
    private val smsAppDatabaseProvider: Provider<SmsAppDatabase>,
    private val remindersLoader: () -> List<ReminderRecord> = {
        PersistentSmsRestoreStore.loadStoredReminders(context)
    },
) : (Long) -> BackupPayload {

    override fun invoke(nowEpochMs: Long): BackupPayload {
        val db = smsAppDatabaseProvider.get()
        val (rules, finance, auditsById) = runBlocking(Dispatchers.IO) {
            val ruleRecords = db.scopedMoveRuleDao().getAllRules().map { entity ->
                SenderRuleRecord(
                    senderPattern = entity.normalizedSender,
                    targetCategory = entity.targetCategory,
                    updatedAtEpochMs = entity.updatedAtEpochMs,
                )
            }
            val financeRecords = db.passbookDao().getAllEntries().map { entity ->
                FinanceTransactionRecord(
                    id = entity.entryId,
                    institution = entity.senderHeader,
                    isCredit = entity.direction == TransactionDirection.CREDIT.name,
                    amountMinorUnits = entity.amountPaise,
                    currency = entity.currency,
                    maskedAccountLast4 = entity.accountOrCardLast4.orEmpty(),
                    timestampEpochMs = entity.timestampEpochMs,
                    sourceMessageFingerprint = entity.sourceMessageId,
                )
            }
            val auditMap = db.classificationAuditDao()
                .getAllReachableInAllMessages()
                .associateBy { it.messageId }
            Triple(ruleRecords, financeRecords, auditMap)
        }

        val messages = readTelephonySmsMessages(auditsById)
        val reminders = remindersLoader()

        return BackupPayload(
            createdAtEpochMs = nowEpochMs,
            messages = messages,
            senderRules = rules,
            reminders = reminders,
            financeTransactions = finance,
        )
    }

    private fun readTelephonySmsMessages(
        auditsById: Map<String, com.mysmsapp.privatesms.core.database.ClassificationAuditEntity>,
    ): List<SmsMessageRecord> {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            return emptyList()
        }
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.DATE,
            Telephony.Sms.BODY,
            Telephony.Sms.TYPE,
        )
        val results = mutableListOf<SmsMessageRecord>()
        try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)

                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getLong(idIdx) else null
                    val address = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val date = if (dateIdx >= 0 && !cursor.isNull(dateIdx)) cursor.getLong(dateIdx) else 0L
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val type = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) {
                        cursor.getInt(typeIdx)
                    } else {
                        Telephony.Sms.MESSAGE_TYPE_INBOX
                    }
                    val audit = id?.toString()?.let { auditsById[it] }
                    val labels = audit?.labelsCsv
                        ?.split(",")
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty()

                    results += SmsMessageRecord(
                        address = address,
                        timestampEpochMs = date,
                        body = body,
                        isIncoming = type != Telephony.Sms.MESSAGE_TYPE_SENT,
                        category = audit?.category ?: "Personal",
                        labels = labels,
                        providerMessageId = id,
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        return results
    }
}
