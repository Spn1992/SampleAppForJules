package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookDatabase
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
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
import com.mysmsapp.privatesms.core.model.UserTransactionOverrideRecord
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Production [SmsRestoreStore] that persists merged SMS rows into [Telephony.Sms] when the app
 * holds the default SMS role, persists sender rules into [PrivateSmsDatabase], and persists
 * finance passbook transactions and user overrides into [PassbookDatabase].
 */
@Singleton
class PersistentSmsRestoreStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val privateSmsDatabaseProvider: Provider<PrivateSmsDatabase>,
    private val passbookDatabaseProvider: Provider<PassbookDatabase>,
    private val smsRoleController: SmsRoleController,
    private val logger: PrivacySafeLogger,
) : SmsRestoreStore {

    private val remindersLock = Any()
    private val persistedReminders = mutableListOf<ReminderRecord>()

    override fun currentMessages(): List<SmsMessageRecord> {
        return try {
            readTelephonySmsMessages()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        if (!smsRoleController.isSmsRoleHeld()) {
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

            val insertedUri = context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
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
        val db = privateSmsDatabaseProvider.get()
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
        val db = privateSmsDatabaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.scopedMoveRuleDao()
            val existingBySender = dao.getAllRules().associateBy { it.normalizedSender }
            for (rule in rules) {
                val existing = existingBySender[rule.senderPattern]
                val resolvedCategory = parseCategory(rule.targetCategory)
                val entity = if (existing != null) {
                    existing.copy(
                        targetCategory = resolvedCategory.name,
                        updatedAtEpochMs = maxOf(existing.updatedAtEpochMs, rule.updatedAtEpochMs),
                    )
                } else {
                    ScopedMoveRuleEntity(
                        ruleId = "restored_${rule.senderPattern}",
                        normalizedSender = rule.senderPattern,
                        displaySender = rule.senderPattern,
                        scope = RuleScope.ALL_NON_OTP.name,
                        targetCategory = resolvedCategory.name,
                        customFolderName = null,
                        normalizedTemplateHash = "",
                        scopedCompositeKey = "ALL_NON_OTP:${rule.senderPattern}",
                        intentLabelsCsv = "",
                        createdAtEpochMs = rule.updatedAtEpochMs,
                        updatedAtEpochMs = rule.updatedAtEpochMs,
                    )
                }
                dao.upsertRule(entity)
            }
        }
    }

    override fun currentReminders(): List<ReminderRecord> = synchronized(remindersLock) {
        persistedReminders.toList()
    }

    override fun replaceReminders(reminders: List<ReminderRecord>) {
        synchronized(remindersLock) {
            persistedReminders.clear()
            persistedReminders.addAll(reminders)
        }
    }

    override fun currentFinanceTransactions(): List<FinanceTransactionRecord> {
        val db = passbookDatabaseProvider.get()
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
        if (transactions.isEmpty()) return
        val db = passbookDatabaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.passbookDao()
            val existingSmsIds = dao.getMessagesSnapshot().map { it.smsId }.toSet()
            val missingSmsMeta = mutableListOf<SmsMessageMetaEntity>()
            val entities = transactions.map { tx ->
                val digits = tx.maskedAccountLast4.filter { it.isDigit() }
                val safeLast4 = if (digits.length >= 4) digits.takeLast(4) else "0000"
                val sourceId = tx.sourceMessageFingerprint.ifBlank { tx.id }
                if (sourceId !in existingSmsIds && missingSmsMeta.none { it.smsId == sourceId }) {
                    missingSmsMeta += SmsMessageMetaEntity(
                        smsId = sourceId,
                        senderAddress = tx.institution.ifBlank { "BANK" },
                        previewBody = "",
                        timestampEpochMillis = tx.timestampEpochMs,
                        simSlot = 1,
                        category = "Transactions",
                        createdAt = tx.timestampEpochMs,
                        updatedAt = tx.timestampEpochMs,
                    )
                }
                val institutionName = tx.institution.ifBlank { "Unknown" }
                FinancialTransactionEntity(
                    id = tx.id,
                    sourceSmsId = sourceId,
                    pairedSourceSmsId = null,
                    accountId = "${institutionName.lowercase()}_$safeLast4",
                    counterpartyAccountId = null,
                    institution = institutionName,
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = safeLast4,
                    counterpartyLast4 = null,
                    state = if (tx.isCredit) {
                        FinancialTransactionState.INTERNAL_TRANSFER
                    } else {
                        FinancialTransactionState.POSTED_EXPENSE
                    },
                    mandateStatus = MandateLifecycleStatus.NONE,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = null,
                    merchantRaw = institutionName,
                    merchantNormalized = institutionName.lowercase(),
                    merchantDisplayName = institutionName,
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
            if (missingSmsMeta.isNotEmpty()) {
                dao.upsertSmsMessages(missingSmsMeta)
            }
            dao.upsertTransactions(entities)
        }
    }

    override fun currentTransactionOverrides(): List<UserTransactionOverrideRecord> {
        val db = passbookDatabaseProvider.get()
        return runBlocking(Dispatchers.IO) {
            db.passbookDao().getOverridesSnapshot().map { entity ->
                UserTransactionOverrideRecord(
                    transactionId = entity.transactionId,
                    overriddenState = entity.overriddenState?.name,
                    overriddenMerchantName = entity.overriddenMerchantName,
                    updatedAtEpochMs = entity.updatedAtEpochMillis,
                )
            }
        }
    }

    override fun replaceTransactionOverrides(overrides: List<UserTransactionOverrideRecord>) {
        if (overrides.isEmpty()) return
        val db = passbookDatabaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val entities = overrides.map { record ->
                UserTransactionOverrideEntity(
                    transactionId = record.transactionId,
                    overriddenState = record.overriddenState?.let { stateName ->
                        runCatching { FinancialTransactionState.valueOf(stateName) }.getOrNull()
                    },
                    overriddenMerchantName = record.overriddenMerchantName,
                    updatedAtEpochMillis = record.updatedAtEpochMs,
                )
            }
            db.passbookDao().upsertUserOverrides(entities)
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
