package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Production [SmsRestoreStore] that persists merged SMS rows into [Telephony.Sms] when the app
 * holds the default SMS role, and persists classification audits, reminders, sender rules, and
 * finance passbook records into the SQLCipher-encrypted [PrivateSmsDatabase].
 */
@Singleton
class PersistentSmsRestoreStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val databaseProvider: Provider<PrivateSmsDatabase>,
    private val smsRoleController: SmsRoleController,
    private val logger: PrivacySafeLogger = PrivacySafeLogger(),
) : SmsRestoreStore {

    override fun canWriteSmsToDevice(): Boolean = smsRoleController.isSmsRoleHeld()

    override fun currentMessages(): List<SmsMessageRecord> {
        return try {
            readTelephonySmsMessages()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    override fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        mergeSmsBatch(messages, ConflictResolutionPolicy.KEEP_EXISTING)
    }

    override fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats {
        if (!smsRoleController.isSmsRoleHeld()) {
            logger.warn(event = "restore_sms_skipped_not_default_role")
            return SmsBatchMergeStats()
        }

        val existing = currentMessages()
        val existingByFingerprint = existing
            .associateBy { MessageDeduplicator.messageFingerprint(it) }
            .toMutableMap()
        val existingBySlot = existing
            .associateBy { MessageDeduplicator.slotIdentityKey(it) }
            .toMutableMap()

        var insertedCount = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0
        val metadataLinksToPersist = mutableListOf<Pair<Long, SmsMessageRecord>>()

        for (incoming in batch) {
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            val exactExisting = existingByFingerprint[fp]
            if (exactExisting != null) {
                duplicatesSkipped++
                val existingLocalId = exactExisting.providerMessageId
                if (existingLocalId != null && hasRestorableClassificationMetadata(incoming)) {
                    metadataLinksToPersist += existingLocalId to incoming
                }
                continue
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
            val conflictingExisting = existingBySlot[slotKey]
            if (conflictingExisting != null) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val insertedUri = runCatching {
                        context.contentResolver.insert(Telephony.Sms.CONTENT_URI, toSmsContentValues(incoming))
                    }.getOrNull()
                    if (insertedUri != null) {
                        insertedCount++
                        conflictsOverwritten++
                        val newLocalId = parseInsertedId(insertedUri)
                        val persisted = incoming.copy(providerMessageId = newLocalId)
                        existingByFingerprint[fp] = persisted
                        existingBySlot[slotKey] = persisted
                        if (newLocalId != null && hasRestorableClassificationMetadata(incoming)) {
                            metadataLinksToPersist += newLocalId to incoming
                        }
                    }
                } else {
                    conflictsPreserved++
                }
                continue
            }

            val insertedUri = runCatching {
                context.contentResolver.insert(Telephony.Sms.CONTENT_URI, toSmsContentValues(incoming))
            }.getOrNull()
            if (insertedUri != null) {
                insertedCount++
                val newLocalId = parseInsertedId(insertedUri)
                val persisted = incoming.copy(providerMessageId = newLocalId)
                existingByFingerprint[fp] = persisted
                existingBySlot[slotKey] = persisted
                if (newLocalId != null && hasRestorableClassificationMetadata(incoming)) {
                    metadataLinksToPersist += newLocalId to incoming
                }
            }
        }

        if (metadataLinksToPersist.isNotEmpty()) {
            persistClassificationMetadata(metadataLinksToPersist)
        }

        logger.info(
            event = "restore_telephony_persisted",
            attributes = mapOf(
                "insertedCount" to insertedCount.toString(),
                "duplicatesSkipped" to duplicatesSkipped.toString(),
            ),
        )

        return SmsBatchMergeStats(
            inserted = insertedCount,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = conflictsPreserved,
            conflictsOverwritten = conflictsOverwritten,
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

    override fun currentReminders(): List<ReminderRecord> {
        val db = databaseProvider.get()
        return runBlocking(Dispatchers.IO) {
            db.reminderDao().getAllReminders().map { entity ->
                ReminderRecord(
                    id = entity.reminderId,
                    title = entity.title,
                    dueEpochMs = entity.eventEpochMillis,
                    amountMinorUnits = entity.amountPaise,
                    sourceMessageFingerprint = entity.referenceCode,
                )
            }
        }
    }

    override fun replaceReminders(reminders: List<ReminderRecord>) {
        val db = databaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.reminderDao()
            val existingById = dao.getAllReminders().associateBy { it.reminderId }
            val entities = reminders.map { record ->
                val existing = existingById[record.id]
                if (existing != null) {
                    existing.copy(
                        title = record.title,
                        eventEpochMillis = record.dueEpochMs,
                        amountPaise = record.amountMinorUnits,
                        referenceCode = record.sourceMessageFingerprint ?: existing.referenceCode,
                        updatedAtEpochMillis = maxOf(existing.updatedAtEpochMillis, record.dueEpochMs),
                    )
                } else {
                    ReminderEntity(
                        reminderId = record.id,
                        sourceMessageId = null,
                        reminderType = ReminderType.BILL.name,
                        title = record.title,
                        providerName = null,
                        eventEpochMillis = record.dueEpochMs,
                        amountPaise = record.amountMinorUnits,
                        referenceCode = record.sourceMessageFingerprint,
                        status = ReminderStatus.ACTIVE.name,
                        recurrenceRule = null,
                        createdAtEpochMillis = record.dueEpochMs,
                        updatedAtEpochMillis = record.dueEpochMs,
                    )
                }
            }
            if (entities.isNotEmpty()) {
                dao.upsertAll(entities)
            }
        }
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
                    merchantOrPayee = entity.merchantDisplayName.ifBlank { entity.merchantRaw }.ifBlank { null },
                    availableBalancePaise = entity.reportedBalanceAfterPaise,
                    referenceId = entity.rrn ?: entity.umnOrMandateRef,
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
                val resolvedMerchant = tx.merchantOrPayee?.trim()?.ifBlank { null } ?: normalizedInst
                val resolvedRef = tx.referenceId?.trim()?.ifBlank { null }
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
                    rrn = resolvedRef,
                    merchantRaw = resolvedMerchant,
                    merchantNormalized = resolvedMerchant.lowercase(Locale.ROOT),
                    merchantDisplayName = resolvedMerchant,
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
                    reportedBalanceAfterPaise = tx.availableBalancePaise,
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

    private fun hasRestorableClassificationMetadata(record: SmsMessageRecord): Boolean {
        val trimmedCategory = record.category.trim()
        val hasNonDefaultCategory = trimmedCategory.isNotEmpty() &&
            !trimmedCategory.equals("Personal", ignoreCase = true)
        return hasNonDefaultCategory || record.labels.any { it.isNotBlank() }
    }

    private fun persistClassificationMetadata(links: List<Pair<Long, SmsMessageRecord>>) {
        val db = databaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.classificationAuditDao()
            val audits = links.map { (localId, record) ->
                val messageIdKey = localId.toString()
                val existing = dao.getByMessageId(messageIdKey)
                val existingLabels = existing?.labelsCsv
                    ?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
                val incomingLabels = record.labels
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val mergedLabelsCsv = (existingLabels + incomingLabels)
                    .distinct()
                    .sorted()
                    .joinToString(",")
                val incomingCategory = resolveRestoredCategory(record.category)
                val mergedCategory = if (
                    existing != null &&
                    !existing.category.equals(SmsCategory.PERSONAL.name, ignoreCase = true)
                ) {
                    existing.category
                } else {
                    incomingCategory
                }

                if (existing != null) {
                    existing.copy(
                        category = mergedCategory,
                        labelsCsv = mergedLabelsCsv,
                        visibleInAllMessages = true,
                    )
                } else {
                    ClassificationAuditEntity(
                        messageId = messageIdKey,
                        category = mergedCategory,
                        customFolderName = null,
                        labelsCsv = mergedLabelsCsv,
                        transactionScore = 0.0,
                        promotionScore = 0.0,
                        confidence = 1.0,
                        traiSuffix = "NONE",
                        traiPriorWeight = 0.0,
                        winningRuleId = RESTORE_RULE_ID,
                        rulePackVersion = RESTORE_RULE_ID,
                        normalizedTemplateHash = "",
                        phishingFlagged = false,
                        passbookEligible = false,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = record.timestampEpochMs,
                    )
                }
            }
            if (audits.isNotEmpty()) {
                dao.upsertAll(audits)
            }
        }
    }

    private fun resolveRestoredCategory(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return SmsCategory.PERSONAL.name
        val matched = SmsCategory.entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        return matched?.name ?: trimmed
    }

    private fun parseInsertedId(uri: android.net.Uri): Long? =
        runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0L }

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
                    messageType != Telephony.Sms.MESSAGE_TYPE_FAILED &&
                    messageType != Telephony.Sms.MESSAGE_TYPE_DRAFT
                val subId = c.getIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, 1)
                val locked = c.getIntOrDefault(Telephony.Sms.LOCKED, 0) != 0
                val isRead = c.getIntOrDefault(Telephony.Sms.READ, 1) != 0
                val isSeen = c.getIntOrDefault(Telephony.Sms.SEEN, 1) != 0

                results += SmsMessageRecord(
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

    private fun toSmsContentValues(record: SmsMessageRecord): ContentValues = ContentValues().apply {
        put(Telephony.Sms.ADDRESS, record.address)
        put(Telephony.Sms.BODY, record.body)
        put(Telephony.Sms.DATE, record.timestampEpochMs)
        put(Telephony.Sms.DATE_SENT, record.timestampEpochMs)
        put(Telephony.Sms.TYPE, MessageDeduplicator.resolvedMessageType(record))
        put(Telephony.Sms.READ, if (record.isRead) 1 else 0)
        put(Telephony.Sms.SEEN, if (record.isSeen) 1 else 0)
        put(Telephony.Sms.LOCKED, if (record.isStarred) 1 else 0)
        put(Telephony.Sms.SUBSCRIPTION_ID, record.simSlot)
    }

    private fun parseCategory(raw: String): SmsCategory {
        return SmsCategory.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: SmsCategory.PERSONAL
    }

    companion object {
        private const val RESTORE_RULE_ID = "backup_restore_v1"

        private val SMS_PROJECTION = arrayOf(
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
