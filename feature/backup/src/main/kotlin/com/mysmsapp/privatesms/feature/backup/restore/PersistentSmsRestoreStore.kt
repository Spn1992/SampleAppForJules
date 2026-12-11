package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookDatabase
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderScheduleRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverrideRecord
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Production [SmsRestoreStore] that persists merged SMS rows into [Telephony.Sms] when the app
 * holds the default SMS role, persists classification audits, reminders, and sender rules into
 * [PrivateSmsDatabase], and persists finance passbook transactions and user overrides into
 * [PassbookDatabase].
 */
@Singleton
class PersistentSmsRestoreStore : SmsRestoreStore {
    private val context: Context
    private val privateSmsDatabaseProvider: Provider<PrivateSmsDatabase>
    private val passbookDatabaseProvider: Provider<PassbookDatabase>
    private val smsRoleController: SmsRoleController
    private val logger: PrivacySafeLogger
    private val scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>?

    @Inject
    constructor(
        @ApplicationContext context: Context,
        privateSmsDatabaseProvider: Provider<PrivateSmsDatabase>,
        passbookDatabaseProvider: Provider<PassbookDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
    ) {
        this.context = context
        this.privateSmsDatabaseProvider = privateSmsDatabaseProvider
        this.passbookDatabaseProvider = passbookDatabaseProvider
        this.smsRoleController = smsRoleController
        this.logger = logger
        this.scheduleCoordinatorProvider = scheduleCoordinatorProvider
    }

    constructor(
        context: Context,
        privateSmsDatabaseProvider: Provider<PrivateSmsDatabase>,
        passbookDatabaseProvider: Provider<PassbookDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
    ) {
        this.context = context
        this.privateSmsDatabaseProvider = privateSmsDatabaseProvider
        this.passbookDatabaseProvider = passbookDatabaseProvider
        this.smsRoleController = smsRoleController
        this.logger = logger
        this.scheduleCoordinatorProvider = null
    }

    private class SmsRestoreSessionIndex(
        val providerIdByFingerprint: MutableMap<String, Long?>,
        val providerIdBySlot: MutableMap<String, Long?>,
        val fingerprintBySlot: MutableMap<String, String>,
    )

    private val sessionLock = Any()

    @Volatile
    private var sessionActive: Boolean = false

    @Volatile
    private var sessionIndex: SmsRestoreSessionIndex? = null

    override fun canWriteSmsToDevice(): Boolean = smsRoleController.isSmsRoleHeld()

    override fun beginRestoreSession() {
        synchronized(sessionLock) {
            sessionActive = true
            sessionIndex = null
        }
    }

    override fun endRestoreSession() {
        synchronized(sessionLock) {
            sessionActive = false
            sessionIndex = null
        }
    }

    override fun hasSmsConflict(record: SmsMessageRecord): Boolean {
        val index = getOrCreateSessionIndex()
        val fp = MessageDeduplicator.messageFingerprint(record)
        if (index.providerIdByFingerprint.containsKey(fp)) {
            return false
        }
        val slotKey = MessageDeduplicator.slotIdentityKey(record)
        return index.providerIdBySlot.containsKey(slotKey)
    }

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

        val index = getOrCreateSessionIndex()
        var insertedCount = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0
        val metadataLinksToPersist = mutableListOf<Pair<Long, SmsMessageRecord>>()

