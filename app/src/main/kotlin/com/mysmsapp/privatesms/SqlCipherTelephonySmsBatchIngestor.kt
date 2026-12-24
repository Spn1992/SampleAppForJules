package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DeletedTelephonyReconciliationResult
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.MessageDeletionCleanupCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonySmsBatchIngestor
import com.mysmsapp.privatesms.core.telephony.schedule.AutoReconciledBillPayment
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExtractedReminderRequest
import com.mysmsapp.privatesms.intelligence.extractors.BillReminderReconciler
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicSmartCardExtractor
import com.mysmsapp.privatesms.intelligence.extractors.ExtractionConfidence
import com.mysmsapp.privatesms.intelligence.extractors.OpenBillReminderCandidate
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges batched Android Telephony SMS/MMS ingestion into the encrypted SQLCipher stores:
 * 1. Scores each batch with [ScopedInboxRepository] (running `JointSmsScorer` with persisted
 *    `ScopedMoveRule` and `SingleMessageOverride` rows) and upserts `sms_message_meta` once.
 * 2. Runs on-device [SmartCardExtractorBoundary] on non-promotional (`-T`, `-S`, `-G`) SMS to
 *    persist active or suggested bill/travel reminders via [DirectBootScheduleCoordinator].
 * 3. Reconciles externally deleted Telephony IDs in chunks.
 * 4. On sync completion, recomputes the live multi-state Passbook ledger and AutoPay reminders
 *    using [PassbookLedgerEngine] ONLY when financial messages changed, querying only
 *    financial-eligible rows (`passbookEligible = 1 AND phishingFlagged = 0`) with
 *    `alreadyGated = true` and persisting only derived ledger tables.
 */
