package com.mysmsapp.privatesms.feature.backup.restore

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony
import com.mysmsapp.privatesms.core.common.DefaultDispatcherProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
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
import com.mysmsapp.privatesms.core.model.ReminderScheduleRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Production [SmsRestoreStore] that persists merged SMS rows into [Telephony.Sms] when the app
 * holds the default SMS role, and persists classification audits, reminders, sender rules, and
 * finance passbook records into the SQLCipher-encrypted [PrivateSmsDatabase].
 */
@Singleton
class PersistentSmsRestoreStore : SmsRestoreStore {
    private val context: Context
    private val databaseProvider: Provider<PrivateSmsDatabase>
    private val smsRoleController: SmsRoleController
    private val logger: PrivacySafeLogger
    private val scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>?
    private val dispatcherProvider: DispatcherProvider

    @Inject
    constructor(
        @ApplicationContext context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
        dispatcherProvider: DispatcherProvider,
    ) {
        this.context = context
        this.databaseProvider = databaseProvider
        this.smsRoleController = smsRoleController
        this.logger = logger
        this.scheduleCoordinatorProvider = scheduleCoordinatorProvider
        this.dispatcherProvider = dispatcherProvider
    }

    constructor(
        context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
    ) : this(
        context = context,
        databaseProvider = databaseProvider,
        smsRoleController = smsRoleController,
        logger = logger,
        scheduleCoordinatorProvider = scheduleCoordinatorProvider,
        dispatcherProvider = DefaultDispatcherProvider(),
    )

    constructor(
        context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        dispatcherProvider: DispatcherProvider = DefaultDispatcherProvider(),
    ) {
        this.context = context
        this.databaseProvider = databaseProvider
        this.smsRoleController = smsRoleController
        this.logger = logger
        this.scheduleCoordinatorProvider = null
        this.dispatcherProvider = dispatcherProvider
    }

    private class SmsRestoreSessionIndex(
        val providerIdByFingerprint: MutableMap<String, Long?>,
        val providerIdBySlot: MutableMap<String, Long?>,
        val fingerprintBySlot: MutableMap<String, String>,
    ) {
        fun clear() {
            providerIdByFingerprint.clear()
            providerIdBySlot.clear()
            fingerprintBySlot.clear()
        }
    }

    private data class PendingInsert(
        val incoming: SmsMessageRecord,
        val fingerprint: String,
        val slotKey: String,
        val values: ContentValues,
    )

    private inner class PersistentSmsRestoreSession : SmsRestoreSession {
        private var index: SmsRestoreSessionIndex? = null

        override suspend fun isSmsStoreEmpty(): Boolean = withContext(dispatcherProvider.io) {
            val existing = index
            if (existing != null) {
                return@withContext existing.providerIdByFingerprint.isEmpty() && existing.providerIdBySlot.isEmpty()
            }
            val built = buildStreamingSessionIndex()
            index = built
            built.providerIdByFingerprint.isEmpty() && built.providerIdBySlot.isEmpty()
        }

        override suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean =
            withContext(dispatcherProvider.io) {
                val activeIndex = index ?: buildStreamingSessionIndex().also { index = it }
                hasSmsConflictInIndex(activeIndex, record)
            }

        override suspend fun mergeSmsBatch(
            batch: List<SmsMessageRecord>,
            conflictPolicy: ConflictResolutionPolicy,
        ): SmsBatchMergeStats = withContext(dispatcherProvider.io) {
            val activeIndex = index ?: buildStreamingSessionIndex().also { index = it }
            mergeSmsBatchWithIndex(activeIndex, batch, conflictPolicy)
        }

        override fun close() {
            index?.clear()
            index = null
        }
    }

    private val sessionLock = Any()

    @Volatile
    private var sessionActive: Boolean = false

    @Volatile
    private var sessionIndex: SmsRestoreSessionIndex? = null

    override fun canWriteSmsToDevice(): Boolean = smsRoleController.isSmsRoleHeld()