        for (incoming in batch) {
            val fp = MessageDeduplicator.messageFingerprint(incoming)
            if (index.providerIdByFingerprint.containsKey(fp)) {
                duplicatesSkipped++
                val existingLocalId = index.providerIdByFingerprint[fp]
                if (existingLocalId != null && hasRestorableClassificationMetadata(incoming)) {
                    metadataLinksToPersist += existingLocalId to incoming
                }
                continue
            }

            val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
            if (index.providerIdBySlot.containsKey(slotKey)) {
                if (conflictPolicy == ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
                    val existingId = index.providerIdBySlot[slotKey]
                    val oldFp = index.fingerprintBySlot[slotKey]
                    val overwrittenLocalId = overwriteConflictingRow(
                        existingId = existingId,
                        incoming = incoming,
                    )
                    if (overwrittenLocalId.succeeded) {
                        conflictsOverwritten++
                        if (oldFp != null) {
                            index.providerIdByFingerprint.remove(oldFp)
                        }
                        index.providerIdByFingerprint[fp] = overwrittenLocalId.providerMessageId
                        index.providerIdBySlot[slotKey] = overwrittenLocalId.providerMessageId
                        index.fingerprintBySlot[slotKey] = fp
                        val linkedId = overwrittenLocalId.providerMessageId
                        if (linkedId != null && hasRestorableClassificationMetadata(incoming)) {
                            metadataLinksToPersist += linkedId to incoming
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
                index.providerIdByFingerprint[fp] = newLocalId
                index.providerIdBySlot[slotKey] = newLocalId
                index.fingerprintBySlot[slotKey] = fp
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
                "conflictsOverwritten" to conflictsOverwritten.toString(),
            ),
        )

        return SmsBatchMergeStats(
            inserted = insertedCount,
            duplicatesSkipped = duplicatesSkipped,
            conflictsPreserved = conflictsPreserved,
            conflictsOverwritten = conflictsOverwritten,
        )
    }

    private data class OverwriteOutcome(
        val succeeded: Boolean,
        val providerMessageId: Long?,
    )

    private fun overwriteConflictingRow(
        existingId: Long?,
        incoming: SmsMessageRecord,
    ): OverwriteOutcome {
        val values = toSmsContentValues(incoming)
        if (existingId != null) {
            val targetUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, existingId)
            val updatedRows = runCatching {
                context.contentResolver.update(targetUri, values, null, null)
            }.getOrDefault(0)
            if (updatedRows > 0) {
                return OverwriteOutcome(succeeded = true, providerMessageId = existingId)
            }
            runCatching {
                context.contentResolver.delete(targetUri, null, null)
            }
        }
        val insertedUri = runCatching {
            context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
        }.getOrNull() ?: return OverwriteOutcome(succeeded = false, providerMessageId = null)
        return OverwriteOutcome(succeeded = true, providerMessageId = parseInsertedId(insertedUri))
    }

    private fun getOrCreateSessionIndex(): SmsRestoreSessionIndex = synchronized(sessionLock) {
        val cached = sessionIndex
        if (cached != null) {
            return cached
        }
        val existing = currentMessages()
        val byFingerprint = HashMap<String, Long?>(existing.size * 2)
        val bySlot = HashMap<String, Long?>(existing.size * 2)
        val fpBySlot = HashMap<String, String>(existing.size * 2)
        for (msg in existing) {
            val fp = MessageDeduplicator.messageFingerprint(msg)
            val slot = MessageDeduplicator.slotIdentityKey(msg)
            byFingerprint[fp] = msg.providerMessageId
            bySlot[slot] = msg.providerMessageId
            fpBySlot[slot] = fp
        }
        val built = SmsRestoreSessionIndex(
            providerIdByFingerprint = byFingerprint,
            providerIdBySlot = bySlot,
            fingerprintBySlot = fpBySlot,
        )
        if (sessionActive) {
            sessionIndex = built
        }
        built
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

    override fun currentReminders(): List<ReminderRecord> {
        val db = privateSmsDatabaseProvider.get()
        return runBlocking(Dispatchers.IO) {
            db.reminderScheduleDao()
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
                        schedules = bundle.schedules.map { sched ->
                            ReminderScheduleRecord(
                                scheduleId = sched.scheduleId,
                                triggerEpochMillis = sched.triggerEpochMillis,
                                firedAtEpochMillis = sched.firedAtEpochMillis,
                                snoozedUntilMillis = sched.snoozedUntilMillis,
                            )
                        },
                    )
                }
        }
    }

