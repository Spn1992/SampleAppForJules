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
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

fun interface BackupPayloadProvider {
    fun collectPayload(nowEpochMs: Long): BackupPayload
}

/**
 * Production [BackupPayloadProvider] that reads SMS rows from [Telephony.Sms] and
 * sender rules, classification metadata, and finance passbook records from the
 * SQLCipher-encrypted [PrivateSmsDatabase].
 */
@Singleton
class DeviceBackupPayloadProvider @Inject constructor(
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
        val (senderRules, financeTransactions, auditByMessageId) = runBlocking(Dispatchers.IO) {
            val rules = db.scopedMoveRuleDao().getAllRules().map { entity ->
                SenderRuleRecord(
                    senderPattern = entity.normalizedSender,
                    targetCategory = entity.targetCategory,
                    updatedAtEpochMs = entity.updatedAtEpochMs,
                )
            }
            val finance = db.passbookDao().getAllEntries().map { entity ->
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
            val audits = db.classificationAuditDao()
                .getAllReachableInAllMessages()
                .associateBy { it.messageId }
            Triple(rules, finance, audits)
        }

        val messages = readTelephonySmsMessages().map { record ->
            val audit = record.providerMessageId?.let { auditByMessageId[it.toString()] }
            if (audit != null) {
                val parsedLabels = audit.labelsCsv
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
            senderRules = senderRules,
            financeTransactions = financeTransactions,
        )
    }

    private fun hasReadSmsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun readTelephonySmsMessages(): List<SmsMessageRecord> {
        val cursor = try {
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
                val isIncoming = messageType != Telephony.Sms.MESSAGE_TYPE_SENT &&
                    messageType != Telephony.Sms.MESSAGE_TYPE_OUTBOX &&
                    messageType != Telephony.Sms.MESSAGE_TYPE_QUEUED &&
                    messageType != Telephony.Sms.MESSAGE_TYPE_FAILED
                val subId = c.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, 1)
                val locked = c.getIntOrDefault(Telephony.Sms.LOCKED, 0) != 0

                results += SmsMessageRecord(
                    address = address,
                    timestampEpochMs = effectiveDate,
                    body = body,
                    isIncoming = isIncoming,
                    simSlot = if (subId >= 0) subId else 1,
                    isStarred = locked,
                    providerMessageId = id,
                )
            }
        }
        return results
    }

    companion object {
        private val SMS_PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.TYPE,
            Telephony.Sms.SUBSCRIPTION_ID,
            Telephony.Sms.LOCKED,
        )

        private fun Cursor.getStringOrEmpty(column: String): String {
            val idx = getColumnIndex(column)
            if (idx < 0 || isNull(idx)) return ""
            return getString(idx).orEmpty()
        }

        private fun Cursor.getLongOrDefault(column: String, default: Long): Long {
            val idx = getColumnIndex(column)
            if (idx < 0 || isNull(idx)) return default
            return getLong(idx)
        }

        private fun Cursor.getLongOrNull(column: String): Long? {
            val idx = getColumnIndex(column)
            if (idx < 0 || isNull(idx)) return null
            return getLong(idx)
        }

        private fun Cursor.getIntOrDefault(column: String, default: Int): Int {
            val idx = getColumnIndex(column)
            if (idx < 0 || isNull(idx)) return default
            return getInt(idx)
        }
    }
}
