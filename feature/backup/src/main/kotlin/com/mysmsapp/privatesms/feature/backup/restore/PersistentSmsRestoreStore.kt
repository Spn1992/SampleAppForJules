package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.PassbookEntryEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsAppDatabase
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import java.util.Locale
import javax.inject.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persistent [SmsRestoreStore] backed by Android's `Telephony.Sms` ContentProvider (guarded by
 * [TelephonyAccessGuard]) and the encrypted SQLCipher [SmsAppDatabase].
 *
 * Inserts missing SMS rows, updates explicitly confirmed conflict rows by `providerMessageId`,
 * upserts scoped sender rules, and inserts Passbook finance entries with duplicate protection.
 */
class PersistentSmsRestoreStore(
    private val context: Context,
    private val telephonyAccessGuard: TelephonyAccessGuard,
    private val smsAppDatabaseProvider: Provider<SmsAppDatabase>,
) : SmsRestoreStore {

    override fun currentMessages(): List<SmsMessageRecord> {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            return emptyList()
        }
        val cursor = try {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_PROJECTION,
                null,
                null,
                "${Telephony.Sms.DATE} ASC",
            )
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            runCatching {
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    null,
                    null,
                    null,
                    null,
                )
            }.getOrNull()
        } ?: return emptyList()

        val results = mutableListOf<SmsMessageRecord>()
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

    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            return
        }
        val existing = currentMessages()
        val existingFingerprints = existing
            .map { MessageDeduplicator.messageFingerprint(it) }
            .toMutableSet()
        val existingByProviderId = existing.mapNotNull { msg ->
            msg.providerMessageId?.let { it to msg }
        }.toMap()

        for (record in messages) {
            val fp = MessageDeduplicator.messageFingerprint(record)
            if (fp in existingFingerprints) {
                continue
            }
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, record.address)
                put(Telephony.Sms.DATE, record.timestampEpochMs)
                put(Telephony.Sms.DATE_SENT, record.timestampEpochMs)
                put(Telephony.Sms.BODY, record.body)
                put(
                    Telephony.Sms.TYPE,
                    if (record.isIncoming) Telephony.Sms.MESSAGE_TYPE_INBOX else Telephony.Sms.MESSAGE_TYPE_SENT,
                )
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.SEEN, 1)
                put(Telephony.Sms.LOCKED, if (record.isStarred) 1 else 0)
                put(Telephony.Sms.SUBSCRIPTION_ID, record.simSlot)
            }
            val providerId = record.providerMessageId
            if (providerId != null && providerId in existingByProviderId) {
                val targetUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)
                val updated = runCatching {
                    context.contentResolver.update(targetUri, values, null, null)
                }.getOrDefault(0)
                if (updated > 0) {
                    existingFingerprints.add(fp)
                    continue
                }
            }
            val insertedUri = runCatching {
                context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
            }.getOrNull()
            if (insertedUri != null) {
                existingFingerprints.add(fp)
            }
        }
    }

    override fun currentSenderRules(): List<SenderRuleRecord> = runBlocking(Dispatchers.IO) {
        smsAppDatabaseProvider.get().scopedMoveRuleDao().getAllRules().map { entity ->
            SenderRuleRecord(
                senderPattern = entity.normalizedSender,
                targetCategory = entity.targetCategory,
                updatedAtEpochMs = entity.updatedAtEpochMs,
            )
        }
    }

    override fun replaceSenderRules(rules: List<SenderRuleRecord>) = runBlocking(Dispatchers.IO) {
        val dao = smsAppDatabaseProvider.get().scopedMoveRuleDao()
        val existingBySender = dao.getAllRules().associateBy { it.normalizedSender }
        for (rule in rules) {
            val category = SmsCategory.entries.firstOrNull {
                it.name.equals(rule.targetCategory.trim(), ignoreCase = true)
            } ?: SmsCategory.PERSONAL
            val normalized = rule.senderPattern.trim()
            if (normalized.isEmpty()) continue
            val existing = existingBySender[normalized]
            val entity = if (existing != null) {
                existing.copy(
                    targetCategory = category.name,
                    updatedAtEpochMs = maxOf(existing.updatedAtEpochMs, rule.updatedAtEpochMs),
                )
            } else {
                ScopedMoveRuleEntity(
                    ruleId = "restored_${normalized.hashCode().toUInt()}",
                    normalizedSender = normalized,
                    displaySender = normalized,
                    scope = RuleScope.ALL_NON_OTP.name,
                    targetCategory = category.name,
                    customFolderName = null,
                    normalizedTemplateHash = "",
                    scopedCompositeKey = "ALL_NON_OTP:$normalized",
                    intentLabelsCsv = "",
                    createdAtEpochMs = rule.updatedAtEpochMs,
                    updatedAtEpochMs = rule.updatedAtEpochMs,
                )
            }
            dao.upsertRule(entity)
        }
    }

    override fun currentReminders(): List<ReminderRecord> = loadStoredReminders(context)

    override fun replaceReminders(reminders: List<ReminderRecord>) {
        val prefs = context.getSharedPreferences(REMINDERS_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_REMINDERS_JSON, json.encodeToString(reminders)).apply()
    }

    override fun currentFinanceTransactions(): List<FinanceTransactionRecord> = runBlocking(Dispatchers.IO) {
        smsAppDatabaseProvider.get().passbookDao().getAllEntries().map { entity ->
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
    }

    override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) = runBlocking(Dispatchers.IO) {
        val dao = smsAppDatabaseProvider.get().passbookDao()
        for (tx in transactions) {
            val direction = if (tx.isCredit) TransactionDirection.CREDIT else TransactionDirection.DEBIT
            val safeLast4 = tx.maskedAccountLast4
                .filter { it.isDigit() }
                .takeLast(4)
                .ifBlank { null }
            val sourceId = tx.sourceMessageFingerprint.ifBlank { tx.id }
            val major = tx.amountMinorUnits / 100L
            val minor = kotlin.math.abs(tx.amountMinorUnits % 100L)
            dao.insertIgnoreDuplicate(
                PassbookEntryEntity(
                    entryId = tx.id,
                    sourceMessageId = sourceId,
                    deduplicationKey = "${tx.institution}|${tx.timestampEpochMs}|${tx.amountMinorUnits}|${direction.name}",
                    senderHeader = tx.institution,
                    direction = direction.name,
                    amountPaise = tx.amountMinorUnits,
                    amountFormatted = String.format(Locale.US, "%s %d.%02d", tx.currency, major, minor),
                    currency = tx.currency,
                    accountOrCardLast4 = safeLast4,
                    merchantOrPayee = null,
                    availableBalancePaise = null,
                    referenceId = null,
                    ruleId = RESTORE_RULE_ID,
                    timestampEpochMs = tx.timestampEpochMs,
                ),
            )
        }
    }

    companion object {
        private const val REMINDERS_PREFS_NAME = "privatesms_backup_reminders_store"
        private const val KEY_REMINDERS_JSON = "restored_reminders_json"
        private const val RESTORE_RULE_ID = "backup_restore"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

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

        fun loadStoredReminders(context: Context): List<ReminderRecord> {
            val prefs = context.getSharedPreferences(REMINDERS_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_REMINDERS_JSON, null) ?: return emptyList()
            return runCatching { json.decodeFromString<List<ReminderRecord>>(raw) }.getOrDefault(emptyList())
        }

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