    override fun replaceReminders(reminders: List<ReminderRecord>) {
        if (reminders.isEmpty()) return
        val db = privateSmsDatabaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.reminderScheduleDao()
            val existingById = dao.observeAllRemindersWithSchedules()
                .first()
                .associateBy { it.reminder.reminderId }

            for (record in reminders) {
                val existingBundle = existingById[record.id]
                val existing = existingBundle?.reminder
                val resolvedType = parseReminderType(record.reminderType)
                val resolvedStatus = parseReminderStatus(record.status)
                val entity = if (existing != null) {
                    existing.copy(
                        reminderType = resolvedType.name,
                        title = record.title,
                        providerName = record.providerName ?: existing.providerName,
                        eventEpochMillis = record.dueEpochMs,
                        amountPaise = record.amountMinorUnits,
                        referenceCode = record.sourceMessageFingerprint ?: existing.referenceCode,
                        status = resolvedStatus.name,
                        recurrenceRule = record.recurrenceRule ?: existing.recurrenceRule,
                        updatedAtEpochMillis = maxOf(existing.updatedAtEpochMillis, record.dueEpochMs),
                    )
                } else {
                    ReminderEntity(
                        reminderId = record.id,
                        sourceMessageId = null,
                        reminderType = resolvedType.name,
                        title = record.title,
                        providerName = record.providerName,
                        eventEpochMillis = record.dueEpochMs,
                        amountPaise = record.amountMinorUnits,
                        referenceCode = record.sourceMessageFingerprint,
                        status = resolvedStatus.name,
                        recurrenceRule = record.recurrenceRule,
                        createdAtEpochMillis = record.dueEpochMs,
                        updatedAtEpochMillis = record.dueEpochMs,
                    )
                }
                dao.upsertReminder(entity)

                val existingSchedulesById = existingBundle?.schedules
                    ?.associateBy { it.scheduleId }
                    .orEmpty()

                if (record.schedules.isNotEmpty()) {
                    for (sched in record.schedules) {
                        val normalizedScheduleId = normalizeScheduleUuid(record.id, sched.scheduleId)
                        val existingSched = existingSchedulesById[normalizedScheduleId]
                            ?: existingSchedulesById[sched.scheduleId]
                        dao.upsertSchedule(
                            ReminderScheduleEntity(
                                scheduleId = normalizedScheduleId,
                                reminderId = record.id,
                                triggerEpochMillis = sched.triggerEpochMillis,
                                exactAlarmGranted = existingSched?.exactAlarmGranted ?: false,
                                firedAtEpochMillis = sched.firedAtEpochMillis,
                                firedInDirectBoot = existingSched?.firedInDirectBoot ?: false,
                                snoozedUntilMillis = sched.snoozedUntilMillis,
                                createdAtEpochMillis = existingSched?.createdAtEpochMillis ?: record.dueEpochMs,
                                updatedAtEpochMillis = maxOf(
                                    existingSched?.updatedAtEpochMillis ?: 0L,
                                    record.dueEpochMs,
                                ),
                            ),
                        )
                    }
                } else if (resolvedStatus == ReminderStatus.ACTIVE && existingSchedulesById.isEmpty()) {
                    val synthesizedId = synthesizeLegacyScheduleUuid(record.id, record.dueEpochMs)
                    dao.upsertSchedule(
                        ReminderScheduleEntity(
                            scheduleId = synthesizedId,
                            reminderId = record.id,
                            triggerEpochMillis = record.dueEpochMs,
                            exactAlarmGranted = false,
                            firedAtEpochMillis = null,
                            firedInDirectBoot = false,
                            snoozedUntilMillis = null,
                            createdAtEpochMillis = record.dueEpochMs,
                            updatedAtEpochMillis = record.dueEpochMs,
                        ),
                    )
                }
            }

            scheduleCoordinatorProvider?.get()?.let { coordinator ->
                runCatching {
                    coordinator.reconcileAll(ReconcileReason.BACKUP_RESTORED)
                }.onFailure {
                    logger.warn(event = "restore_reminder_reconcile_failed")
                }
            }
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
        }
    }

    override fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        if (transactions.isEmpty()) return
        val db = passbookDatabaseProvider.get()
        runBlocking(Dispatchers.IO) {
            val dao = db.passbookDao()
            val existingAccountsByKey = dao.getAccountsSnapshot()
                .associateBy { Triple(it.institution, it.last4, it.accountKind) }
            val parentSmsMeta = mutableListOf<SmsMessageMetaEntity>()
            val entities = mutableListOf<FinancialTransactionEntity>()

            for (tx in transactions) {
                val safeLast4 = normalizeMaskedLast4(tx.maskedAccountLast4)
                val safeCounterpartyLast4 = tx.counterpartyLast4?.let(::normalizeMaskedLast4OrNull)
                val sourceId = tx.sourceMessageFingerprint.ifBlank { tx.id }
                val normalizedInst = tx.institution.trim().ifBlank { "UNKNOWN" }
                val resolvedMerchant = tx.merchantOrPayee?.trim()?.ifBlank { null } ?: normalizedInst
                val resolvedAccountKind = parseAccountKind(tx.accountKind)
                val resolvedState = parseFinancialTransactionState(tx.state)
                val resolvedMandateStatus = parseMandateLifecycleStatus(tx.mandateStatus)
                val resolvedPaymentRail = parsePaymentRail(tx.paymentRail)
                val resolvedUmn = tx.umnOrMandateRef?.trim()?.ifBlank { null }
                val resolvedRrn = tx.rrn?.trim()?.ifBlank { null }
                    ?: tx.referenceId?.trim()?.ifBlank { null }?.takeUnless { it == resolvedUmn }
                val accountKey = Triple(normalizedInst, safeLast4, resolvedAccountKind)
                val resolvedAccountId = existingAccountsByKey[accountKey]?.accountId
                    ?: "${resolvedAccountKind.name.lowercase(Locale.ROOT)}_${normalizedInst.lowercase(Locale.ROOT)}_$safeLast4"
                val resolvedDirection = when {
                    tx.isCredit -> TransactionDirection.CREDIT
                    resolvedState == FinancialTransactionState.UPCOMING_MANDATE ||
                        resolvedState == FinancialTransactionState.MANDATE_REGISTRATION -> TransactionDirection.NOTICE
                    resolvedState == FinancialTransactionState.INTERNAL_TRANSFER -> TransactionDirection.NEUTRAL
                    else -> TransactionDirection.DEBIT
                }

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
                    accountId = resolvedAccountId,
                    counterpartyAccountId = null,
                    institution = normalizedInst,
                    accountKind = resolvedAccountKind,
                    last4 = safeLast4,
                    counterpartyLast4 = safeCounterpartyLast4,
                    state = resolvedState,
                    mandateStatus = resolvedMandateStatus,
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = resolvedUmn,
                    rrn = resolvedRrn,
                    merchantRaw = resolvedMerchant,
                    merchantNormalized = resolvedMerchant.lowercase(Locale.ROOT),
                    merchantDisplayName = resolvedMerchant,
                    amountPaise = tx.amountMinorUnits,
                    maxMandateCapPaise = tx.maxMandateCapPaise,
                    scheduledDebitEpochMillis = tx.scheduledDebitEpochMillis,
                    occurredAtEpochMillis = tx.timestampEpochMs,
                    paymentRail = resolvedPaymentRail,
                    direction = resolvedDirection,
                    reportedBalanceAfterPaise = tx.availableBalancePaise,
                    availableLimitAfterPaise = tx.availableLimitAfterPaise,
                    confidence = 1.0f,
                    userOverridden = tx.userOverridden,
                    createdAt = tx.timestampEpochMs,
                    updatedAt = tx.timestampEpochMs,
                )
            }

            val accountEntities = buildRestoredAccountEntities(entities, existingAccountsByKey)

            if (parentSmsMeta.isNotEmpty()) {
                dao.insertSmsMessagesIgnore(parentSmsMeta)
            }
            if (accountEntities.isNotEmpty()) {
                dao.upsertAccounts(accountEntities)
            }
            if (entities.isNotEmpty()) {
                dao.upsertTransactions(entities)
            }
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

    private fun buildRestoredAccountEntities(
        transactions: List<FinancialTransactionEntity>,
        existingAccountsByKey: Map<Triple<String, String, AccountKind>, FinancialAccountEntity>,
    ): List<FinancialAccountEntity> {
        return transactions.groupBy { it.accountId }.map { (accountId, txns) ->
            val ordered = txns.sortedBy { it.occurredAtEpochMillis }
            val latest = ordered.last()
            val latestWithBalance = ordered.lastOrNull { it.reportedBalanceAfterPaise != null }
            val latestWithLimit = ordered.lastOrNull { it.availableLimitAfterPaise != null }
            val upiSpendPaise = ordered
                .filter {
                    it.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND &&
                        it.direction == TransactionDirection.DEBIT
                }
                .sumOf { it.amountPaise }
            val anchorTxn = when (latest.accountKind) {
                AccountKind.RUPAY_CREDIT_CARD -> latestWithLimit ?: latest
                else -> latestWithBalance ?: latest
            }
            val existing = existingAccountsByKey[Triple(latest.institution, latest.last4, latest.accountKind)]
            FinancialAccountEntity(
                accountId = accountId,
                institution = latest.institution,
                displayName = existing?.displayName ?: "${latest.institution} ··${latest.last4}",
                accountKind = latest.accountKind,
                last4 = latest.last4,
                reportedBalancePaise = latestWithBalance?.reportedBalanceAfterPaise ?: existing?.reportedBalancePaise,
                availableCreditLimitPaise = latestWithLimit?.availableLimitAfterPaise
                    ?: existing?.availableCreditLimitPaise,
                cycleUpiSpendPaise = upiSpendPaise,
                lastSmsTimestampMillis = maxOf(
                    existing?.lastSmsTimestampMillis ?: 0L,
                    anchorTxn.occurredAtEpochMillis,
                ),
                lastSmsId = anchorTxn.sourceSmsId,
                createdAt = existing?.createdAt ?: ordered.first().occurredAtEpochMillis,
                updatedAt = maxOf(existing?.updatedAt ?: 0L, latest.occurredAtEpochMillis),
            )
        }
    }

    private fun hasRestorableClassificationMetadata(record: SmsMessageRecord): Boolean {
        val trimmedCategory = record.category.trim()
        val hasNonDefaultCategory = trimmedCategory.isNotEmpty() &&
            !trimmedCategory.equals("Personal", ignoreCase = true)
        return hasNonDefaultCategory || record.labels.any { it.isNotBlank() }
    }

    private fun persistClassificationMetadata(links: List<Pair<Long, SmsMessageRecord>>) {
        val db = privateSmsDatabaseProvider.get()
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

    private fun parseReminderType(raw: String): ReminderType {
        return ReminderType.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: ReminderType.BILL
    }

    private fun parseReminderStatus(raw: String): ReminderStatus {
        return ReminderStatus.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: ReminderStatus.ACTIVE
    }

    private fun parseAccountKind(raw: String): AccountKind {
        return AccountKind.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: AccountKind.BANK_ACCOUNT
    }

    private fun parseFinancialTransactionState(raw: String): FinancialTransactionState {
        return FinancialTransactionState.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: FinancialTransactionState.POSTED_EXPENSE
    }

    private fun parseMandateLifecycleStatus(raw: String): MandateLifecycleStatus {
        return MandateLifecycleStatus.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: MandateLifecycleStatus.NONE
    }

    private fun parsePaymentRail(raw: String): PaymentRail {
        return PaymentRail.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
            ?: PaymentRail.UPI
    }

    private fun normalizeMaskedLast4(raw: String): String =
        raw.filter { it.isDigit() }.takeLast(4).padStart(4, '0')

    private fun normalizeMaskedLast4OrNull(raw: String): String? {
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        return digits.takeLast(4).padStart(4, '0')
    }

    private fun normalizeScheduleUuid(reminderId: String, rawScheduleId: String): String {
        val parsed = runCatching { UUID.fromString(rawScheduleId.trim()) }.getOrNull()
        if (parsed != null) {
            return parsed.toString().lowercase(Locale.ROOT)
        }
        return UUID.nameUUIDFromBytes(
            "restored-schedule:$reminderId:$rawScheduleId".toByteArray(StandardCharsets.UTF_8),
        ).toString().lowercase(Locale.ROOT)
    }

    private fun synthesizeLegacyScheduleUuid(reminderId: String, dueEpochMs: Long): String {
        return UUID.nameUUIDFromBytes(
            "legacy-reminder-schedule:$reminderId:$dueEpochMs".toByteArray(StandardCharsets.UTF_8),
        ).toString().lowercase(Locale.ROOT)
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
