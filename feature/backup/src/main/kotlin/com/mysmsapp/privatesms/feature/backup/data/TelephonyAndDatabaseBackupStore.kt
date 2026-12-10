package com.mysmsapp.privatesms.feature.backup.data

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

interface BackupPayloadProvider {
    fun collectPayload(nowEpochMs: Long): BackupPayload
}

/**
 * Shared reader/writer over Android's `Telephony.Sms` content provider.
 */
internal object TelephonySmsTableAccess {
    fun readAllSmsMessages(
        contentResolver: ContentResolver,
        auditByMessageId: Map<String, ClassificationAuditEntity> = emptyMap(),
        overrideCategoryByMessageId: Map<String, String> = emptyMap(),
    ): List<SmsMessageRecord> {
        val projection = buildList {
            add(BaseColumns._ID)
            add(Telephony.Sms.ADDRESS)
            add(Telephony.Sms.DATE)
            add(Telephony.Sms.BODY)
            add(Telephony.Sms.TYPE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                add(Telephony.Sms.SUBSCRIPTION_ID)
            }
        }.toTypedArray()

        val results = mutableListOf<SmsMessageRecord>()
        val cursor: Cursor = try {
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} ASC",
            ) ?: return emptyList()
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }

        cursor.use { c ->
            val idIdx = c.getColumnIndex(BaseColumns._ID)
            val addrIdx = c.getColumnIndex(Telephony.Sms.ADDRESS)
            val dateIdx = c.getColumnIndex(Telephony.Sms.DATE)
            val bodyIdx = c.getColumnIndex(Telephony.Sms.BODY)
            val typeIdx = c.getColumnIndex(Telephony.Sms.TYPE)
            val subIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                c.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
            } else {
                -1
            }

            while (c.moveToNext()) {
                val providerId = if (idIdx >= 0 && !c.isNull(idIdx)) c.getLong(idIdx) else null
                val address = if (addrIdx >= 0) c.getString(addrIdx).orEmpty() else ""
                val timestamp = if (dateIdx >= 0) c.getLong(dateIdx) else 0L
                val body = if (bodyIdx >= 0) c.getString(bodyIdx).orEmpty() else ""
                val type = if (typeIdx >= 0) c.getInt(typeIdx) else Telephony.Sms.MESSAGE_TYPE_INBOX
                val simSlot = if (subIdx >= 0 && !c.isNull(subIdx)) c.getInt(subIdx) else 1

                val msgKey = providerId?.toString()
                val audit = msgKey?.let { auditByMessageId[it] }
                val category = msgKey?.let { overrideCategoryByMessageId[it] }
                    ?: audit?.category
                    ?: "Personal"
                val labels = audit?.labelsCsv
                    ?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()

                results += SmsMessageRecord(
                    address = address,
                    timestampEpochMs = timestamp,
                    body = body,
                    isIncoming = type == Telephony.Sms.MESSAGE_TYPE_INBOX,
                    simSlot = simSlot,
                    category = category,
                    labels = labels,
                    providerMessageId = providerId,
                )
            }
        }
        return results
    }
}

/**
 * Collects real SMS records from `Telephony.Sms` and SQLCipher metadata (scoped move rules,
 * single-message overrides, classification audit metadata, and passbook entries) from [PrivateSmsDatabase].
 */
@Singleton
class TelephonyAndDatabaseBackupPayloadProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val databaseLazy: Lazy<PrivateSmsDatabase>,
) : BackupPayloadProvider {

    constructor(
        context: Context,
        database: PrivateSmsDatabase,
    ) : this(
        context = context,
        databaseLazy = Lazy { database },
    )

    override fun collectPayload(nowEpochMs: Long): BackupPayload = runBlocking(Dispatchers.IO) {
        val db = runCatching { databaseLazy.get() }.getOrNull()

        val rules = db?.let {
            runCatching { it.scopedMoveRuleDao().getAllRules() }.getOrDefault(emptyList())
        }.orEmpty()
        val overrides = db?.let {
            runCatching { it.singleMessageOverrideDao().getAllOverrides() }.getOrDefault(emptyList())
        }.orEmpty()
        val audits = db?.let {
            runCatching { it.classificationAuditDao().getAllReachableInAllMessages() }.getOrDefault(emptyList())
        }.orEmpty()
        val passbookEntries = db?.let {
            runCatching { it.passbookDao().getTransactionsSnapshot() }.getOrDefault(emptyList())
        }.orEmpty()

        val auditById = audits.associateBy { it.messageId }
        val overrideCategoryById = overrides.associate { it.messageId to it.targetCategory }

        val smsMessages = TelephonySmsTableAccess.readAllSmsMessages(
            contentResolver = context.contentResolver,
            auditByMessageId = auditById,
            overrideCategoryByMessageId = overrideCategoryById,
        )

        val senderRuleRecords = rules.map { rule ->
            SenderRuleRecord(
                senderPattern = rule.normalizedSender,
                targetCategory = rule.targetCategory,
                updatedAtEpochMs = rule.updatedAtEpochMs,
            )
        }

        val financeRecords = passbookEntries.map { entry ->
            FinanceTransactionRecord(
                id = entry.id,
                institution = entry.institution,
                isCredit = entry.direction == TransactionDirection.CREDIT,
                amountMinorUnits = entry.amountPaise,
                currency = "INR",
                maskedAccountLast4 = entry.last4,
                timestampEpochMs = entry.occurredAtEpochMillis,
                sourceMessageFingerprint = entry.sourceSmsId,
            )
        }

        BackupPayload(
            createdAtEpochMs = nowEpochMs,
            messages = smsMessages,
            senderRules = senderRuleRecords,
            financeTransactions = financeRecords,
        )
    }
}