@Singleton
@Suppress("LongParameterList", "TooManyFunctions")
class SqlCipherTelephonySmsBatchIngestor(
    private val scopedInboxRepository: ScopedInboxRepository,
    private val offlinePassbookRepository: OfflinePassbookRepository,
    private val ledgerEngine: PassbookLedgerEngine = PassbookLedgerEngine(),
    private val smartCardExtractor: SmartCardExtractorBoundary = DeterministicSmartCardExtractor(),
    private val scheduleCoordinator: DirectBootScheduleCoordinator? = null,
    private val pruneReconcileIntervalMs: Long = DEFAULT_PRUNE_RECONCILE_INTERVAL_MS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val contactsResolver: ContactsResolver = EmptyContactsResolver,
    private val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    private val threadTriageStateDao: ThreadTriageStateDao? = null,
    private val budgetAlertEvaluator: PassbookBudgetAlertEvaluator? = null,
    private val passbookDao: PassbookDao? = null,
    private val maxPrunePagesPerPass: Int = DEFAULT_MAX_PRUNE_PAGES_PER_PASS,
    private val deletionCleanupCoordinator: MessageDeletionCleanupCoordinator? = null,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) : TelephonySmsBatchIngestor {
    @Inject
    constructor(
        scopedInboxRepository: ScopedInboxRepository,
        offlinePassbookRepository: OfflinePassbookRepository,
        ledgerEngine: PassbookLedgerEngine,
        scheduleCoordinator: DirectBootScheduleCoordinator,
        contactsResolver: ContactsResolver,
        activeSimProvider: ActiveSimProvider,
        threadTriageStateDao: ThreadTriageStateDao,
        budgetAlertEvaluator: PassbookBudgetAlertEvaluator,
        passbookDao: PassbookDao,
        deletionCleanupCoordinator: MessageDeletionCleanupCoordinator,
    ) : this(
        scopedInboxRepository = scopedInboxRepository,
        offlinePassbookRepository = offlinePassbookRepository,
        ledgerEngine = ledgerEngine,
        smartCardExtractor = DeterministicSmartCardExtractor(),
        scheduleCoordinator = scheduleCoordinator,
        pruneReconcileIntervalMs = DEFAULT_PRUNE_RECONCILE_INTERVAL_MS,
        clockMillis = { System.currentTimeMillis() },
        contactsResolver = contactsResolver,
        activeSimProvider = activeSimProvider,
        threadTriageStateDao = threadTriageStateDao,
        budgetAlertEvaluator = budgetAlertEvaluator,
        passbookDao = passbookDao,
        deletionCleanupCoordinator = deletionCleanupCoordinator,
        zoneIdProvider = ZoneId::systemDefault,
    )

    private val passbookDirty = AtomicBoolean(false)
    private val hasCompletedInitialSnapshot = AtomicBoolean(false)
    private val fullRebuildRequired = AtomicBoolean(false)
    private val dirtyFinancialSmsIdsLock = Any()
    private val dirtyFinancialSmsIds = LinkedHashSet<String>()
    private val pruneInFlight = AtomicBoolean(false)
    private val lastPruneReconcileEpochMs = AtomicLong(Long.MIN_VALUE)
    private val pruneSweepCursor = AtomicReference("")
    private val billReminderReconciler = BillReminderReconciler()

    override suspend fun ingestBatch(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
        if (messages.isEmpty()) return emptyMap()
        val suppressedIds = offlinePassbookRepository.getSuppressedPassbookSmsIds()
        val visibleMessages =
            if (suppressedIds.isEmpty()) {
                messages
            } else {
                messages.filter { it.smsId !in suppressedIds }
            }
        if (visibleMessages.isEmpty()) return emptyMap()
        val nowMs = clockMillis()
        val incoming = mapToIncomingSmsBatch(visibleMessages)
        val visibleSmsIds = visibleMessages.mapTo(HashSet(visibleMessages.size)) { it.smsId }
        val previouslyFinancialSmsIds = findPreviouslyFinancialSmsIds(visibleSmsIds)
        val evaluated =
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = incoming,
                nowEpochMs = nowMs,
                persistDerivedLedger = false,
                suppressedSmsIds = suppressedIds,
                pruneHiddenSuppressed = false,
            )
        val decisionById = evaluated.associate { it.sms.messageId to it.decision }
        recordPassbookDirtyState(evaluated, previouslyFinancialSmsIds)
        autoUnarchiveThreadsForNewMessages(visibleMessages, nowMs)
        extractSmartCards(evaluated, nowMs)
        return decisionById
    }

    private suspend fun findPreviouslyFinancialSmsIds(smsIds: Set<String>): Set<String> {
        if (smsIds.isEmpty()) return emptySet()
        val previouslyFinancial = HashSet<String>()
        val remainingIds = ArrayList<String>(smsIds.size)
        synchronized(dirtyFinancialSmsIdsLock) {
            for (smsId in smsIds) {
                if (smsId in dirtyFinancialSmsIds) {
                    previouslyFinancial.add(smsId)
                } else {
                    remainingIds.add(smsId)
                }
            }
        }
        if (remainingIds.isNotEmpty()) {
            previouslyFinancial.addAll(
                offlinePassbookRepository.findPreviouslyFinancialSmsIds(
                    smsIds = remainingIds,
                    financialCategory = SmsCategory.TRANSACTIONS.name,
                ),
            )
        }
        return previouslyFinancial
    }

    private fun recordPassbookDirtyState(
        evaluated: List<com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage>,
        previouslyFinancialSmsIds: Set<String>,
    ) {
        val batchFinancialIds = ArrayList<String>()
        val demotedIds = ArrayList<String>()
        var hasPhishing = false
        for (item in evaluated) {
            if (item.decision.phishingBanner != null) {
                hasPhishing = true
            }
            if (isPassbookEligibleDecision(item.decision)) {
                batchFinancialIds.add(item.sms.messageId)
            } else if (item.sms.messageId in previouslyFinancialSmsIds) {
                demotedIds.add(item.sms.messageId)
            }
        }
        if (batchFinancialIds.isNotEmpty() || demotedIds.isNotEmpty()) {
            synchronized(dirtyFinancialSmsIdsLock) {
                dirtyFinancialSmsIds.addAll(batchFinancialIds)
                if (demotedIds.isNotEmpty()) {
                    dirtyFinancialSmsIds.removeAll(demotedIds.toSet())
                }
            }
            passbookDirty.set(true)
        }
        if (hasPhishing || demotedIds.isNotEmpty()) {
            fullRebuildRequired.set(true)
            passbookDirty.set(true)
        }
    }

    private suspend fun autoUnarchiveThreadsForNewMessages(
        messages: List<IngestedTelephonyMessage>,
        nowMs: Long,
    ) {
        val dao = threadTriageStateDao ?: return
        val maxTimestampByKey = buildMaxTimestampByThreadKey(messages)
        if (maxTimestampByKey.isEmpty()) return
        val existingByKey = dao.getByThreadKeysMap(maxTimestampByKey.keys.toList())
        val toUnarchive =
            maxTimestampByKey.mapNotNull { (threadKey, latestMsgMs) ->
                val existing = existingByKey[threadKey]
                if (existing != null && existing.isArchived && latestMsgMs > existing.updatedAtMillis) {
                    existing.copy(isArchived = false, updatedAtMillis = nowMs)
                } else {
                    null
                }
            }
        if (toUnarchive.isNotEmpty()) {
            for (chunk in toUnarchive.chunked(TRIAGE_UPSERT_CHUNK_SIZE)) {
                dao.upsertAll(chunk)
            }
        }
    }

    internal fun mapToIncomingSmsBatch(messages: List<IngestedTelephonyMessage>): List<IncomingSms> {
        val savedStatusBySender =
            contactsResolver.resolveSavedContactStatus(messages.map { it.senderAddress })
        val useActiveSimResolution = activeSimProvider !== EmptyActiveSimProvider
        val activeSimSlotMap =
            if (useActiveSimResolution) {
                AppSimSlotResolver.buildActiveSimSlotMap(activeSimProvider)
            } else {
                emptyMap()
            }
        return messages.map { msg ->
            val resolvedSimSlot =
                if (useActiveSimResolution) {
                    AppSimSlotResolver.resolveSimSlotNumber(msg.simSlot, activeSimSlotMap) ?: 0
                } else {
                    msg.simSlot
                }
            IncomingSms(
                messageId = msg.smsId,
                sender = msg.senderAddress,
                body = msg.body,
                timestampEpochMs = msg.timestampEpochMs,
                formattedTime = msg.formattedTime,
                isSavedContact = savedStatusBySender[msg.senderAddress] == true,
                simSlot = resolvedSimSlot,
            )
        }
    }

    private suspend fun extractSmartCards(
        evaluated: List<com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage>,
        nowMs: Long,
    ) {
        val coordinator = scheduleCoordinator ?: return

        val requests = mutableListOf<ExtractedReminderRequest>()
        for (record in evaluated) {
            if (record.decision.phishingBanner != null) continue
            val header = record.decision.traiHeader
            if (header.suffix == TraiSuffix.P) continue

            val extracted =
                smartCardExtractor.extract(
                    input =
                        SmartCardInput(
                            smsId = record.sms.messageId,
                            sender = record.sms.sender,
                            body = record.sms.body,
                            timestampEpochMillis = record.sms.timestampEpochMs,
                            parsedHeader = header,
                            zoneId = zoneIdProvider(),
                        ),
                    nowEpochMillis = nowMs,
                ) ?: continue

            val reminderId =
                UUID
                    .nameUUIDFromBytes(
                        "privatesms:smart-card:${extracted.sourceSmsId}:${extracted.category.name}".toByteArray(),
                    ).toString()
            val status =
                when (extracted.confidence) {
                    ExtractionConfidence.HIGH -> ReminderStatus.ACTIVE
                    ExtractionConfidence.MEDIUM -> ReminderStatus.SUGGESTED
                }
            requests +=
                ExtractedReminderRequest(
                    reminderId = reminderId,
                    sourceMessageId = extracted.sourceMessageNumericId,
                    reminderType = extracted.reminderType,
                    title = extracted.title,
                    providerName = extracted.providerName,
                    eventEpochMillis = extracted.eventEpochMillis,
                    triggerEpochMillisList = extracted.alertTriggerEpochMillis,
                    amountPaise = extracted.amountPaise,
                    referenceCode = extracted.referenceCode,
                    status = status,
                )
        }
        if (requests.isEmpty()) return
        runCatching {
            coordinator.scheduleExtractedReminders(
                requests = requests,
                nowEpochMillis = nowMs,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    override suspend fun reconcileDeletedTelephonyIds(
        pageSize: Int,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): Int = reconcileDeletedTelephonyIdsDetailed(pageSize, findPresentIds).prunedCount

    override suspend fun reconcileDeletedTelephonyIdsDetailed(
        pageSize: Int,
        findPresentIds: suspend (chunk: List<String>) -> Set<String>?,
    ): DeletedTelephonyReconciliationResult {
        val nowMs = clockMillis()
        val lastRunMs = lastPruneReconcileEpochMs.get()
        if (
            pruneReconcileIntervalMs > 0L &&
            lastRunMs != Long.MIN_VALUE &&
            nowMs - lastRunMs in 0L until pruneReconcileIntervalMs
        ) {
            return DeletedTelephonyReconciliationResult()
        }
        if (!pruneInFlight.compareAndSet(false, true)) {
            return DeletedTelephonyReconciliationResult()
        }
        return try {
            var probeFailed = false
            val startCursor = pruneSweepCursor.get()
            val result =
                offlinePassbookRepository.pruneMissingTelephonyIds(
                    pageSize = pageSize,
                    financialCategory = SmsCategory.TRANSACTIONS.name,
                    afterSmsId = startCursor,
                    maxPages = maxPrunePagesPerPass,
                    findPresentIds = { chunk ->
                        findPresentIds(chunk).also { present ->
                            if (present == null) {
                                probeFailed = true
                            }
                        }
                    },
                )
            if (probeFailed) {
                pruneSweepCursor.set("")
            } else {
                pruneSweepCursor.set(if (result.reachedEnd) "" else result.nextAfterSmsId)
                lastPruneReconcileEpochMs.set(clockMillis())
            }
            if (result.prunedIds.isNotEmpty()) {
                runCatching {
                    deletionCleanupCoordinator?.cleanupDeletedMessages(
                        canonicalMessageIds = result.prunedIds,
                        includePassbook = false,
                        includeOffers = false,
                    )
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }
            }
            if (result.prunedFinancialCount > 0) {
                fullRebuildRequired.set(true)
                passbookDirty.set(true)
            }
            DeletedTelephonyReconciliationResult(
                prunedCount = result.prunedMessageCount,
                prunedIds = result.prunedIds,
            )
        } finally {
            pruneInFlight.set(false)
        }
    }

    override suspend fun finalizePassbookSnapshot() {
        finalizePassbookSnapshot(forceFullRebuild = false)
    }

    /**
     * Marks the supplied SMS IDs dirty and triggers incremental Passbook delta reconciliation
     * (falling back to a full rebuild only when out-of-order deltas or missing baseline state
     * require it).
     */
    suspend fun reconcilePassbookForSmsIds(
        smsIds: Collection<String>,
        forceFullRebuild: Boolean = false,
    ) {
        if (smsIds.isEmpty() && !forceFullRebuild) return
        if (smsIds.isNotEmpty()) {
            synchronized(dirtyFinancialSmsIdsLock) {
                dirtyFinancialSmsIds.addAll(smsIds)
            }
            passbookDirty.set(true)
        }
        finalizePassbookSnapshot(forceFullRebuild = forceFullRebuild)
    }

    suspend fun finalizePassbookSnapshot(forceFullRebuild: Boolean) {
        val prunedHidden = offlinePassbookRepository.pruneHiddenSuppressedMessages()
        if (prunedHidden > 0) {
            fullRebuildRequired.set(true)
            passbookDirty.set(true)
        }
        val wasDirty = passbookDirty.compareAndSet(true, false)
        if (!wasDirty && !forceFullRebuild) {
            return
        }
        val needsFullRebuild = fullRebuildRequired.getAndSet(false) || forceFullRebuild
        val drainedDirtyIds =
            synchronized(dirtyFinancialSmsIdsLock) {
                val copy = dirtyFinancialSmsIds.toList()
                dirtyFinancialSmsIds.clear()
                copy
            }
        val nowMs = clockMillis()
        val existingAccounts = offlinePassbookRepository.observeAccounts().first()
        val isInitialBootstrap = !hasCompletedInitialSnapshot.get()
        val missingBaselineState = isInitialBootstrap || existingAccounts.isEmpty()
        if (needsFullRebuild || missingBaselineState || drainedDirtyIds.isEmpty()) {
            val settledTransactions = runFullPassbookRebuild(nowMs)
            hasCompletedInitialSnapshot.set(true)
            if (!isInitialBootstrap && drainedDirtyIds.isNotEmpty()) {
                evaluateBudgetAlertsIfApplicable(
                    nowMs = nowMs,
                    updatedTransactions = settledTransactions,
                    dirtySmsIds = drainedDirtyIds,
                )
            }
            return
        }
        runIncrementalPassbookDeltaSync(
            dirtySmsIds = drainedDirtyIds,
            existingAccounts = existingAccounts,
            nowMs = nowMs,
        )
    }

    private suspend fun runFullPassbookRebuild(nowMs: Long): List<FinancialTransaction> {
        val financialMessages = offlinePassbookRepository.getFinancialEligibleMessagesSnapshot()
        val overrides = offlinePassbookRepository.getUserOverridesSnapshot()
        val persistedAccounts = offlinePassbookRepository.getAccountsSnapshot()
        val referenceTime = financialMessages.maxOfOrNull { it.timestampEpochMillis } ?: nowMs
        val summary =
            ledgerEngine.processCorpus(
                messages = financialMessages,
                userOverrides = overrides,
                referenceTimeEpochMillis = referenceTime,
                alreadyGated = true,
                persistedAccounts = persistedAccounts,
            )
        offlinePassbookRepository.persistDerivedLedgerOnly(
            summary = summary,
            nowMillis = nowMs,
            clearExistingDerived = true,
            pruneHiddenSuppressed = false,
        )
        reconcilePaidBillReminders(
            settledTransactions = summary.allTransactions,
            nowMs = nowMs,
        )
        return summary.allTransactions
    }

    private suspend fun runIncrementalPassbookDeltaSync(
        dirtySmsIds: List<String>,
        existingAccounts: List<com.mysmsapp.privatesms.core.model.FinancialAccountRef>,
        nowMs: Long,
    ) {
        val newMessages = offlinePassbookRepository.getFinancialEligibleMessagesByIds(dirtySmsIds)
        if (newMessages.isEmpty()) return

        val extraction = ledgerEngine.extractDeltaCandidates(newMessages = newMessages, alreadyGated = true)
        if (extraction.extractedTransactions.isEmpty()) return

        val maxExistingAccountTs = existingAccounts.maxOfOrNull { it.lastSmsTimestampMillis } ?: 0L
        val maxPersistedTransactionTs =
            offlinePassbookRepository.getMaxPersistedTransactionTimestampMillis(
                excludeSourceSmsIds = dirtySmsIds,
            )
        if (
            ledgerEngine.requiresFullRebuildForOutOfOrderDelta(
                extractedTransactions = extraction.extractedTransactions,
                persistedAccounts = existingAccounts,
                maxPersistedTransactionTimestampMillis = maxPersistedTransactionTs,
            )
        ) {
            evaluateBudgetAlertsIfApplicable(nowMs, runFullPassbookRebuild(nowMs), dirtySmsIds)
            return
        }

        val dirtySmsIdSet = dirtySmsIds.toHashSet()
        val candidates =
            loadIncrementalReconciliationCandidates(
                repository = offlinePassbookRepository,
                passbookDao = passbookDao,
                extraction = extraction,
            ).filter { it.sourceSmsId !in dirtySmsIdSet }
        val existingAccountTransactions =
            offlinePassbookRepository
                .getTransactionsByAccountIds(collectAffectedAccountIds(extraction, candidates))
                .filter { it.sourceSmsId !in dirtySmsIdSet }
        val overrides = offlinePassbookRepository.getUserOverridesSnapshot()
        val referenceTime =
            computeIncrementalReferenceTime(
                newMessages = newMessages,
                maxExistingAccountTs = maxOf(maxExistingAccountTs, maxPersistedTransactionTs),
                reconciliationCandidates = candidates,
                existingAccountTransactions = existingAccountTransactions,
                fallbackNowMs = nowMs,
            )

        val delta =
            ledgerEngine.reconcileIncrementalDelta(
                extractedTransactions = extraction.extractedTransactions,
                reconciliationCandidates = candidates,
                existingAccountTransactions = existingAccountTransactions,
                existingAccounts = existingAccounts,
                userOverrides = overrides,
                referenceTimeEpochMillis = referenceTime,
            )
        commitIncrementalDeltaOrRebuild(extraction, delta, maxPersistedTransactionTs, dirtySmsIds, nowMs)
    }

    private suspend fun commitIncrementalDeltaOrRebuild(
        extraction: com.mysmsapp.privatesms.intelligence.extractors.PassbookDeltaExtraction,
        delta: com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerDelta,
        maxPersistedTransactionTs: Long,
        dirtySmsIds: List<String>,
        nowMs: Long,
    ) {
        if (
            hasUnpairedOutOfOrderBankTransferConflict(
                extraction = extraction,
                delta = delta,
                maxPersistedTransactionTs = maxPersistedTransactionTs,
                repository = offlinePassbookRepository,
            )
        ) {
            evaluateBudgetAlertsIfApplicable(nowMs, runFullPassbookRebuild(nowMs), dirtySmsIds)
            return
        }
        if (!delta.isEmpty) {
            persistIncrementalDeltaAndReconcile(delta = delta, nowMs = nowMs)
            evaluateBudgetAlertsIfApplicable(nowMs, delta.upsertedTransactions, dirtySmsIds)
        }
    }

    private suspend fun evaluateBudgetAlertsIfApplicable(
        nowMs: Long,
        updatedTransactions: List<FinancialTransaction>,
        dirtySmsIds: List<String>,
    ) {
        val evaluator = budgetAlertEvaluator ?: return
        if (updatedTransactions.isEmpty() || dirtySmsIds.isEmpty()) return
        runCatching {
            evaluator.evaluateAndNotifyForUpdatedDebits(
                nowEpochMillis = nowMs,
                updatedTransactions = updatedTransactions,
                dirtySmsIds = dirtySmsIds,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    private suspend fun persistIncrementalDeltaAndReconcile(
        delta: com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerDelta,
        nowMs: Long,
    ) {
        offlinePassbookRepository.persistDerivedLedgerDelta(
            accounts = delta.upsertedAccounts,
            transactions = delta.upsertedTransactions,
            reminders = delta.upsertedReminders,
            deletedTransactionIds = delta.deletedTransactionIds,
            deletedAccountIds = delta.deletedAccountIds,
            obsoleteReminderLinkedTransactionIds = delta.obsoleteReminderLinkedTransactionIds,
            nowMillis = nowMs,
            pruneHiddenSuppressed = false,
        )
        reconcilePaidBillReminders(
            settledTransactions = delta.upsertedTransactions,
            nowMs = nowMs,
        )
    }

    private suspend fun reconcilePaidBillReminders(
        settledTransactions: List<FinancialTransaction>,
        nowMs: Long,
    ) {
        val coordinator = scheduleCoordinator ?: return
        if (settledTransactions.isEmpty()) return
        runCatching {
            val openBillEntities = coordinator.getOpenBillRemindersForReconciliation()
            if (openBillEntities.isEmpty()) return@runCatching
            val billSmsIds =
                openBillEntities
                    .mapNotNull { entity -> entity.sourceMessageId?.takeIf { it > 0L }?.let { "sms:$it" } }
                    .distinct()
            val billSmsTimestampsById =
                if (billSmsIds.isEmpty()) {
                    emptyMap()
                } else {
                    offlinePassbookRepository
                        .getSmsByIds(billSmsIds)
                        .associate { record -> record.smsId to record.timestampEpochMillis }
                }
            val candidates = buildOpenBillReminderCandidates(openBillEntities, billSmsTimestampsById)
            val matches =
                billReminderReconciler.reconcile(
                    openReminders = candidates,
                    transactions = settledTransactions,
                )
            if (matches.isNotEmpty()) {
                coordinator.completeAutoReconciledBills(
                    matchedPaymentsByReminderId =
                        matches.associate { match ->
                            match.reminderId to
                                AutoReconciledBillPayment(
                                    matchedTransactionId = match.matchedTransactionId,
                                    paymentEpochMillis = match.matchedPaymentEpochMillis,
                                )
                        },
                    nowEpochMillis = nowMs,
                )
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    private fun buildOpenBillReminderCandidates(
        openBillEntities: List<com.mysmsapp.privatesms.core.database.ReminderEntity>,
        billSmsTimestampsById: Map<String, Long>,
    ): List<OpenBillReminderCandidate> =
        openBillEntities.map { entity ->
            val status =
                runCatching { ReminderStatus.valueOf(entity.status) }
                    .getOrDefault(ReminderStatus.ACTIVE)
            val billSmsTimestamp =
                entity.sourceMessageId
                    ?.takeIf { it > 0L }
                    ?.let { msgId -> billSmsTimestampsById["sms:$msgId"] }
                    ?: entity.createdAtEpochMillis
            OpenBillReminderCandidate(
                reminderId = entity.reminderId,
                reminderType = ReminderType.BILL,
                status = status,
                title = entity.title,
                providerName = entity.providerName,
                referenceCode = entity.referenceCode,
                amountPaise = entity.amountPaise,
                eventEpochMillis = entity.eventEpochMillis,
                billSmsTimestampEpochMillis = billSmsTimestamp,
                userModifiedAtEpochMillis = entity.userModifiedAtEpochMillis,
                lastReconciledPaymentEpochMillis = entity.lastReconciledPaymentEpochMillis,
                lastReconciledTransactionId = entity.lastReconciledTransactionId,
            )
        }

    override suspend fun evaluateBatchWithPersistedRules(messages: List<IngestedTelephonyMessage>): Map<String, ClassificationDecision> {
        if (messages.isEmpty()) return emptyMap()
        val incoming = mapToIncomingSmsBatch(messages)
        val result =
            scopedInboxRepository.evaluateBatchWithPersistedRules(
                messages = incoming,
                nowEpochMs = clockMillis(),
            )
        if (result.values.any { it.phishingBanner != null }) {
            fullRebuildRequired.set(true)
            passbookDirty.set(true)
        }
        return result
    }

    override suspend fun getRulesRevisionToken(): String = scopedInboxRepository.getRulesRevisionToken()

    private fun isPassbookEligibleDecision(decision: ClassificationDecision): Boolean =
        decision.passbookEligible && decision.phishingBanner == null

    companion object {
        const val DEFAULT_PRUNE_RECONCILE_INTERVAL_MS: Long = 5L * 60L * 1000L
        const val DEFAULT_MAX_PRUNE_PAGES_PER_PASS: Int = 8
    }
}

private const val TRIAGE_UPSERT_CHUNK_SIZE = 500

private fun buildMaxTimestampByThreadKey(messages: List<IngestedTelephonyMessage>): Map<String, Long> {
    val maxTimestampByKey = HashMap<String, Long>()
    for (msg in messages) {
        for (threadKey in resolveCandidateThreadKeysForMessage(msg)) {
            val currentMax = maxTimestampByKey[threadKey]
            if (currentMax == null || msg.timestampEpochMs > currentMax) {
                maxTimestampByKey[threadKey] = msg.timestampEpochMs
            }
        }
    }
    return maxTimestampByKey
}

private fun resolveCandidateThreadKeysForMessage(msg: IngestedTelephonyMessage): List<String> =
    SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
        threadId = msg.threadId,
        senderAddress = msg.senderAddress,
        includeSenderKeysWithThreadId = false,
        includeLowercaseRawSender = false,
    )

private suspend fun loadIncrementalReconciliationCandidates(
    repository: OfflinePassbookRepository,
    passbookDao: PassbookDao?,
    extraction: com.mysmsapp.privatesms.intelligence.extractors.PassbookDeltaExtraction,
): List<com.mysmsapp.privatesms.core.model.FinancialTransaction> {
    val rrnCandidates =
        if (extraction.rrns.isNotEmpty()) {
            repository.getTransactionsByRrns(extraction.rrns)
        } else {
            emptyList()
        }
    val transferCandidates =
        if (extraction.cardBillReceiptTimestampsMillis.isNotEmpty()) {
            repository.getInternalTransferBankCandidates(
                deltaTimestampsMillis = extraction.cardBillReceiptTimestampsMillis,
                counterpartyLast4Values = extraction.cardBillReceiptLast4Values,
            )
        } else {
            emptyList()
        }
    val bankSelfTransferCandidates =
        loadBankSelfTransferWindowCandidates(
            repository = repository,
            passbookDao = passbookDao,
            timestampsMillis = extraction.bankSelfTransferTimestampsMillis,
        )
    val reconcilableMandates = repository.getReconcilableUpcomingMandates()
    return (rrnCandidates + transferCandidates + bankSelfTransferCandidates + reconcilableMandates).distinctBy { it.id }
}

private suspend fun loadBankSelfTransferWindowCandidates(
    repository: OfflinePassbookRepository,
    passbookDao: PassbookDao?,
    timestampsMillis: List<Long>,
): List<FinancialTransaction> {
    if (timestampsMillis.isEmpty()) return emptyList()
    val windows = mergeCandidateTimeWindows(timestampsMillis, PassbookLedgerEngine.TWENTY_FOUR_HOURS_MS)
    val byId = LinkedHashMap<String, FinancialTransaction>()
    for ((minTs, maxTs) in windows) {
        val rows =
            if (passbookDao != null) {
                passbookDao
                    .getBankSelfTransferCandidatesInWindow(minTs, maxTs)
                    .map { it.toDomain() }
            } else {
                val endExclusive = if (maxTs == Long.MAX_VALUE) Long.MAX_VALUE else maxTs + 1L
                repository
                    .observeTransactionsInWindow(minTs, endExclusive)
                    .first()
                    .filter { txn ->
                        txn.state == FinancialTransactionState.POSTED_EXPENSE &&
                            txn.accountKind == AccountKind.BANK_ACCOUNT &&
                            txn.pairedSourceSmsId == null
                    }
            }
        for (txn in rows) {
            byId[txn.id] = txn
        }
    }
    return byId.values.toList()
}

private suspend fun hasUnpairedOutOfOrderBankTransferConflict(
    extraction: com.mysmsapp.privatesms.intelligence.extractors.PassbookDeltaExtraction,
    delta: com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerDelta,
    maxPersistedTransactionTs: Long,
    repository: OfflinePassbookRepository,
): Boolean {
    if (maxPersistedTransactionTs <= 0L || extraction.bankSelfTransferTimestampsMillis.isEmpty()) return false
    val upsertedById = delta.upsertedTransactions.associateBy { it.id }
    val unpairedOutOfOrder =
        extraction.extractedTransactions.filter { txn ->
            txn.accountKind == AccountKind.BANK_ACCOUNT &&
                txn.occurredAtEpochMillis <= maxPersistedTransactionTs &&
                txn.id !in delta.deletedTransactionIds &&
                (upsertedById[txn.id]?.state ?: txn.state) == FinancialTransactionState.POSTED_EXPENSE
        }
    if (unpairedOutOfOrder.isEmpty()) return false
    val existingPairedTransfers =
        repository.getInternalTransferBankCandidates(
            deltaTimestampsMillis = unpairedOutOfOrder.map { it.occurredAtEpochMillis },
            windowMillis = PassbookLedgerEngine.TWENTY_FOUR_HOURS_MS,
        )
    if (existingPairedTransfers.isEmpty()) return false
    return hasPairedBankTransferConflict(
        unpairedOutOfOrder = unpairedOutOfOrder,
        existingPairedTransfers = existingPairedTransfers,
    )
}

private data class PairedTransferConflictKey(
    val amountPaise: Long,
    val normalizedCurrencyCode: String,
)

internal fun hasPairedBankTransferConflict(
    unpairedOutOfOrder: List<FinancialTransaction>,
    existingPairedTransfers: List<FinancialTransaction>,
): Boolean {
    if (unpairedOutOfOrder.isEmpty() || existingPairedTransfers.isEmpty()) return false
    val accountIdByKey = buildPairedTransferAccountIndex(existingPairedTransfers)
    if (accountIdByKey.isEmpty()) return false
    return unpairedOutOfOrder.any { incoming ->
        val key = PairedTransferConflictKey(incoming.amountPaise, incoming.currencyCode.uppercase(Locale.ROOT))
        if (!accountIdByKey.containsKey(key)) {
            false
        } else {
            val storedAccountId = accountIdByKey[key]
            storedAccountId == null || storedAccountId != incoming.accountId
        }
    }
}

private fun buildPairedTransferAccountIndex(existingPairedTransfers: List<FinancialTransaction>): Map<PairedTransferConflictKey, String?> {
    val accountIdByKey = HashMap<PairedTransferConflictKey, String?>()
    for (existing in existingPairedTransfers) {
        if (existing.pairedSourceSmsId == null) continue
        val key = PairedTransferConflictKey(existing.amountPaise, existing.currencyCode.uppercase(Locale.ROOT))
        if (!accountIdByKey.containsKey(key)) {
            accountIdByKey[key] = existing.accountId
        } else if (accountIdByKey[key] != existing.accountId) {
            accountIdByKey[key] = null
        }
    }
    return accountIdByKey
}

private fun mergeCandidateTimeWindows(
    timestampsMillis: List<Long>,
    windowMillis: Long,
): List<Pair<Long, Long>> {
    if (timestampsMillis.isEmpty()) return emptyList()
    val sorted = timestampsMillis.sorted()
    val merged = ArrayList<Pair<Long, Long>>()
    for (ts in sorted) {
        val minTs = if (ts < Long.MIN_VALUE + windowMillis) Long.MIN_VALUE else ts - windowMillis
        val maxTs = if (ts > Long.MAX_VALUE - windowMillis) Long.MAX_VALUE else ts + windowMillis
        if (merged.isEmpty() || minTs > merged.last().second) {
            merged.add(minTs to maxTs)
        } else {
            val prev = merged.removeAt(merged.lastIndex)
            merged.add(prev.first to maxOf(prev.second, maxTs))
        }
    }
    return merged
}

private fun collectAffectedAccountIds(
    extraction: com.mysmsapp.privatesms.intelligence.extractors.PassbookDeltaExtraction,
    candidates: List<com.mysmsapp.privatesms.core.model.FinancialTransaction>,
): Set<String> {
    val accountIds = LinkedHashSet<String>(extraction.affectedAccountIds)
    for (candidate in candidates) {
        if (candidate.accountId.isNotBlank()) {
            accountIds.add(candidate.accountId)
        }
        candidate.counterpartyAccountId?.takeIf { it.isNotBlank() }?.let(accountIds::add)
    }
    return accountIds
}

private fun computeIncrementalReferenceTime(
    newMessages: List<com.mysmsapp.privatesms.core.model.PassbookSmsRecord>,
    maxExistingAccountTs: Long,
    reconciliationCandidates: List<com.mysmsapp.privatesms.core.model.FinancialTransaction>,
    existingAccountTransactions: List<com.mysmsapp.privatesms.core.model.FinancialTransaction>,
    fallbackNowMs: Long,
): Long =
    maxOf(
        newMessages.maxOfOrNull { it.timestampEpochMillis } ?: 0L,
        maxExistingAccountTs,
        reconciliationCandidates.maxOfOrNull { it.occurredAtEpochMillis } ?: 0L,
        existingAccountTransactions.maxOfOrNull { it.occurredAtEpochMillis } ?: 0L,
    ).takeIf { it > 0L } ?: fallbackNowMs
