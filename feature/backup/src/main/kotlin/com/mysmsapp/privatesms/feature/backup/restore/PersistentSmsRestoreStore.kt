package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Provider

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
                    results += SmsMessageRecord(
                        address = address,
                        timestampEpochMs = date,
                        body = body,
                        isIncoming = type != Telephony.Sms.MESSAGE_TYPE_SENT,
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

    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            return
        }
        val existing = currentMessages()
        val existingByFingerprint = existing.associateBy { MessageDeduplicator.messageFingerprint(it) }
        val existingByProviderId = existing.mapNotNull { msg ->
            msg.providerMessageId?.let { it to msg }
        }.toMap()

        for (record in messages) {
            val fp = MessageDeduplicator.messageFingerprint(record)
            if (fp in existingByFingerprint) {
                continue
            }
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, record.address)
                put(Telephony.Sms.DATE, record.timestampEpochMs)
                put(Telephony.Sms.BODY, record.body)
                put(
                    Telephony.Sms.TYPE,
                    if (record.isIncoming) Telephony.Sms.MESSAGE_TYPE_INBOX else Telephony.Sms.MESSAGE_TYPE_SENT,
                )
                put(Telephony.Sms.READ, 1)
            }
            val providerId = record.providerMessageId
            if (providerId != null && providerId in existingByProviderId) {
                val targetUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)
                runCatching {
                    context.contentResolver.update(targetUri, values, null, null)
                }
            } else {
                runCatching {
                    context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
                }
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
        for (rule in rules) {
            val category = runCatching {
                SmsCategory.valueOf(rule.targetCategory.uppercase())
            }.getOrDefault(SmsCategory.PERSONAL)
            val normalized = rule.senderPattern.trim()
            if (normalized.isEmpty()) continue
            val compositeKey = "ALL_NON_OTP:$normalized"
            dao.upsertRule(
                ScopedMoveRuleEntity(
                    ruleId = "restored_${normalized.hashCode().toUInt()}",
                    normalizedSender = normalized,
                    displaySender = normalized,
                    scope = RuleScope.ALL_NON_OTP.name,
                    targetCategory = category.name,
                    customFolderName = null,
                    normalizedTemplateHash = "",
                    scopedCompositeKey = compositeKey,
                    intentLabelsCsv = "",
                    createdAtEpochMs = rule.updatedAtEpochMs,
                    updatedAtEpochMs = rule.updatedAtEpochMs,
                ),
            )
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
            val safeLast4 = tx.maskedAccountLast4.takeLast(4).takeIf { it.isNotBlank() }
            val major = tx.amountMinorUnits / 100L
            val minor = kotlin.math.abs(tx.amountMinorUnits % 100L)
            dao.insertIgnoreDuplicate(
                PassbookEntryEntity(
                    entryId = tx.id,
                    sourceMessageId = tx.sourceMessageFingerprint,
                    deduplicationKey = "${tx.institution}|${tx.timestampEpochMs}|${tx.amountMinorUnits}|${direction.name}",
                    senderHeader = tx.institution,
                    direction = direction.name,
                    amountPaise = tx.amountMinorUnits,
                    amountFormatted = "${tx.currency} $major.${"%02d".format(minor)}",
                    currency = tx.currency,
                    accountOrCardLast4 = safeLast4,
                    merchantOrPayee = null,
                    availableBalancePaise = null,
                    referenceId = null,
                    ruleId = "backup_restore",
                    timestampEpochMs = tx.timestampEpochMs,
                ),
            )
        }
    }

    companion object {
        private const val REMINDERS_PREFS_NAME = "privatesms_backup_reminders_store"
        private const val KEY_REMINDERS_JSON = "restored_reminders_json"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun loadStoredReminders(context: Context): List<ReminderRecord> {
            val prefs = context.getSharedPreferences(REMINDERS_PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_REMINDERS_JSON, null) ?: return emptyList()
            return runCatching { json.decodeFromString<List<ReminderRecord>>(raw) }.getOrDefault(emptyList())
        }
    }
}