/**
 * Persistent [SmsRestoreStore] backed by Android's `Telephony.Sms` provider and SQLCipher [PrivateSmsDatabase].
 */
@Singleton
class PersistentSmsRestoreStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val databaseLazy: Lazy<PrivateSmsDatabase>,
) : SmsRestoreStore {

    constructor(
        context: Context,
        database: PrivateSmsDatabase,
    ) : this(
        context = context,
        databaseLazy = Lazy { database },
    )

    private val remindersLock = Any()
    private val restoredReminders = mutableListOf<ReminderRecord>()

    override fun currentMessages(): List<SmsMessageRecord> {
        return TelephonySmsTableAccess.readAllSmsMessages(context.contentResolver)
    }

    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        val resolver = context.contentResolver
        val existing = currentMessages()
        val existingByFingerprint = existing.associateBy { MessageDeduplicator.messageFingerprint(it) }
        val existingBySlot = existing.associateBy { MessageDeduplicator.slotIdentityKey(it) }

        for (record in messages) {
            val fp = MessageDeduplicator.messageFingerprint(record)
            if (fp in existingByFingerprint) {
                continue
            }
            val messageType = if (record.isIncoming) {
                Telephony.Sms.MESSAGE_TYPE_INBOX
            } else {
                Telephony.Sms.MESSAGE_TYPE_SENT
            }
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, record.address)
                put(Telephony.Sms.DATE, record.timestampEpochMs)
                put(Telephony.Sms.BODY, record.body)
                put(Telephony.Sms.TYPE, messageType)
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.SEEN, 1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                    put(Telephony.Sms.SUBSCRIPTION_ID, record.simSlot)
                }
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(record)
            val conflicting = existingBySlot[slotKey]
            runCatching {
                if (conflicting?.providerMessageId != null) {
                    resolver.update(
                        Telephony.Sms.CONTENT_URI,
                        values,
                        "${BaseColumns._ID} = ?",
                        arrayOf(conflicting.providerMessageId.toString()),
                    )
                } else {
                    resolver.insert(Telephony.Sms.CONTENT_URI, values)
                }
            }
        }
    }

    override fun currentSenderRules(): List<SenderRuleRecord> = runBlocking(Dispatchers.IO) {
        val db = runCatching { databaseLazy.get() }.getOrNull() ?: return@runBlocking emptyList()
        runCatching {
            db.scopedMoveRuleDao().getAllRules().map { entity ->
                SenderRuleRecord(
                    senderPattern = entity.normalizedSender,
                    targetCategory = entity.targetCategory,
                    updatedAtEpochMs = entity.updatedAtEpochMs,
                )
            }
        }.getOrDefault(emptyList())
    }

    override fun replaceSenderRules(rules: List<SenderRuleRecord>) = runBlocking(Dispatchers.IO) {
        val db = runCatching { databaseLazy.get() }.getOrNull() ?: return@runBlocking
        val dao = db.scopedMoveRuleDao()
        for (rule in rules) {
            val category = parseCategoryOrDefault(rule.targetCategory)
            val normalizedSender = rule.senderPattern.trim().uppercase(Locale.ROOT)
            if (normalizedSender.isEmpty()) continue
            val model = ScopedMoveRule(
                ruleId = "restored_${normalizedSender.hashCode().toUInt()}",
                normalizedSender = normalizedSender,
                displaySender = rule.senderPattern,
                scope = RuleScope.ALL_NON_OTP,
                targetCategory = category,
                customFolderName = null,
                normalizedTemplateHash = "",
                intentLabels = emptySet(),
                createdAtEpochMs = rule.updatedAtEpochMs,
                updatedAtEpochMs = rule.updatedAtEpochMs,
            )
            runCatching {
                dao.upsertRule(ScopedMoveRuleEntity.fromModel(model))
            }
        }
    }

    override fun currentReminders(): List<ReminderRecord> = synchronized(remindersLock) {
        restoredReminders.toList()
    }

    override fun replaceReminders(reminders: List<ReminderRecord>) {
        synchronized(remindersLock) {
            restoredReminders.clear()
            restoredReminders.addAll(reminders)
        }
    }

    override fun currentFinanceTransactions(): List<FinanceTransactionRecord> = runBlocking(Dispatchers.IO) {
        val db = runCatching { databaseLazy.get() }.getOrNull() ?: return@runBlocking emptyList()
        runCatching {
            db.passbookDao().getTransactionsSnapshot().map { entry ->
                FinanceTransactionRecord(
                    id = entry.id,
                    institution = entry.institution,
                    isCredit = entry.direction == TransactionDirection.CREDIT,
                    amountMinorUnits = entry.amountPaise,
                    currency = "INR",
                    maskedAccountLast4 = entry.last4,
                    timestampEpochMs = entry.occurredAtEpochMillis,
                    sourceMessageFingerprint = entry.sourceSmsId,
                )
            }
        }.getOrDefault(emptyList())
    }

    override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        runBlocking(Dispatchers.IO) {
            val db = runCatching { databaseLazy.get() }.getOrNull() ?: return@runBlocking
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
            runCatching {
                if (parentSmsMeta.isNotEmpty()) {
                    dao.insertSmsMessagesIgnore(parentSmsMeta)
                }
                if (entities.isNotEmpty()) {
                    dao.upsertTransactions(entities)
                }
            }
        }
    }

    private fun parseCategoryOrDefault(raw: String): SmsCategory {
        return SmsCategory.entries.firstOrNull {
            it.name.equals(raw, ignoreCase = true)
        } ?: SmsCategory.PERSONAL
    }
}
