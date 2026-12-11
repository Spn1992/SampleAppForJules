package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.database.SettledPassbookRepository
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.PassbookReviewCandidateKind
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PassbookTagRule
import com.mysmsapp.privatesms.core.model.PassbookTagRuleAction
import com.mysmsapp.privatesms.core.model.SettledFinancialTransaction
import com.mysmsapp.privatesms.core.model.SettledLedgerClassification
import com.mysmsapp.privatesms.core.model.SettledPassbookSummary
import com.mysmsapp.privatesms.intelligence.extractors.SettledRrnBenchmarkCorpus
import com.mysmsapp.privatesms.intelligence.extractors.SettledRrnLedgerEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SettledLedgerFilter(val label: String) {
    ALL("All"),
    EXPENSES("Expenses"),
    RUPAY_UPI("RuPay UPI"),
    TRANSFERS("Transfers"),
}

data class SettledRrnPassbookUiState(
    val messages: List<IncomingSms>,
    val viewerMessages: List<PassbookSmsRecord>,
    val savedRules: Map<String, PassbookTagRule>,
    val summary: SettledPassbookSummary,
    val hideBalances: Boolean = false,
    val showFilterChips: Boolean = false,
    val activeFilter: SettledLedgerFilter = SettledLedgerFilter.ALL,
    val highlightedSmsId: String? = null,
    val statusAnnouncement: String? = null,
) {
    val filteredConfirmedTransactions: List<SettledFinancialTransaction>
        get() = when (activeFilter) {
            SettledLedgerFilter.ALL -> summary.confirmedTransactions
            SettledLedgerFilter.EXPENSES -> summary.confirmedTransactions.filter {
                it.classification == SettledLedgerClassification.SETTLED_EXPENSE
            }
            SettledLedgerFilter.RUPAY_UPI -> summary.confirmedTransactions.filter {
                it.classification == SettledLedgerClassification.RUPAY_CARD_SPEND
            }
            SettledLedgerFilter.TRANSFERS -> summary.confirmedTransactions.filter {
                it.classification == SettledLedgerClassification.SELF_TRANSFER
            }
        }
}

/**
 * Offline state holder for the Settled RRN Passbook (`SPEC.md` Sections 4.2, 4.6, and 6).
 *
 * - Runs deterministic `< 5 ms` per-SMS settled-RRN extraction with zero background reconciliation jobs.
 * - Persists each `"Mark as Transfer"`, `"Link RuPay Card"`, or `"Keep as Expense"` confirmation as a
 *   reusable VPA or `last4` rule in SQLCipher on an IO dispatcher (zero main-thread DB initialization).
 * - Preserves all raw SMS messages (including dropped pre-debit and mandate alerts) in `viewerMessages`
 *   for `Transactions` / `All Messages` and offline search.
 */
