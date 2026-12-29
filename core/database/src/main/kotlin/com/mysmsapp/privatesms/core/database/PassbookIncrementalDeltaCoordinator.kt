package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.intelligence.extractors.PassbookDeltaExtraction
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerDelta
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import java.util.Locale

data class PassbookEligibilityDelta(
    val addedEligibleSmsIds: Set<String> = emptySet(),
    val removedEligibleSmsIds: Set<String> = emptySet(),
) {
    val isEmpty: Boolean
        get() = addedEligibleSmsIds.isEmpty() && removedEligibleSmsIds.isEmpty()

    val totalChangedCount: Int
        get() = addedEligibleSmsIds.size + removedEligibleSmsIds.size

    companion object {
        val EMPTY = PassbookEligibilityDelta()
    }
}

sealed interface PassbookIncrementalDeltaResult {
    data object NoOp : PassbookIncrementalDeltaResult

    data object RequiresFullRebuild : PassbookIncrementalDeltaResult

    data class Applied(
        val delta: PassbookLedgerDelta,
    ) : PassbookIncrementalDeltaResult
}

/**
 * Shared coordinator for ID-scoped incremental Passbook ledger synchronization used by both
 * telephony batch ingestion and inbox triage / rule rematerialization.
 */
class PassbookIncrementalDeltaCoordinator(
    private val passbookRepository: OfflinePassbookRepository,
    private val ledgerEngine: PassbookLedgerEngine,
    private val passbookDao: PassbookDao? = null,
) {
    private val effectiveDao: PassbookDao
        get() = passbookDao ?: passbookRepository.dao

    suspend fun syncEligibilityDelta(
        delta: PassbookEligibilityDelta,
        nowMs: Long,
        forceFullRebuild: Boolean = false,
    ): PassbookIncrementalDeltaResult {
        if (delta.isEmpty) return PassbookIncrementalDeltaResult.NoOp
        if (forceFullRebuild || delta.totalChangedCount > MAX_INCREMENTAL_DELTA_SMS) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }
        if (passbookRepository.pruneHiddenSuppressedMessages() > 0) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }
        val initialAccounts = passbookRepository.getAccountsSnapshot()
        if (initialAccounts.isEmpty()) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }

        val removalResult =
            if (delta.removedEligibleSmsIds.isNotEmpty()) {
                applyRemovedEligibleSms(delta.removedEligibleSmsIds, initialAccounts, nowMs)
            } else {
                PassbookIncrementalDeltaResult.NoOp
            }
        if (removalResult == PassbookIncrementalDeltaResult.RequiresFullRebuild) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }
        if (delta.addedEligibleSmsIds.isEmpty()) {
            return removalResult
        }

        val accountsForAdd =
            if (removalResult is PassbookIncrementalDeltaResult.Applied) {
                passbookRepository.getAccountsSnapshot()
            } else {
                initialAccounts
            }
        if (accountsForAdd.isEmpty()) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }
        return applyAddedEligibleSms(
            addedSmsIds = delta.addedEligibleSmsIds.toList(),
            existingAccounts = accountsForAdd,
            nowMs = nowMs,
        )
    }

    suspend fun applyAddedEligibleSms(
        addedSmsIds: List<String>,
        existingAccounts: List<FinancialAccountRef>,
        nowMs: Long,
    ): PassbookIncrementalDeltaResult {
        if (addedSmsIds.isEmpty()) return PassbookIncrementalDeltaResult.NoOp
        val deltaInputs = loadDeltaExtractionInputs(addedSmsIds)
        val newMessages = deltaInputs.messages
        if (newMessages.isEmpty()) return PassbookIncrementalDeltaResult.NoOp

        val extraction =
            ledgerEngine.extractDeltaCandidates(
                newMessages = newMessages,
                alreadyGated = deltaInputs.alreadyGated,
                alreadyGatedSmsIds = deltaInputs.alreadyGatedSmsIds,
            )
        if (extraction.extractedTransactions.isEmpty()) return PassbookIncrementalDeltaResult.NoOp

        val maxExistingAccountTs = existingAccounts.maxOfOrNull { it.lastSmsTimestampMillis } ?: 0L
        val maxPersistedTransactionTs =
            passbookRepository.getMaxPersistedTransactionTimestampMillis(excludeSourceSmsIds = addedSmsIds)
        if (
            ledgerEngine.requiresFullRebuildForOutOfOrderDelta(
                extractedTransactions = extraction.extractedTransactions,
                persistedAccounts = existingAccounts,
                maxPersistedTransactionTimestampMillis = maxPersistedTransactionTs,
            )
        ) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }

        val delta =
            reconcileAddedExtraction(
                addedSmsIds = addedSmsIds,
                newMessages = newMessages,
                extraction = extraction,
                existingAccounts = existingAccounts,
                maxBaselineTs = maxOf(maxExistingAccountTs, maxPersistedTransactionTs),
                nowMs = nowMs,
            )
        if (hasUnpairedOutOfOrderBankTransferConflict(extraction, delta, maxPersistedTransactionTs)) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }
        if (delta.isEmpty) {
            return PassbookIncrementalDeltaResult.NoOp
        }
        passbookRepository.persistDerivedLedgerDelta(
            accounts = delta.upsertedAccounts,
            transactions = delta.upsertedTransactions,
            reminders = delta.upsertedReminders,
            deletedTransactionIds = delta.deletedTransactionIds,
            deletedAccountIds = delta.deletedAccountIds,
            obsoleteReminderLinkedTransactionIds = delta.obsoleteReminderLinkedTransactionIds,
            nowMillis = nowMs,
            pruneHiddenSuppressed = false,
        )
        return PassbookIncrementalDeltaResult.Applied(delta)
    }

    private suspend fun loadDeltaExtractionInputs(addedSmsIds: List<String>): DeltaExtractionInputs {
        if (!ledgerEngine.hasActiveCustomSmsRules()) {
            return DeltaExtractionInputs(
                messages = passbookRepository.getFinancialEligibleMessagesByIds(addedSmsIds),
                alreadyGated = true,
                alreadyGatedSmsIds = emptySet(),
            )
        }
        val candidates = passbookRepository.getPassbookDeltaCandidateMessagesByIds(addedSmsIds)
        if (candidates.isEmpty()) {
            return DeltaExtractionInputs(
                messages = emptyList(),
                alreadyGated = false,
                alreadyGatedSmsIds = emptySet(),
            )
        }
        val messages = ArrayList<PassbookSmsRecord>(candidates.size)
        val alreadyGatedSmsIds = HashSet<String>(candidates.size)
        for (candidate in candidates) {
            if (candidate.isBuiltInEligible) {
                messages.add(candidate.record)
                alreadyGatedSmsIds.add(candidate.record.smsId)
            } else if (ledgerEngine.matchesAnyCustomSmsRuleSender(candidate.record.senderAddress)) {
                messages.add(candidate.record)
            }
        }
        return DeltaExtractionInputs(
            messages = messages,
            alreadyGated = false,
            alreadyGatedSmsIds = alreadyGatedSmsIds,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun reconcileAddedExtraction(
        addedSmsIds: List<String>,
        newMessages: List<PassbookSmsRecord>,
        extraction: PassbookDeltaExtraction,
        existingAccounts: List<FinancialAccountRef>,
        maxBaselineTs: Long,
        nowMs: Long,
    ): PassbookLedgerDelta {
        val addedSmsIdSet = addedSmsIds.toHashSet()
        val candidates =
            loadIncrementalReconciliationCandidates(extraction)
                .filter { it.sourceSmsId !in addedSmsIdSet }
        val existingAccountTransactions =
            passbookRepository
                .getTransactionsByAccountIds(collectAffectedAccountIds(extraction, candidates))
                .filter { it.sourceSmsId !in addedSmsIdSet }
        val overrides = passbookRepository.getUserOverridesSnapshot()
        val referenceTime =
            computeIncrementalReferenceTime(
                newMessages = newMessages,
                maxExistingAccountTs = maxBaselineTs,
                reconciliationCandidates = candidates,
                existingAccountTransactions = existingAccountTransactions,
                fallbackNowMs = nowMs,
            )
        return ledgerEngine.reconcileIncrementalDelta(
            extractedTransactions = extraction.extractedTransactions,
            reconciliationCandidates = candidates,
            existingAccountTransactions = existingAccountTransactions,
            existingAccounts = existingAccounts,
            userOverrides = overrides,
            referenceTimeEpochMillis = referenceTime,
        )
    }

    private suspend fun applyRemovedEligibleSms(
        removedSmsIds: Set<String>,
        existingAccounts: List<FinancialAccountRef>,
        nowMs: Long,
    ): PassbookIncrementalDeltaResult {
        val removedTransactions = loadTransactionsBySourceOrPairedSmsIds(effectiveDao, removedSmsIds)
        val removedReminders = loadRemindersBySourceSmsIds(effectiveDao, removedSmsIds)
        if (removedTransactions.isEmpty() && removedReminders.isEmpty()) {
            return PassbookIncrementalDeltaResult.NoOp
        }

        val deletedTxnIds = removedTransactions.map { it.id }.distinct()
        val deletedTxnIdSet = deletedTxnIds.toHashSet()
        val maxRemainingTxnTs =
            passbookRepository.getMaxPersistedTransactionTimestampMillis(excludeSourceSmsIds = removedSmsIds)
        if (
            !isSafeForIncrementalRemoval(
                removedSmsIds = removedSmsIds,
                removedTransactions = removedTransactions,
                removedReminders = removedReminders,
                deletedTxnIds = deletedTxnIds,
                deletedTxnIdSet = deletedTxnIdSet,
                maxRemainingTxnTs = maxRemainingTxnTs,
            )
        ) {
            return PassbookIncrementalDeltaResult.RequiresFullRebuild
        }

        return persistIncrementalRemoval(
            removedTransactions = removedTransactions,
            removedReminders = removedReminders,
            deletedTxnIds = deletedTxnIds,
            deletedTxnIdSet = deletedTxnIdSet,
            existingAccounts = existingAccounts,
            referenceTime = maxRemainingTxnTs.takeIf { it > 0L } ?: nowMs,
            nowMs = nowMs,
        )
    }

    @Suppress("LongParameterList")
    private suspend fun persistIncrementalRemoval(
        removedTransactions: List<FinancialTransaction>,
        removedReminders: List<SmartReminderItem>,
        deletedTxnIds: List<String>,
        deletedTxnIdSet: Set<String>,
        existingAccounts: List<FinancialAccountRef>,
        referenceTime: Long,
        nowMs: Long,
    ): PassbookIncrementalDeltaResult {
        val affectedAccountIds = collectRemovedAffectedAccountIds(removedTransactions)
        val recomputeAccountIds = LinkedHashSet(affectedAccountIds)
        for (account in existingAccounts) {
            if (account.accountKind.isCreditCard && account.billingCycleDay != null) {
                recomputeAccountIds.add(account.accountId)
            }
        }
        val remainingAccountTxns =
            passbookRepository
                .getTransactionsByAccountIds(recomputeAccountIds)
                .filter { it.id !in deletedTxnIdSet }
        val persistedAffectedAccounts = passbookRepository.getAccountsByIds(recomputeAccountIds)
        val overrides = passbookRepository.getUserOverridesSnapshot()
        val recomputedAccounts =
            ledgerEngine.recomputeAccountsFromPersistedRows(
                transactions = remainingAccountTxns,
                persistedAccounts = persistedAffectedAccounts,
                userOverrides = overrides,
                referenceTimeEpochMillis = referenceTime,
            )
        val recomputedById = recomputedAccounts.associateBy { it.accountId }
        val persistedById = persistedAffectedAccounts.associateBy { it.accountId }
        val deletedAccountIds = affectedAccountIds.filterTo(LinkedHashSet()) { it !in recomputedById }
        val upsertedAccounts =
            recomputedAccounts.filter { account ->
                account.accountId !in deletedAccountIds && persistedById[account.accountId] != account
            }
        val deletedReminderIds = removedReminders.map { it.reminderId }.distinct()

        passbookRepository.cleanupReceiptsForTransactionIds(deletedTxnIds)
        passbookRepository.persistDerivedLedgerDelta(
            accounts = upsertedAccounts,
            deletedTransactionIds = deletedTxnIds,
            deletedAccountIds = deletedAccountIds,
            deletedReminderIds = deletedReminderIds,
            obsoleteReminderLinkedTransactionIds = deletedTxnIds,
            nowMillis = nowMs,
            pruneHiddenSuppressed = false,
        )
        return PassbookIncrementalDeltaResult.Applied(
            PassbookLedgerDelta(
                upsertedTransactions = emptyList(),
                upsertedAccounts = upsertedAccounts,
                upsertedReminders = emptyList(),
                deletedTransactionIds = deletedTxnIdSet,
                deletedAccountIds = deletedAccountIds,
                obsoleteReminderLinkedTransactionIds = deletedTxnIdSet,
            ),
        )
    }

    @Suppress("LongParameterList")
    private suspend fun isSafeForIncrementalRemoval(
        removedSmsIds: Set<String>,
        removedTransactions: List<FinancialTransaction>,
        removedReminders: List<SmartReminderItem>,
        deletedTxnIds: List<String>,
        deletedTxnIdSet: Set<String>,
        maxRemainingTxnTs: Long,
    ): Boolean {
        val hasUnsafeTxnLink =
            removedTransactions.any { txn ->
                txn.sourceSmsId !in removedSmsIds ||
                    txn.pairedSourceSmsId != null ||
                    txn.supersededByTransactionId != null ||
                    txn.matchedMandateId != null ||
                    txn.state == FinancialTransactionState.UPCOMING_MANDATE
            }
        if (hasUnsafeTxnLink) return false
        if (removedReminders.any { it.linkedTransactionId !in deletedTxnIdSet }) return false
        if (countSupersededMandates(effectiveDao, deletedTxnIds) > 0) return false

        val rrns = removedTransactions.mapNotNull { it.rrn?.takeIf(String::isNotBlank) }.distinct()
        if (rrns.isNotEmpty() && passbookRepository.getTransactionsByRrns(rrns).any { it.id !in deletedTxnIdSet }) {
            return false
        }

        val maxRemovedTs = removedTransactions.maxOfOrNull { it.occurredAtEpochMillis } ?: 0L
        if (maxRemovedTs > maxRemainingTxnTs && passbookRepository.getReconcilableUpcomingMandates().isNotEmpty()) {
            return false
        }
        return true
    }

    private suspend fun loadIncrementalReconciliationCandidates(extraction: PassbookDeltaExtraction): List<FinancialTransaction> {
        val rrnCandidates =
            if (extraction.rrns.isNotEmpty()) {
                passbookRepository.getTransactionsByRrns(extraction.rrns)
            } else {
                emptyList()
            }
        val transferCandidates =
            if (extraction.cardBillReceiptTimestampsMillis.isNotEmpty()) {
                passbookRepository.getInternalTransferBankCandidates(
                    deltaTimestampsMillis = extraction.cardBillReceiptTimestampsMillis,
                    counterpartyLast4Values = extraction.cardBillReceiptLast4Values,
                )
            } else {
                emptyList()
            }
        val bankSelfTransferCandidates =
            loadBankSelfTransferWindowCandidates(extraction.bankSelfTransferTimestampsMillis)
        val reconcilableMandates = passbookRepository.getReconcilableUpcomingMandates()
        return (rrnCandidates + transferCandidates + bankSelfTransferCandidates + reconcilableMandates)
            .distinctBy { it.id }
    }

    private suspend fun loadBankSelfTransferWindowCandidates(timestampsMillis: List<Long>): List<FinancialTransaction> {
        if (timestampsMillis.isEmpty()) return emptyList()
        val windows = mergeCandidateTimeWindows(timestampsMillis, PassbookLedgerEngine.TWENTY_FOUR_HOURS_MS)
        val byId = LinkedHashMap<String, FinancialTransaction>()
        for ((minTs, maxTs) in windows) {
            val rows = effectiveDao.getBankSelfTransferCandidatesInWindow(minTs, maxTs).map { it.toDomain() }
            for (txn in rows) {
                byId[txn.id] = txn
            }
        }
        return byId.values.toList()
    }

    private suspend fun hasUnpairedOutOfOrderBankTransferConflict(
        extraction: PassbookDeltaExtraction,
        delta: PassbookLedgerDelta,
        maxPersistedTransactionTs: Long,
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
            passbookRepository.getInternalTransferBankCandidates(
                deltaTimestampsMillis = unpairedOutOfOrder.map { it.occurredAtEpochMillis },
                windowMillis = PassbookLedgerEngine.TWENTY_FOUR_HOURS_MS,
            )
        return hasPairedBankTransferConflict(
            unpairedOutOfOrder = unpairedOutOfOrder,
            existingPairedTransfers = existingPairedTransfers,
        )
    }

    companion object {
        const val MAX_INCREMENTAL_DELTA_SMS = 100
        private const val QUERY_CHUNK_SIZE = 450

        fun hasPairedBankTransferConflict(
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

        private suspend fun loadTransactionsBySourceOrPairedSmsIds(
            dao: PassbookDao,
            smsIds: Collection<String>,
        ): List<FinancialTransaction> {
            val distinctIds = smsIds.filter { it.isNotBlank() }.distinct()
            if (distinctIds.isEmpty()) return emptyList()
            return distinctIds
                .chunked(QUERY_CHUNK_SIZE)
                .flatMap { chunk -> dao.getTransactionsBySourceOrPairedSmsIds(chunk) }
                .distinctBy { it.id }
                .map { it.toDomain() }
        }

        private suspend fun loadRemindersBySourceSmsIds(
            dao: PassbookDao,
            smsIds: Collection<String>,
        ): List<SmartReminderItem> {
            val distinctIds = smsIds.filter { it.isNotBlank() }.distinct()
            if (distinctIds.isEmpty()) return emptyList()
            return distinctIds
                .chunked(QUERY_CHUNK_SIZE)
                .flatMap { chunk -> dao.getRemindersBySourceSmsIds(chunk) }
                .distinctBy { it.reminderId }
                .map { it.toDomain() }
        }

        private suspend fun countSupersededMandates(
            dao: PassbookDao,
            transactionIds: Collection<String>,
        ): Int {
            val distinctIds = transactionIds.filter { it.isNotBlank() }.distinct()
            if (distinctIds.isEmpty()) return 0
            return distinctIds
                .chunked(QUERY_CHUNK_SIZE)
                .sumOf { chunk -> dao.countMandatesSupersededByTransactionIds(chunk) }
        }
    }
}

private data class DeltaExtractionInputs(
    val messages: List<PassbookSmsRecord>,
    val alreadyGated: Boolean,
    val alreadyGatedSmsIds: Set<String>,
)

private data class PairedTransferConflictKey(
    val amountPaise: Long,
    val normalizedCurrencyCode: String,
)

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
    extraction: PassbookDeltaExtraction,
    candidates: List<FinancialTransaction>,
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

private fun collectRemovedAffectedAccountIds(removedTransactions: List<FinancialTransaction>): Set<String> {
    val accountIds = LinkedHashSet<String>()
    for (txn in removedTransactions) {
        if (txn.accountId.isNotBlank()) {
            accountIds.add(txn.accountId)
        }
        txn.counterpartyAccountId?.takeIf { it.isNotBlank() }?.let(accountIds::add)
    }
    return accountIds
}

private fun computeIncrementalReferenceTime(
    newMessages: List<PassbookSmsRecord>,
    maxExistingAccountTs: Long,
    reconciliationCandidates: List<FinancialTransaction>,
    existingAccountTransactions: List<FinancialTransaction>,
    fallbackNowMs: Long,
): Long =
    maxOf(
        newMessages.maxOfOrNull { it.timestampEpochMillis } ?: 0L,
        maxExistingAccountTs,
        reconciliationCandidates.maxOfOrNull { it.occurredAtEpochMillis } ?: 0L,
        existingAccountTransactions.maxOfOrNull { it.occurredAtEpochMillis } ?: 0L,
    ).takeIf { it > 0L } ?: fallbackNowMs
