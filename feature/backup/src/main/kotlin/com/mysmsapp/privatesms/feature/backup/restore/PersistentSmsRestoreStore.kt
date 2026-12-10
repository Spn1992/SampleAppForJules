package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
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
 * [TelephonyAccessGuard]) and the encrypted SQLCipher [PrivateSmsDatabase].
 *
 * Inserts missing SMS rows, updates explicitly confirmed conflict rows by `providerMessageId`,
 * upserts scoped sender rules, and persists Passbook finance entries with duplicate protection.
 */
class PersistentSmsRestoreStore(
    private val context: Context,
    private val telephonyAccessGuard: TelephonyAccessGuard,
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val logger: PrivacySafeLogger = PrivacySafeLogger(),
) : SmsRestoreStore {

    override fun currentMessages(): List<SmsMessageRecord> {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            return emptyList()
        }
        return try {
            readTelephonySmsMessages()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            logger.warn(event = "restore_sms_skipped_not_default_role")
            return
        }

        val existing = currentMessages()
        val existingFingerprints = existing
            .map { MessageDeduplicator.messageFingerprint(it) }
            .toMutableSet()
        val existingByProviderId = existing
            .mapNotNull { record -> record.providerMessageId?.let { it to record } }
            .toMap()

        var inserted = 0
        var updated = 0

        for (record in messages) {
            val fp = MessageDeduplicator.messageFingerprint(record)
            if (fp in existingFingerprints) {
                continue
            }

            val values = toSmsContentValues(record)
            val providerId = record.providerMessageId
            if (providerId != null && providerId in existingByProviderId) {
                val updateUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)
                val rowsUpdated = runCatching {
                    context.contentResolver.update(updateUri, values, null, null)
                }.getOrDefault(0)
                if (rowsUpdated > 0) {
                    updated++
                    existingFingerprints.add(fp)
                    continue
                }
            }

            val insertedUri = runCatching {
                context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
            }.getOrNull()
            if (insertedUri != null) {
                inserted++
                existingFingerprints.add(fp)
            }
        }

        logger.info(
            event = "restore_telephony_persisted",
            attributes = mapOf(
                "insertedCount" to inserted.toString(),
                "rotatedCount" to updated.toString(),
            ),
        )
    }

    override fun currentSenderRules(): List<SenderRuleRecord> {
        val db = databaseProvider.get()
        return runBlocking(Dispatchers.IO) {
            db.scopedMoveRuleDao().getAllRules().map { entity ->
                SenderRuleRecord(
                    senderPattern = entity.normalizedSender,
                    targetCategory = entity.targetCategory,
                    updatedAtEpochMs = entity.updatedAtEpochMs,
                )
            }
        }
    }

    override fun replaceSenderRules(rules: List<SenderRuleRecord>) {
        val db = databaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.scopedMoveRuleDao()
            val existingBySender = dao.getAllRules().associateBy { it.normalizedSender }
            for (rule in rules) {
                val normalized = rule.senderPattern.trim()
                if (normalized.isEmpty()) continue
                val existing = existingBySender[normalized]
                val resolvedCategory = parseCategory(rule.targetCategory)
                val entity = if (existing != null) {
                    existing.copy(
                        targetCategory = resolvedCategory.name,
                        updatedAtEpochMs = maxOf(existing.updatedAtEpochMs, rule.updatedAtEpochMs),
                    )
                } else {
                    ScopedMoveRuleEntity(
                        ruleId = "restored_${normalized.hashCode().toUInt()}",
                        normalizedSender = normalized,
                        displaySender = normalized,
                        scope = RuleScope.ALL_NON_OTP.name,
                        targetCategory = resolvedCategory.name,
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
    }

    override fun currentReminders(): List<ReminderRecord> = loadStoredReminders(context)

    override fun replaceReminders(reminders: List<ReminderRecord>) {
        val prefs = context.getSharedPreferences(REMINDERS_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_REMINDERS_JSON, json.encodeToString(reminders)).apply()
    }

    override fun currentFinanceTransactions(): List<FinanceTransactionRecord> {
        val db = databaseProvider.get()
        return runBlocking(Dispatchers.IO) {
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
                )
            }
        }
    }

    override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        val db = databaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.passbookDao()
            val parentSmsMeta = mutableListOf<SmsMessageMetaEntity>()
            val entities = mutableListOf<FinancialTransactionEntity>()
            for (tx in transactions) {
                val safeLast4 = tx.maskedAccountLast4
                    .filter { it.isDigit() }
                    .takeLast(4)
                    .padStart(4, '0')
                val sourceId = tx.sourceMessageFingerprint.ifBlank { tx.id }
                val normalizedInst = tx.institution.trim().ifBlank { "UNKNOWN" }
                parentSmsMeta += SmsMessageMetaEntity(
                    smsId = sourceId,
                    senderAddress = normalizedInst,
                    previewBody = "",
                    timestampEpochMillis = tx.timestampEpochMs,
                    simSlot = 1,
                    category = SmsCategory.TRANSACTIONS.name,
                    createdAt = tx.timestampEpochMs,
                    updatedAt = tx.timestampEpochMs,
                )
                entities += FinancialTransactionEntity(
                    id = tx.id,
                    sourceSmsId = sourceId,
                    pairedSourceSmsId = null,
                    accountId = "${normalizedInst.lowercase(Locale.ROOT)}_$safeLast4",
                    counterpartyAccountId = null,
                    institution = normalizedInst,
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = safeLast4,
                    counterpartyLast4 = null,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = null,
                    merchantRaw = normalizedInst,
                    merchantNormalized = normalizedInst.lowercase(Locale.ROOT),
                    merchantDisplayName = normalizedInst,
                    amountPaise = tx.amountMinorUnits,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = tx.timestampEpochMs,
                    paymentRail = PaymentRail.UPI,
                    direction = if (tx.isCredit) {
                        TransactionDirection.CREDIT
                    } else {
                        TransactionDirection.DEBIT
                    },
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = null,
                    confidence = 1.0f,
                    userOverridden = false,
                    createdAt = tx.timestampEpochMs,
                    updatedAt = tx.timestampEpochMs,
                )
            }
            if (parentSmsMeta.isNotEmpty()) {
                dao.insertSmsMessagesIgnore(parentSmsMeta)
            }
            if (entities.isNotEmpty()) {
                dao.upsertTransactions(entities)
            }
        }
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

    private fun toSmsContentValues(record: SmsMessageRecord): ContentValues = ContentValues().apply {
        put(Telephony.Sms.ADDRESS, record.address)
        put(Telephony.Sms.BODY, record.body)
        put(Telephony.Sms.DATE, record.timestampEpochMs)
        put(Telephony.Sms.DATE_SENT, record.timestampEpochMs)
        put(
            Telephony.Sms.TYPE,
            if (record.isIncoming) Telephony.Sms.MESSAGE_TYPE_INBOX else Telephony.Sms.MESSAGE_TYPE_SENT,
        )
        put(Telephony.Sms.READ, 1)
        put(Telephony.Sms.SEEN, 1)
        put(Telephony.Sms.LOCKED, if (record.isStarred) 1 else 0)
        put(Telephony.Sms.SUBSCRIPTION_ID, record.simSlot)
    }

    private fun parseCategory(raw: String): SmsCategory {
        return SmsCategory.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: SmsCategory.PERSONAL
    }

    companion object {
        private const val REMINDERS_PREFS_NAME = "privatesms_backup_reminders_store"
        private const val KEY_REMINDERS_JSON = "restored_reminders_json"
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