    override suspend fun isSmsStoreEmpty(): Boolean = withContext(dispatcherProvider.io) {
        try {
            val cursor = try {
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    EMPTY_CHECK_PROJECTION,
                    null,
                    null,
                    "${Telephony.Sms._ID} ASC LIMIT 1",
                )
            } catch (_: IllegalArgumentException) {
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    EMPTY_CHECK_PROJECTION,
                    null,
                    null,
                    null,
                )
            } ?: return@withContext true
            cursor.use { !it.moveToFirst() }
        } catch (_: SecurityException) {
            true
        }
    }

    override fun openSmsRestoreSession(): SmsRestoreSession = PersistentSmsRestoreSession()

    override fun beginRestoreSession() {
        synchronized(sessionLock) {
            sessionActive = true
            sessionIndex = null
        }
    }

    override fun endRestoreSession() {
        synchronized(sessionLock) {
            sessionActive = false
            sessionIndex?.clear()
            sessionIndex = null
        }
    }

    override suspend fun hasSmsConflict(record: SmsMessageRecord): Boolean =
        withContext(dispatcherProvider.io) {
            hasSmsConflictInIndex(getOrCreateSessionIndex(), record)
        }

    private fun hasSmsConflictInIndex(
        index: SmsRestoreSessionIndex,
        record: SmsMessageRecord,
    ): Boolean {
        val fp = MessageDeduplicator.messageFingerprint(record)
        if (index.providerIdByFingerprint.containsKey(fp)) {
            return false
        }
        val slotKey = MessageDeduplicator.slotIdentityKey(record)
        return index.providerIdBySlot.containsKey(slotKey)
    }

    override suspend fun currentMessages(): List<SmsMessageRecord> =
        withContext(dispatcherProvider.io) {
            try {
                readTelephonySmsMessages()
            } catch (_: SecurityException) {
                emptyList()
            }
        }

    override suspend fun replaceAllMessages(messages: List<SmsMessageRecord>) {
        mergeSmsBatch(messages, ConflictResolutionPolicy.KEEP_EXISTING)
    }

    override suspend fun mergeSmsBatch(
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats = withContext(dispatcherProvider.io) {
        mergeSmsBatchWithIndex(getOrCreateSessionIndex(), batch, conflictPolicy)
    }

    private class BatchMergeState {
        var insertedCount = 0
        var duplicatesSkipped = 0
        var conflictsPreserved = 0
        var conflictsOverwritten = 0
        val metadataLinksToPersist = mutableListOf<Pair<Long, SmsMessageRecord>>()
        val pendingInserts = ArrayList<PendingInsert>(INSERT_BATCH_CHUNK_SIZE)
        val pendingFingerprints = HashSet<String>(INSERT_BATCH_CHUNK_SIZE * 2)
        val pendingSlots = HashSet<String>(INSERT_BATCH_CHUNK_SIZE * 2)
    }

    private suspend fun mergeSmsBatchWithIndex(
        index: SmsRestoreSessionIndex,
        batch: List<SmsMessageRecord>,
        conflictPolicy: ConflictResolutionPolicy,
    ): SmsBatchMergeStats = withContext(dispatcherProvider.io) {
        if (!smsRoleController.isSmsRoleHeld()) {
            logger.warn(event = "restore_sms_skipped_not_default_role")
            return@withContext SmsBatchMergeStats()
        }

        val state = BatchMergeState()
        for (incoming in batch) {
            processIncomingSmsInBatch(incoming, index, conflictPolicy, state)
        }
        flushPendingInsertBatch(index, state)

        if (state.metadataLinksToPersist.isNotEmpty()) {
            persistClassificationMetadata(state.metadataLinksToPersist)
        }

        logger.info(
            event = "restore_telephony_persisted",
            attributes = mapOf(
                "insertedCount" to state.insertedCount.toString(),
                "duplicatesSkipped" to state.duplicatesSkipped.toString(),
                "conflictsOverwritten" to state.conflictsOverwritten.toString(),
            ),
        )

        SmsBatchMergeStats(
            inserted = state.insertedCount,
            duplicatesSkipped = state.duplicatesSkipped,
            conflictsPreserved = state.conflictsPreserved,
            conflictsOverwritten = state.conflictsOverwritten,
        )
    }

    private fun processIncomingSmsInBatch(
        incoming: SmsMessageRecord,
        index: SmsRestoreSessionIndex,
        conflictPolicy: ConflictResolutionPolicy,
        state: BatchMergeState,
    ) {
        val fp = MessageDeduplicator.messageFingerprint(incoming)
        val slotKey = MessageDeduplicator.slotIdentityKey(incoming)
        if (fp in state.pendingFingerprints || slotKey in state.pendingSlots) {
            flushPendingInsertBatch(index, state)
        }

        if (index.providerIdByFingerprint.containsKey(fp)) {
            state.duplicatesSkipped++
            val existingLocalId = index.providerIdByFingerprint[fp]
            if (existingLocalId != null && hasRestorableClassificationMetadata(incoming)) {
                state.metadataLinksToPersist += existingLocalId to incoming
            }
            return
        }

        if (index.providerIdBySlot.containsKey(slotKey)) {
            handleSlotConflictInBatch(incoming, fp, slotKey, index, conflictPolicy, state)
            return
        }

        state.pendingInserts.add(
            PendingInsert(
                incoming = incoming,
                fingerprint = fp,
                slotKey = slotKey,
                values = toSmsContentValues(incoming),
            ),
        )
        state.pendingFingerprints.add(fp)
        state.pendingSlots.add(slotKey)
        if (state.pendingInserts.size >= INSERT_BATCH_CHUNK_SIZE) {
            flushPendingInsertBatch(index, state)
        }
    }

    @Suppress("LongParameterList")
    private fun handleSlotConflictInBatch(
        incoming: SmsMessageRecord,
        fp: String,
        slotKey: String,
        index: SmsRestoreSessionIndex,
        conflictPolicy: ConflictResolutionPolicy,
        state: BatchMergeState,
    ) {
        if (conflictPolicy != ConflictResolutionPolicy.OVERWRITE_CONFIRMED) {
            state.conflictsPreserved++
            return
        }
        val existingId = index.providerIdBySlot[slotKey]
        val oldFp = index.fingerprintBySlot[slotKey]
        val overwrittenLocalId = overwriteConflictingRow(existingId = existingId, incoming = incoming)
        if (!overwrittenLocalId.succeeded) return

        state.conflictsOverwritten++
        if (oldFp != null) {
            index.providerIdByFingerprint.remove(oldFp)
        }
        index.providerIdByFingerprint[fp] = overwrittenLocalId.providerMessageId
        index.providerIdBySlot[slotKey] = overwrittenLocalId.providerMessageId
        index.fingerprintBySlot[slotKey] = fp
        val linkedId = overwrittenLocalId.providerMessageId
        if (linkedId != null && hasRestorableClassificationMetadata(incoming)) {
            state.metadataLinksToPersist += linkedId to incoming
        }
    }

    private fun recordInsertedRow(
        item: PendingInsert,
        insertedUri: Uri?,
        index: SmsRestoreSessionIndex,
        state: BatchMergeState,
    ) {
        if (insertedUri == null) return
        state.insertedCount++
        val newLocalId = parseInsertedId(insertedUri)
        index.providerIdByFingerprint[item.fingerprint] = newLocalId
        index.providerIdBySlot[item.slotKey] = newLocalId
        index.fingerprintBySlot[item.slotKey] = item.fingerprint
        if (newLocalId != null && hasRestorableClassificationMetadata(item.incoming)) {
            state.metadataLinksToPersist += newLocalId to item.incoming
        }
    }

    private fun flushPendingInsertBatch(
        index: SmsRestoreSessionIndex,
        state: BatchMergeState,
    ) {
        if (state.pendingInserts.isEmpty()) return
        val results = tryApplyInsertBatch(state.pendingInserts)
        if (results != null) {
            for (i in state.pendingInserts.indices) {
                recordInsertedRow(state.pendingInserts[i], results.getOrNull(i)?.uri, index, state)
            }
        } else {
            for (item in state.pendingInserts) {
                val insertedUri = runCatching {
                    context.contentResolver.insert(Telephony.Sms.CONTENT_URI, item.values)
                }.getOrNull()
                recordInsertedRow(item, insertedUri, index, state)
            }
        }
        state.pendingInserts.clear()
        state.pendingFingerprints.clear()
        state.pendingSlots.clear()
    }

    private fun tryApplyInsertBatch(
        pendingInserts: List<PendingInsert>,
    ): Array<android.content.ContentProviderResult>? {
        val authority = Telephony.Sms.CONTENT_URI.authority ?: return null
        val ops = ArrayList<ContentProviderOperation>(pendingInserts.size)
        for (item in pendingInserts) {
            ops.add(
                ContentProviderOperation.newInsert(Telephony.Sms.CONTENT_URI)
                    .withValues(item.values)
                    .build(),
            )
        }
        return try {
            context.contentResolver.applyBatch(authority, ops)
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: OperationApplicationException) {
            null
        }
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
        val built = buildStreamingSessionIndex()
        if (sessionActive) {
            sessionIndex = built
        }
        built
    }

    private data class SmsIndexColumnIndices(
        val idCol: Int,
        val addressCol: Int,
        val bodyCol: Int,
        val dateCol: Int,
        val dateSentCol: Int,
        val typeCol: Int,
    )

    private fun buildStreamingSessionIndex(): SmsRestoreSessionIndex {
        val cursor = querySmsIndexCursor() ?: return emptySessionIndex()
        cursor.use { c ->
            if (!c.moveToFirst()) return emptySessionIndex()

            val initialCapacity = (c.count.coerceAtLeast(16) * 4) / 3 + 1
            val index = SmsRestoreSessionIndex(
                providerIdByFingerprint = HashMap(initialCapacity),
                providerIdBySlot = HashMap(initialCapacity),
                fingerprintBySlot = HashMap(initialCapacity),
            )
            val cols = SmsIndexColumnIndices(
                idCol = c.getColumnIndex(Telephony.Sms._ID),
                addressCol = c.getColumnIndex(Telephony.Sms.ADDRESS),
                bodyCol = c.getColumnIndex(Telephony.Sms.BODY),
                dateCol = c.getColumnIndex(Telephony.Sms.DATE),
                dateSentCol = c.getColumnIndex(Telephony.Sms.DATE_SENT),
                typeCol = c.getColumnIndex(Telephony.Sms.TYPE),
            )
            do {
                indexSmsCursorRow(c, cols, index)
            } while (c.moveToNext())
            return index
        }
    }

    private fun emptySessionIndex(): SmsRestoreSessionIndex = SmsRestoreSessionIndex(
        providerIdByFingerprint = HashMap(),
        providerIdBySlot = HashMap(),
        fingerprintBySlot = HashMap(),
    )

    private fun querySmsIndexCursor(): Cursor? = try {
        try {
            context.contentResolver.query(Telephony.Sms.CONTENT_URI, INDEX_SMS_PROJECTION, null, null, null)
        } catch (_: IllegalArgumentException) {
            context.contentResolver.query(Telephony.Sms.CONTENT_URI, null, null, null, null)
        }
    } catch (_: SecurityException) {
        null
    }

    private fun indexSmsCursorRow(
        c: Cursor,
        cols: SmsIndexColumnIndices,
        index: SmsRestoreSessionIndex,
    ) {
        val id = c.getLongOrNull(cols.idCol)
        val address = c.getStringOrEmpty(cols.addressCol).trim()
        val body = c.getStringOrEmpty(cols.bodyCol)
        val date = c.getLongOrDefault(cols.dateCol, 0L)
        val dateSent = c.getLongOrDefault(cols.dateSentCol, 0L)
        val effectiveDate = if (date > 0L) date else dateSent
        val rawType = c.getIntOrDefault(cols.typeCol, Telephony.Sms.MESSAGE_TYPE_INBOX)
        val messageType = if (rawType > 0) rawType else Telephony.Sms.MESSAGE_TYPE_INBOX

        val fp = MessageDeduplicator.messageFingerprint(address, effectiveDate, body, messageType)
        val slot = MessageDeduplicator.slotIdentityKey(address, effectiveDate, messageType)
        index.providerIdByFingerprint[fp] = id
        index.providerIdBySlot[slot] = id
        index.fingerprintBySlot[slot] = fp
    }

    private fun Cursor.getLongOrNull(col: Int): Long? =
        if (col >= 0 && !isNull(col)) getLong(col) else null

    private fun Cursor.getLongOrDefault(col: Int, default: Long): Long =
        if (col >= 0 && !isNull(col)) getLong(col) else default

    private fun Cursor.getIntOrDefault(col: Int, default: Int): Int =
        if (col >= 0 && !isNull(col)) getInt(col) else default

    private fun Cursor.getStringOrEmpty(col: Int): String =
        if (col >= 0 && !isNull(col)) getString(col).orEmpty() else ""

    override suspend fun currentSenderRules(): List<SenderRuleRecord> =
        withContext(dispatcherProvider.io) {
            val db = databaseProvider.get()
            db.scopedMoveRuleDao().getAllRules().map { entity ->
                SenderRuleRecord(
                    senderPattern = entity.normalizedSender,
                    targetCategory = entity.targetCategory,
                    updatedAtEpochMs = entity.updatedAtEpochMs,
                )
            }
        }

    override suspend fun replaceSenderRules(rules: List<SenderRuleRecord>) =
        withContext(dispatcherProvider.io) {
            val db = databaseProvider.get()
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

    override suspend fun currentReminders(): List<ReminderRecord> =
        withContext(dispatcherProvider.io) {
            val db = databaseProvider.get()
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

    override suspend fun replaceReminders(reminders: List<ReminderRecord>) {
        if (reminders.isEmpty()) return
        withContext(dispatcherProvider.io) {
            val dao = databaseProvider.get().reminderScheduleDao()
            val existingById = dao.observeAllRemindersWithSchedules()
                .first()
                .associateBy { it.reminder.reminderId }

            for (record in reminders) {
                val existingBundle = existingById[record.id]
                val resolvedType = parseReminderType(record.reminderType)
                val resolvedStatus = parseReminderStatus(record.status)
                dao.upsertReminder(buildRestoredReminderEntity(record, existingBundle?.reminder, resolvedType, resolvedStatus))
                upsertReminderSchedules(dao, record, existingBundle?.schedules.orEmpty(), resolvedStatus)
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

    private fun buildRestoredReminderEntity(
        record: ReminderRecord,
        existing: ReminderEntity?,
        resolvedType: com.mysmsapp.privatesms.core.model.ReminderType,
        resolvedStatus: ReminderStatus,
    ): ReminderEntity = if (existing != null) {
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

    private suspend fun upsertReminderSchedules(
        dao: com.mysmsapp.privatesms.core.database.ReminderScheduleDao,
        record: ReminderRecord,
        existingSchedules: List<ReminderScheduleEntity>,
        resolvedStatus: ReminderStatus,
    ) {
        val existingSchedulesById = existingSchedules.associateBy { it.scheduleId }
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
            dao.upsertSchedule(
                ReminderScheduleEntity(
                    scheduleId = synthesizeLegacyScheduleUuid(record.id, record.dueEpochMs),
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

    override suspend fun currentFinanceTransactions(): List<FinanceTransactionRecord> =
        withContext(dispatcherProvider.io) {
            val db = databaseProvider.get()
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

    override suspend fun replaceFinanceTransactions(transactions: List<FinanceTransactionRecord>) {
        if (transactions.isEmpty()) return
        withContext(dispatcherProvider.io) {
            val dao = databaseProvider.get().passbookDao()
            val existingAccountsByKey = dao.getAccountsSnapshot()
                .associateBy { Triple(it.institution, it.last4, it.accountKind) }
            val parentSmsMeta = mutableListOf<SmsMessageMetaEntity>()
            val entities = mutableListOf<FinancialTransactionEntity>()

            for (tx in transactions) {
                val (meta, entity) = mapRestoredFinanceTransaction(tx, existingAccountsByKey)
                parentSmsMeta += meta
                entities += entity
            }

            val accountEntities = buildRestoredAccountEntities(entities, existingAccountsByKey)
            if (parentSmsMeta.isNotEmpty()) dao.insertSmsMessagesIgnore(parentSmsMeta)
            if (accountEntities.isNotEmpty()) dao.upsertAccounts(accountEntities)
            if (entities.isNotEmpty()) dao.upsertTransactions(entities)
        }
    }

    private fun mapRestoredFinanceTransaction(
        tx: FinanceTransactionRecord,
        existingAccountsByKey: Map<Triple<String, String, AccountKind>, FinancialAccountEntity>,
    ): Pair<SmsMessageMetaEntity, FinancialTransactionEntity> {
        val safeLast4 = normalizeMaskedLast4(tx.maskedAccountLast4)
        val safeCounterpartyLast4 = tx.counterpartyLast4?.let(::normalizeMaskedLast4OrNull)
        val sourceId = tx.sourceMessageFingerprint.ifBlank { tx.id }
        val normalizedInst = tx.institution.trim().ifBlank { "UNKNOWN" }
        val resolvedMerchant = tx.merchantOrPayee?.trim()?.ifBlank { null } ?: normalizedInst
        val resolvedAccountKind = parseAccountKind(tx.accountKind)
        val resolvedState = parseFinancialTransactionState(tx.state)
        val resolvedUmn = tx.umnOrMandateRef?.trim()?.ifBlank { null }
        val resolvedRrn = tx.rrn?.trim()?.ifBlank { null }
            ?: tx.referenceId?.trim()?.ifBlank { null }?.takeUnless { it == resolvedUmn }
        val accountKey = Triple(normalizedInst, safeLast4, resolvedAccountKind)
        val resolvedAccountId = existingAccountsByKey[accountKey]?.accountId
            ?: "${resolvedAccountKind.name.lowercase(Locale.ROOT)}_${normalizedInst.lowercase(Locale.ROOT)}_$safeLast4"
        val meta = buildRestoredParentSmsMeta(sourceId, normalizedInst, tx.timestampEpochMs)
        val entity = FinancialTransactionEntity(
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
            mandateStatus = parseMandateLifecycleStatus(tx.mandateStatus),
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
            paymentRail = parsePaymentRail(tx.paymentRail),
            direction = resolveRestoredTransactionDirection(tx.isCredit, resolvedState),
            reportedBalanceAfterPaise = tx.availableBalancePaise,
            availableLimitAfterPaise = tx.availableLimitAfterPaise,
            confidence = 1.0f,
            userOverridden = tx.userOverridden,
            createdAt = tx.timestampEpochMs,
            updatedAt = tx.timestampEpochMs,
        )
        return meta to entity
    }

    private fun buildRestoredParentSmsMeta(
        sourceId: String,
        normalizedInst: String,
        timestampEpochMs: Long,
    ): SmsMessageMetaEntity = SmsMessageMetaEntity(
        smsId = sourceId,
        senderAddress = normalizedInst,
        previewBody = "",
        timestampEpochMillis = timestampEpochMs,
        simSlot = 1,
        category = SmsCategory.TRANSACTIONS.name,
        createdAt = timestampEpochMs,
        updatedAt = timestampEpochMs,
    )

    private fun resolveRestoredTransactionDirection(
        isCredit: Boolean,
        state: FinancialTransactionState,
    ): TransactionDirection = when {
        isCredit -> TransactionDirection.CREDIT
        state == FinancialTransactionState.UPCOMING_MANDATE ||
            state == FinancialTransactionState.MANDATE_REGISTRATION -> TransactionDirection.NOTICE
        state == FinancialTransactionState.INTERNAL_TRANSFER -> TransactionDirection.NEUTRAL
        else -> TransactionDirection.DEBIT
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

    private suspend fun persistClassificationMetadata(links: List<Pair<Long, SmsMessageRecord>>) {
        withContext(dispatcherProvider.io) {
            val dao = databaseProvider.get().classificationAuditDao()
            val uniqueMessageIds = links.map { (localId, _) -> localId.toString() }.distinct()
            val existingById = HashMap<String, ClassificationAuditEntity>(uniqueMessageIds.size * 2)
            for (chunk in uniqueMessageIds.chunked(AUDIT_LOOKUP_CHUNK_SIZE)) {
                for (entity in dao.getByMessageIds(chunk)) {
                    existingById[entity.messageId] = entity
                }
            }

            val auditsById = LinkedHashMap<String, ClassificationAuditEntity>(uniqueMessageIds.size * 2)
            for ((localId, record) in links) {
                val messageIdKey = localId.toString()
                val existing = auditsById[messageIdKey] ?: existingById[messageIdKey]
                auditsById[messageIdKey] = mergeClassificationAudit(messageIdKey, existing, record)
            }
            if (auditsById.isNotEmpty()) {
                dao.upsertAll(auditsById.values.toList())
            }
        }
    }

    private fun mergeClassificationAudit(
        messageIdKey: String,
        existing: ClassificationAuditEntity?,
        record: SmsMessageRecord,
    ): ClassificationAuditEntity {
        val existingLabels = existing?.labelsCsv
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val incomingLabels = record.labels.map { it.trim() }.filter { it.isNotEmpty() }
        val mergedLabelsCsv = (existingLabels + incomingLabels).distinct().sorted().joinToString(",")
        val incomingCategory = resolveRestoredCategory(record.category)
        val mergedCategory = if (
            existing != null &&
            !existing.category.equals(SmsCategory.PERSONAL.name, ignoreCase = true)
        ) {
            existing.category
        } else {
            incomingCategory
        }
        return if (existing != null) {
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
        private const val INSERT_BATCH_CHUNK_SIZE = 100
        private const val AUDIT_LOOKUP_CHUNK_SIZE = 500

        private val EMPTY_CHECK_PROJECTION = arrayOf(Telephony.Sms._ID)

        private val INDEX_SMS_PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.TYPE,
        )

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