class SettledRrnPassbookViewModel(
    initialMessages: List<IncomingSms> = SettledRrnBenchmarkCorpus.fifteenSmsNovember2026(),
    initialSavedRules: Map<String, PassbookTagRule> = emptyMap(),
    private val monthLabelOverride: String? = "Nov 2026",
    private val ledgerEngine: SettledRrnLedgerEngine = SettledRrnLedgerEngine(),
    private val repositoryProvider: (() -> SettledPassbookRepository)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val _uiState: MutableStateFlow<SettledRrnPassbookUiState> = MutableStateFlow(
        buildInitialState(initialMessages, initialSavedRules),
    )
    val uiState: StateFlow<SettledRrnPassbookUiState> = _uiState.asStateFlow()

    init {
        if (repositoryProvider != null) {
            scope.launch {
                val repo = resolveRepositoryOrNull() ?: return@launch
                val persistedRules = repo.loadSavedRules()
                if (persistedRules.isNotEmpty()) {
                    val merged = _uiState.value.savedRules + persistedRules
                    val recomputed = ledgerEngine.summarize(
                        messages = _uiState.value.messages,
                        savedRules = merged,
                        monthLabelOverride = monthLabelOverride,
                    )
                    _uiState.update { current ->
                        current.copy(
                            savedRules = merged,
                            summary = recomputed,
                        )
                    }
                    repo.persistSummary(recomputed, nowEpochMillisProvider())
                } else {
                    repo.persistSummary(_uiState.value.summary, nowEpochMillisProvider())
                }
            }
        }
    }

    fun toggleHideBalances() {
        _uiState.update { state ->
            val nextHidden = !state.hideBalances
            state.copy(
                hideBalances = nextHidden,
                statusAnnouncement = if (nextHidden) "Balances hidden" else "Balances visible",
            )
        }
    }

    fun toggleFilterBar() {
        _uiState.update { it.copy(showFilterChips = !it.showFilterChips) }
    }

    fun selectFilter(filter: SettledLedgerFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
    }

    fun highlightSourceSms(smsId: String?) {
        _uiState.update { it.copy(highlightedSmsId = smsId) }
    }

    fun markAsTransfer(sourceSmsIdOrTxnId: String) {
        val txn = findTransaction(sourceSmsIdOrTxnId) ?: return
        val now = nowEpochMillisProvider()
        val rule = if (txn.vpaHandle != null) {
            PassbookTagRule.createVpaRule(
                vpaHandle = txn.vpaHandle!!,
                action = PassbookTagRuleAction.MARK_AS_TRANSFER,
                nowEpochMillis = now,
            )
        } else {
            PassbookTagRule.createCardLast4Rule(
                last4 = txn.counterpartyLast4 ?: txn.last4,
                action = PassbookTagRuleAction.MARK_AS_TRANSFER,
                nowEpochMillis = now,
            )
        }
        applyAndPersistRule(
            rule = rule,
            announcement = "Rule saved: ${txn.vpaHandle ?: "··${rule.normalizedPattern}"} marked as Self-Transfer",
        )
    }

    fun linkRuPayCard(sourceSmsIdOrTxnId: String) {
        val txn = findTransaction(sourceSmsIdOrTxnId) ?: return
        val now = nowEpochMillisProvider()
        val cardLabel = if (txn.institution.contains("RuPay", ignoreCase = true)) {
            txn.institution
        } else {
            "${txn.institution.removeSuffix(" Bank").removeSuffix(" Card").trim()} RuPay Card"
        }
        val rule = PassbookTagRule.createCardLast4Rule(
            last4 = txn.last4,
            action = PassbookTagRuleAction.LINK_RUPAY_CARD,
            targetInstitutionLabel = cardLabel,
            nowEpochMillis = now,
        )
        applyAndPersistRule(
            rule = rule,
            announcement = "Linked $cardLabel ··${txn.last4} for RuPay UPI alerts",
        )
    }

    fun keepAsExpense(sourceSmsIdOrTxnId: String) {
        val txn = findTransaction(sourceSmsIdOrTxnId) ?: return
        val now = nowEpochMillisProvider()
        val rule = when {
            txn.reviewCandidateKind == PassbookReviewCandidateKind.RUPAY_CARD_LINK ->
                PassbookTagRule.createCardLast4Rule(
                    last4 = txn.last4,
                    action = PassbookTagRuleAction.KEEP_AS_EXPENSE,
                    nowEpochMillis = now,
                )
            txn.vpaHandle != null ->
                PassbookTagRule.createVpaRule(
                    vpaHandle = txn.vpaHandle!!,
                    action = PassbookTagRuleAction.KEEP_AS_EXPENSE,
                    nowEpochMillis = now,
                )
            else ->
                PassbookTagRule.createCardLast4Rule(
                    last4 = txn.last4,
                    action = PassbookTagRuleAction.KEEP_AS_EXPENSE,
                    nowEpochMillis = now,
                )
        }
        applyAndPersistRule(
            rule = rule,
            announcement = "Rule saved: kept ${txn.merchantDisplayName} as settled expense",
        )
    }

    fun appendIncomingMessages(
        newMessages: List<IncomingSms>,
        newMonthLabelOverride: String? = monthLabelOverride,
    ) {
        _uiState.update { current ->
            val combined = (current.messages + newMessages).distinctBy { it.messageId }
            val recomputed = ledgerEngine.summarize(
                messages = combined,
                savedRules = current.savedRules,
                monthLabelOverride = newMonthLabelOverride,
            )
            persistSummaryAsync(recomputed)
            current.copy(
                messages = combined,
                viewerMessages = combined.map(::toViewerRecord),
                summary = recomputed,
            )
        }
    }

    fun replaceMessages(
        newMessages: List<IncomingSms>,
        newMonthLabelOverride: String? = monthLabelOverride,
    ) {
        _uiState.update { current ->
            val distinct = newMessages.distinctBy { it.messageId }
            if (distinct == current.messages && current.summary.monthLabel == newMonthLabelOverride) {
                return@update current
            }
            val recomputed = ledgerEngine.summarize(
                messages = distinct,
                savedRules = current.savedRules,
                monthLabelOverride = newMonthLabelOverride,
            )
            persistSummaryAsync(recomputed)
            current.copy(
                messages = distinct,
                viewerMessages = distinct.map(::toViewerRecord),
                summary = recomputed,
            )
        }
    }

    private fun findTransaction(sourceSmsIdOrTxnId: String): SettledFinancialTransaction? {
        val rows = _uiState.value.summary.allLedgerRows
        return rows.firstOrNull {
            it.sourceSmsId == sourceSmsIdOrTxnId || it.id == sourceSmsIdOrTxnId
        }
    }

    private fun applyAndPersistRule(
        rule: PassbookTagRule,
        announcement: String,
    ) {
        var latestSummary: SettledPassbookSummary? = null
        _uiState.update { current ->
            val updatedRules = current.savedRules + (rule.ruleKey to rule)
            val recomputed = ledgerEngine.summarize(
                messages = current.messages,
                savedRules = updatedRules,
                monthLabelOverride = monthLabelOverride,
            )
            latestSummary = recomputed
            current.copy(
                savedRules = updatedRules,
                summary = recomputed,
                statusAnnouncement = announcement,
            )
        }

        if (repositoryProvider != null) {
            val snapshotToPersist = latestSummary
            scope.launch {
                val repo = resolveRepositoryOrNull() ?: return@launch
                repo.saveRule(rule)
                if (snapshotToPersist != null) {
                    repo.persistSummary(snapshotToPersist, nowEpochMillisProvider())
                }
            }
        }
    }

    private fun persistSummaryAsync(summary: SettledPassbookSummary) {
        if (repositoryProvider != null) {
            scope.launch {
                val repo = resolveRepositoryOrNull() ?: return@launch
                repo.persistSummary(summary, nowEpochMillisProvider())
            }
        }
    }

    private fun resolveRepositoryOrNull(): SettledPassbookRepository? {
        val provider = repositoryProvider ?: return null
        return try {
            provider.invoke()
        } catch (_: UnsatisfiedLinkError) {
            null
        }
    }

    private fun buildInitialState(
        initialMessages: List<IncomingSms>,
        initialRules: Map<String, PassbookTagRule>,
    ): SettledRrnPassbookUiState {
        val summary = ledgerEngine.summarize(
            messages = initialMessages,
            savedRules = initialRules,
            monthLabelOverride = monthLabelOverride,
        )
        return SettledRrnPassbookUiState(
            messages = initialMessages,
            viewerMessages = initialMessages.map(::toViewerRecord),
            savedRules = initialRules,
            summary = summary,
        )
    }

    private fun toViewerRecord(sms: IncomingSms): PassbookSmsRecord = PassbookSmsRecord(
        smsId = sms.messageId,
        senderAddress = sms.sender,
        body = sms.body,
        timestampEpochMillis = sms.timestampEpochMs,
    )
}
