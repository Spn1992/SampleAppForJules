package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
import com.mysmsapp.privatesms.core.common.parseKeepArchivedChatsArchived
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.CompiledBlockRuleSnapshot
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleRepository
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookIncrementalDeltaCoordinator
import com.mysmsapp.privatesms.core.database.PassbookIncrementalDeltaResult
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialTransaction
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
import com.mysmsapp.privatesms.feature.finance.PassbookTransactionVisibilityFilter
import com.mysmsapp.privatesms.intelligence.extractors.BillReminderReconciler
import com.mysmsapp.privatesms.intelligence.extractors.DeliveryReminderReconciler
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicSmartCardExtractor
import com.mysmsapp.privatesms.intelligence.extractors.OpenBillReminderCandidate
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractorBoundary
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.ZoneId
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
    private val customSmsParserRuleRepository: CustomSmsParserRuleRepository? = null,
    private val blockRuleMatcher: BlockRuleMatcher = scopedInboxRepository.blockRuleMatcher,
    private val appMetadataDao: AppMetadataDao? = null,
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
        customSmsParserRuleRepository: CustomSmsParserRuleRepository,
        blockRuleMatcher: BlockRuleMatcher,
        appMetadataDao: AppMetadataDao,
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
        customSmsParserRuleRepository = customSmsParserRuleRepository,
        blockRuleMatcher = blockRuleMatcher,
        appMetadataDao = appMetadataDao,
    )

    private val passbookDeltaCoordinator =
        PassbookIncrementalDeltaCoordinator(
            passbookRepository = offlinePassbookRepository,
            ledgerEngine = ledgerEngine,
            passbookDao = passbookDao,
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
    private val deliveryReminderReconciler = DeliveryReminderReconciler()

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
        hydrateCustomSmsRules()
        recordPassbookDirtyState(evaluated, previouslyFinancialSmsIds)
        autoUnarchiveThreadsForNewMessages(visibleMessages, nowMs)
        val blockRuleSnapshot =
            if (scheduleCoordinator != null && evaluated.isNotEmpty()) {
                blockRuleMatcher.loadCompiledSnapshot()
            } else {
                CompiledBlockRuleSnapshot.EMPTY
            }
        extractSmartCards(evaluated, nowMs, blockRuleSnapshot)
        reconcileDeliveredPackageReminders(
            coordinator = scheduleCoordinator,
            offlinePassbookRepository = offlinePassbookRepository,
            deliveryReminderReconciler = deliveryReminderReconciler,
            evaluated = evaluated,
            nowMs = nowMs,
            blockRuleMatcher = blockRuleMatcher,
            blockRuleSnapshot = blockRuleSnapshot,
        )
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
            if (isPassbookEligibleDecision(item.decision) || isCustomRulePassbookCandidate(item)) {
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
        val keepArchivedChatsArchived =
            parseKeepArchivedChatsArchived(
                appMetadataDao?.getByKey(KEY_KEEP_ARCHIVED_CHATS_ARCHIVED)?.metadataValue,
            )
        if (keepArchivedChatsArchived) return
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
        blockRuleSnapshot: CompiledBlockRuleSnapshot,
    ) {
        val coordinator = scheduleCoordinator ?: return

        val requests = mutableListOf<ExtractedReminderRequest>()
        for (record in evaluated) {
            if (!isEligibleForSmartCardExtraction(record, blockRuleSnapshot)) continue

            val extracted =
                smartCardExtractor.extract(
                    input =
                        SmartCardInput(
                            smsId = record.sms.messageId,
                            sender = record.sms.sender,
                            body = record.sms.body,
                            timestampEpochMillis = record.sms.timestampEpochMs,
                            parsedHeader = record.decision.traiHeader,
                            zoneId = zoneIdProvider(),
                        ),
                    nowEpochMillis = nowMs,
                ) ?: continue
            requests += buildExtractedReminderRequest(extracted, record.sms.timestampEpochMs)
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

    internal fun isEligibleForSmartCardExtraction(
        record: com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage,
        blockRuleSnapshot: CompiledBlockRuleSnapshot,
    ): Boolean =
        record.decision.phishingBanner == null &&
            record.decision.category != SmsCategory.SPAM &&
            record.decision.traiHeader.suffix != TraiSuffix.P &&
            !blockRuleMatcher.isBlocked(
                snapshot = blockRuleSnapshot,
                senderAddress = record.sms.sender,
                messageBody = record.sms.body,
                isSavedContact = record.sms.isSavedContact,
            )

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
        hydrateCustomSmsRules()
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
        val inputs =
            offlinePassbookRepository.loadPassbookRebuildInputs(
                hasActiveCustomSmsRules = ledgerEngine.hasActiveCustomSmsRules(),
                matchesCustomSmsRuleSender = ledgerEngine::matchesAnyCustomSmsRuleSender,
            )
        val overrides = offlinePassbookRepository.getUserOverridesSnapshot()
        val persistedAccounts = offlinePassbookRepository.getAccountsSnapshot()
        val referenceTime = inputs.messages.maxOfOrNull { it.timestampEpochMillis } ?: nowMs
        val summary =
            if (inputs.alreadyGatedSmsIds.isEmpty()) {
                ledgerEngine.processCorpus(
                    messages = inputs.messages,
                    userOverrides = overrides,
                    referenceTimeEpochMillis = referenceTime,
                    alreadyGated = inputs.alreadyGated,
                    persistedAccounts = persistedAccounts,
                )
            } else {
                ledgerEngine.processCorpus(
                    messages = inputs.messages,
                    userOverrides = overrides,
                    referenceTimeEpochMillis = referenceTime,
                    alreadyGated = inputs.alreadyGated,
                    persistedAccounts = persistedAccounts,
                    alreadyGatedSmsIds = inputs.alreadyGatedSmsIds,
                )
            }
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
        when (
            val result =
                passbookDeltaCoordinator.applyAddedEligibleSms(
                    addedSmsIds = dirtySmsIds,
                    existingAccounts = existingAccounts,
                    nowMs = nowMs,
                )
        ) {
            PassbookIncrementalDeltaResult.NoOp -> Unit
            PassbookIncrementalDeltaResult.RequiresFullRebuild ->
                evaluateBudgetAlertsIfApplicable(nowMs, runFullPassbookRebuild(nowMs), dirtySmsIds)
            is PassbookIncrementalDeltaResult.Applied -> {
                reconcilePaidBillReminders(
                    settledTransactions = result.delta.upsertedTransactions,
                    nowMs = nowMs,
                )
                evaluateBudgetAlertsIfApplicable(nowMs, result.delta.upsertedTransactions, dirtySmsIds)
            }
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

    private suspend fun reconcilePaidBillReminders(
        settledTransactions: List<FinancialTransaction>,
        nowMs: Long,
    ) {
        val coordinator = scheduleCoordinator ?: return
        if (settledTransactions.isEmpty()) return
        runCatching {
            val visibleTransactions = filterVisibleTransactions(settledTransactions)
            if (visibleTransactions.isEmpty()) return@runCatching
            val openBillBundles = coordinator.getOpenBillRemindersWithPaymentsForReconciliation()
            if (openBillBundles.isEmpty()) return@runCatching
            val billSmsIds =
                openBillBundles
                    .mapNotNull { bundle ->
                        bundle.reminder.sourceMessageId
                            ?.takeIf { it > 0L }
                            ?.let { "sms:$it" }
                    }.distinct()
            val billSmsTimestampsById =
                if (billSmsIds.isEmpty()) {
                    emptyMap()
                } else {
                    offlinePassbookRepository
                        .getSmsByIds(billSmsIds)
                        .associate { record -> record.smsId to record.timestampEpochMillis }
                }
            val candidates = buildOpenBillReminderCandidates(openBillBundles, billSmsTimestampsById)
            val matches =
                billReminderReconciler.reconcile(
                    openReminders = candidates,
                    transactions = visibleTransactions,
                )
            if (matches.isNotEmpty()) {
                val paymentsByReminderId =
                    matches.groupBy(
                        keySelector = { it.reminderId },
                        valueTransform = { match ->
                            AutoReconciledBillPayment(
                                matchedTransactionId = match.matchedTransactionId,
                                paymentEpochMillis = match.matchedPaymentEpochMillis,
                                amountPaise = match.matchedAmountPaise.takeIf { it > 0L },
                            )
                        },
                    )
                coordinator.recordAutoReconciledBillPayments(
                    paymentsByReminderId = paymentsByReminderId,
                    nowEpochMillis = nowMs,
                )
            }
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }
    }

    private suspend fun filterVisibleTransactions(settledTransactions: List<FinancialTransaction>): List<FinancialTransaction> {
        val metadataDao = appMetadataDao ?: return settledTransactions
        val visibilityCriteria = PassbookTransactionVisibilityFilter.readVisibilityCriteria(metadataDao)
        return PassbookTransactionVisibilityFilter.filterVisibleTransactions(
            transactions = settledTransactions,
            criteria = visibilityCriteria,
        )
    }

    private fun buildOpenBillReminderCandidates(
        openBillBundles: List<com.mysmsapp.privatesms.core.database.ReminderWithSchedules>,
        billSmsTimestampsById: Map<String, Long>,
    ): List<OpenBillReminderCandidate> =
        openBillBundles.map { bundle ->
            val entity = bundle.reminder
            val status =
                runCatching { ReminderStatus.valueOf(entity.status) }
                    .getOrDefault(ReminderStatus.ACTIVE)
            val billSmsTimestamp =
                entity.sourceMessageId
                    ?.takeIf { it > 0L }
                    ?.let { msgId -> billSmsTimestampsById["sms:$msgId"] }
                    ?: entity.createdAtEpochMillis
            val reconciledTxnIds =
                bundle.payments
                    .mapNotNull { it.linkedTransactionId?.takeIf(String::isNotBlank) }
                    .toSet()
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
                paidAmountPaise = bundle.paidAmountPaise,
                reconciledTransactionIds = reconciledTxnIds,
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

    private suspend fun hydrateCustomSmsRules() {
        customSmsParserRuleRepository?.syncRulesIntoEngine()
    }

    private fun isPassbookEligibleDecision(decision: ClassificationDecision): Boolean =
        decision.passbookEligible && decision.phishingBanner == null

    private fun isCustomRulePassbookCandidate(item: com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage): Boolean =
        item.decision.phishingBanner == null &&
            ledgerEngine.matchesAnyCustomSmsRuleSender(item.sms.sender)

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

internal fun hasPairedBankTransferConflict(
    unpairedOutOfOrder: List<FinancialTransaction>,
    existingPairedTransfers: List<FinancialTransaction>,
): Boolean =
    PassbookIncrementalDeltaCoordinator.hasPairedBankTransferConflict(
        unpairedOutOfOrder = unpairedOutOfOrder,
        existingPairedTransfers = existingPairedTransfers,
    )
