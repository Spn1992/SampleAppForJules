package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SpendBreakdownBucket
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Multi-state Passbook ledger engine implementing:
 * - 48-hour UPI AutoPay settlement matching (12-digit RRN + last4 + normalized merchant + amount)
 * - 48-hour post-scheduled-date expiry for paused/opted-out mandates
 * - RuPay Credit Card on UPI liability isolation
 * - Paired RRN credit-card bill settlement & wallet load neutral transfer consolidation
 * - Smart Reminders synchronization
 * - Local user state and merchant overrides with immediate chart recalculation
 */
@Singleton
@Suppress("TooManyFunctions", "LongMethod", "CyclomaticComplexMethod", "LongParameterList")
open class PassbookLedgerEngine(
    private val extractor: IndianFinancialSmsExtractor = IndianFinancialSmsExtractor(),
    private val scorer: JointSmsScorer = JointSmsScorer(),
) {
    @Inject
    constructor() : this(IndianFinancialSmsExtractor(), JointSmsScorer())

    /**
     * Evaluates a single [IncomingSms] through [JointSmsScorer] and extracts a
     * [FinancialTransaction] only when gated by a verified Transactions classification.
     */
    fun evaluateAndExtract(sms: IncomingSms): FinancialTransaction? {
        val decision = scorer.classify(sms)
        return extractGated(sms, decision)
    }

    /**
     * Strictly gates Passbook extraction on BOTH `SmsCategory.TRANSACTIONS` placement,
     * absence of phishing banners, and a verified financial anchor (`decision.passbookEligible`).
     */
    fun extractGated(
        sms: IncomingSms,
        decision: ClassificationDecision,
    ): FinancialTransaction? {
        if (decision.category != SmsCategory.TRANSACTIONS) return null
        if (!decision.passbookEligible) return null
        if (decision.phishingBanner != null) return null

        val record =
            PassbookSmsRecord(
                smsId = sms.messageId,
                senderAddress = sms.sender,
                body = sms.body,
                timestampEpochMillis = sms.timestampEpochMs,
                category = decision.category.displayName,
            )
        return extractor.extract(record)
    }

    /**
     * Processes pre-classified `(IncomingSms, ClassificationDecision)` pairs through the
     * multi-state Passbook ledger, gating each message with [JointSmsScorer]'s decision.
     */
    fun processClassifiedBatch(
        items: List<Pair<IncomingSms, ClassificationDecision>>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
    ): MonthlyPassbookSummary {
        val gatedRecords =
            items.mapNotNull { (sms, decision) ->
                if (decision.category != SmsCategory.TRANSACTIONS ||
                    !decision.passbookEligible ||
                    decision.phishingBanner != null
                ) {
                    return@mapNotNull null
                }
                PassbookSmsRecord(
                    smsId = sms.messageId,
                    senderAddress = sms.sender,
                    body = sms.body,
                    timestampEpochMillis = sms.timestampEpochMs,
                    category = decision.category.displayName,
                )
            }
        return processCorpus(
            messages = gatedRecords,
            userOverrides = userOverrides,
            referenceTimeEpochMillis = referenceTimeEpochMillis,
            monthLabelOverride = monthLabelOverride,
            alreadyGated = true,
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    open fun processCorpus(
        messages: List<PassbookSmsRecord>,
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
        alreadyGated: Boolean = false,
    ): MonthlyPassbookSummary {
        val sortedSms = messages.sortedBy { it.timestampEpochMillis }
        val effectiveReferenceTime =
            referenceTimeEpochMillis
                ?: sortedSms.lastOrNull()?.timestampEpochMillis
                ?: 0L

        val ledgerRows = ArrayList<FinancialTransaction>(sortedSms.size)
        val index = LedgerReconciliationIndex(FORTY_EIGHT_HOURS_MS, TWELVE_DIGIT_RRN)
        var rowsReorderedByDuplicateMerge = false

        for (sms in sortedSms) {
            if (!alreadyGated) {
                val decision =
                    scorer.classify(
                        IncomingSms(
                            messageId = sms.smsId,
                            sender = sms.senderAddress,
                            body = sms.body,
                            timestampEpochMs = sms.timestampEpochMillis,
                        ),
                    )
                if (decision.category == SmsCategory.PROMOTIONS ||
                    decision.category == SmsCategory.SPAM ||
                    decision.phishingBanner != null
                ) {
                    continue
                }
            }
            val extracted = extractor.extract(sms) ?: continue

            // 1. Deduplicate identical settled debits reported by both UPI app + Bank (same 12-digit RRN + amount)
            val duplicateIdx = index.findDuplicateDebitIndex(extracted)
            if (duplicateIdx != null) {
                val existing = ledgerRows[duplicateIdx]
                val merged = mergeDuplicateDebit(existing, extracted)
                if (merged.occurredAtEpochMillis > existing.occurredAtEpochMillis &&
                    duplicateIdx < ledgerRows.lastIndex
                ) {
                    rowsReorderedByDuplicateMerge = true
                }
                ledgerRows[duplicateIdx] = merged
                continue
            }

            // 2. Pair credit card bill repayment receipt (e.g. SMS-10) with bank card-bill debit (e.g. SMS-09)
            if (index.isRuPayCardBillReceipt(extracted)) {
                val pairedBankDebitIdx = index.findPairedBankTransferIndex(ledgerRows, extracted)
                if (pairedBankDebitIdx >= 0) {
                    index.pairCardBillReceipt(ledgerRows, pairedBankDebitIdx, extracted)
                    continue
                }
            }

            // 3. Requirement 4: Match settled POSTED_EXPENSE with 12-digit RRN against OPEN UPCOMING_MANDATE within 48h
            if (index.isAutoPaySettlementCandidate(extracted)) {
                val candidateNoticeIdx =
                    findMatchingOpenMandateIndex(
                        rows = ledgerRows,
                        openMandateIndicesByKey = index.openMandateIndicesByKey,
                        settledDebit = extracted,
                    )
                if (candidateNoticeIdx >= 0) {
                    index.supersedeMatchedMandate(ledgerRows, candidateNoticeIdx, extracted)
                    continue
                }
            }

            val newIdx = ledgerRows.size
            ledgerRows.add(extracted)
            index.registerNewRow(extracted, newIdx)
        }

        // 4. Requirement 5: Expire unmatched OPEN UPCOMING_MANDATE rows 48h after scheduled debit date
        index.expireRemainingOpenMandates(ledgerRows, effectiveReferenceTime)

        if (rowsReorderedByDuplicateMerge) {
            ledgerRows.sortBy { it.occurredAtEpochMillis }
        }

        // 5. Requirement 8: Apply local user state / merchant overrides
        val overriddenRows = applyUserOverrides(ledgerRows, userOverrides)

        return buildMonthlySummary(
            rows = overriddenRows,
            referenceTimeEpochMillis = effectiveReferenceTime,
            monthLabelOverride = monthLabelOverride,
            rowTimeOrder = RowTimeOrder.ASCENDING,
        )
    }

    /**
     * Reconstructs [MonthlyPassbookSummary] directly from persisted derived Room rows
     * (`financial_transactions`, `financial_accounts`, `smart_reminders`, and
     * `user_transaction_overrides`) without re-scanning or reclassifying raw `sms_message_meta`.
     */
    @Suppress("LongParameterList")
    open fun buildSummaryFromPersistedRows(
        transactions: List<FinancialTransaction>,
        accounts: List<FinancialAccountRef> = emptyList(),
        reminders: List<SmartReminderItem> = emptyList(),
        userOverrides: Map<String, UserTransactionOverride> = emptyMap(),
        referenceTimeEpochMillis: Long? = null,
        monthLabelOverride: String? = null,
    ): MonthlyPassbookSummary {
        val (rowTimeOrder, maxOccurredAt) = inspectRowTimeOrderAndMax(transactions)
        val effectiveReferenceTime = referenceTimeEpochMillis ?: maxOccurredAt
        val expiryAppliedRows = applyMandateExpiry(transactions, effectiveReferenceTime)
        val overriddenRows = applyUserOverrides(expiryAppliedRows, userOverrides)
        return buildMonthlySummary(
            rows = overriddenRows,
            referenceTimeEpochMillis = effectiveReferenceTime,
            monthLabelOverride = monthLabelOverride,
            rowTimeOrder = rowTimeOrder,
            persistedAccounts = accounts,
            persistedReminders = reminders,
        )
    }

    private fun applyMandateExpiry(
        rows: List<FinancialTransaction>,
        effectiveReferenceTime: Long,
    ): List<FinancialTransaction> {
        return rows.map { row ->
            if (row.state != FinancialTransactionState.UPCOMING_MANDATE) {
                return@map row
            }
            val anchorTime = row.scheduledDebitEpochMillis ?: row.occurredAtEpochMillis
            when {
                row.mandateStatus == MandateLifecycleStatus.OPEN &&
                    effectiveReferenceTime > anchorTime + FORTY_EIGHT_HOURS_MS ->
                    row.copy(mandateStatus = MandateLifecycleStatus.EXPIRED)
                row.mandateStatus == MandateLifecycleStatus.EXPIRED &&
                    effectiveReferenceTime <= anchorTime + FORTY_EIGHT_HOURS_MS ->
                    row.copy(mandateStatus = MandateLifecycleStatus.OPEN)
                else -> row
            }
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun applyUserOverrides(
        rows: List<FinancialTransaction>,
        userOverrides: Map<String, UserTransactionOverride>,
    ): List<FinancialTransaction> {
        if (userOverrides.isEmpty()) return rows
        return rows.map { row ->
            val override = userOverrides[row.id] ?: return@map row
            val newMerchantRaw = override.overriddenMerchantName?.takeIf { it.isNotBlank() }
            val newState = override.overriddenState ?: row.state
            val updatedDirection =
                when (newState) {
                    FinancialTransactionState.POSTED_EXPENSE,
                    FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                    -> TransactionDirection.DEBIT
                    FinancialTransactionState.INTERNAL_TRANSFER ->
                        if (row.direction == TransactionDirection.CREDIT) TransactionDirection.CREDIT else TransactionDirection.NEUTRAL
                    FinancialTransactionState.UPCOMING_MANDATE,
                    FinancialTransactionState.MANDATE_REGISTRATION,
                    -> TransactionDirection.NOTICE
                }
            val updatedMandateStatus =
                when {
                    newState == FinancialTransactionState.UPCOMING_MANDATE &&
                        row.mandateStatus == MandateLifecycleStatus.NONE -> MandateLifecycleStatus.OPEN
                    newState != FinancialTransactionState.UPCOMING_MANDATE -> MandateLifecycleStatus.NONE
                    else -> row.mandateStatus
                }
            row.copy(
                state = newState,
                direction = updatedDirection,
                mandateStatus = updatedMandateStatus,
                merchantRaw = newMerchantRaw ?: row.merchantRaw,
                merchantDisplayName = newMerchantRaw ?: row.merchantDisplayName,
                merchantNormalized =
                    if (newMerchantRaw != null) {
                        MerchantNormalizer.normalize(newMerchantRaw)
                    } else {
                        row.merchantNormalized
                    },
                userOverridden = true,
            )
        }
    }

    private fun findMatchingOpenMandateIndex(
        rows: List<FinancialTransaction>,
        openMandateIndicesByKey: Map<OpenMandateKey, List<Int>>,
        settledDebit: FinancialTransaction,
    ): Int {
        val candidateIndices =
            openMandateIndicesByKey[OpenMandateKey(settledDebit.last4, settledDebit.amountPaise)]
                ?: return -1
        var bestIdx = -1
        var bestTimeDelta = Long.MAX_VALUE

        for (idx in candidateIndices) {
            val candidate = rows[idx]
            if (!MerchantNormalizer.areNormalizedEquivalent(candidate.merchantNormalized, settledDebit.merchantNormalized)) {
                continue
            }

            val scheduledTime = candidate.scheduledDebitEpochMillis ?: candidate.occurredAtEpochMillis
            val deltaFromScheduled = abs(settledDebit.occurredAtEpochMillis - scheduledTime)
            val deltaFromNotice = settledDebit.occurredAtEpochMillis - candidate.occurredAtEpochMillis

            val withinScheduledWindow = deltaFromScheduled <= FORTY_EIGHT_HOURS_MS
            val withinNoticeWindow = deltaFromNotice in 0L..FORTY_EIGHT_HOURS_MS
            if ((withinScheduledWindow || withinNoticeWindow) && deltaFromScheduled < bestTimeDelta) {
                bestTimeDelta = deltaFromScheduled
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun mergeDuplicateDebit(
        existing: FinancialTransaction,
        incoming: FinancialTransaction,
    ): FinancialTransaction {
        val preferIncomingBalance = incoming.reportedBalanceAfterPaise != null
        return existing.copy(
            pairedSourceSmsId = existing.pairedSourceSmsId ?: incoming.sourceSmsId,
            institution = if (preferIncomingBalance) incoming.institution else existing.institution,
            accountId = if (preferIncomingBalance) incoming.accountId else existing.accountId,
            reportedBalanceAfterPaise = incoming.reportedBalanceAfterPaise ?: existing.reportedBalanceAfterPaise,
            availableLimitAfterPaise = incoming.availableLimitAfterPaise ?: existing.availableLimitAfterPaise,
            occurredAtEpochMillis = maxOf(existing.occurredAtEpochMillis, incoming.occurredAtEpochMillis),
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun buildMonthlySummary(
        rows: List<FinancialTransaction>,
        referenceTimeEpochMillis: Long,
        monthLabelOverride: String?,
        rowTimeOrder: RowTimeOrder,
        persistedAccounts: List<FinancialAccountRef>? = null,
        persistedReminders: List<SmartReminderItem>? = null,
    ): MonthlyPassbookSummary {
        // Hide secondary paired card-receipt row from visible list so a paired RRN transfer shows once
        val descendingVisibleRows = collectVisibleRowsDescending(rows, rowTimeOrder)

        val targetReferenceTime =
            if (referenceTimeEpochMillis > 0L) {
                referenceTimeEpochMillis
            } else {
                System.currentTimeMillis()
            }
        val targetYearMonth =
            monthLabelOverride?.let(SmsDateFormatter::parseMonthYearOrNull)
                ?: SmsDateFormatter.yearMonthOf(targetReferenceTime)
        val (monthStartInclusive, nextMonthStartExclusive) = SmsDateFormatter.monthEpochBounds(targetYearMonth)

        val summaryAcc = SummaryPassAccumulator()
        for (row in descendingVisibleRows) {
            val inTargetMonth = row.occurredAtEpochMillis in monthStartInclusive until nextMonthStartExclusive
            summaryAcc.recordRow(row, inTargetMonth, ::toSmartReminderItem)
        }

        summaryAcc.openUpcomingMandates.sortBy { it.scheduledDebitEpochMillis ?: it.occurredAtEpochMillis }
        summaryAcc.derivedReminders.sortBy { it.dueAtEpochMillis }

        val derivedAccounts = deriveAccountSnapshots(rows)
        val accounts = mergePersistedAccounts(derivedAccounts, persistedAccounts)
        val reminders =
            if (summaryAcc.derivedReminders.isEmpty() && !persistedReminders.isNullOrEmpty()) {
                persistedReminders.sortedBy { it.dueAtEpochMillis }
            } else {
                summaryAcc.derivedReminders
            }
        val chartBuckets =
            buildSpendChartBuckets(
                autoPayPaise = summaryAcc.autoPayPaise,
                ruPayUpiPaise = summaryAcc.ruPayUpiPaise,
                directBankAndWalletPaise = summaryAcc.directBankAndWalletPaise,
                totalSpendPaise = summaryAcc.netSpendPaise,
            )

        val monthLabel = monthLabelOverride ?: SmsDateFormatter.formatMonthYear(targetReferenceTime)

        return MonthlyPassbookSummary(
            monthLabel = monthLabel,
            netSpendPaise = summaryAcc.netSpendPaise,
            settledExpenseCount = summaryAcc.settledExpenseCount,
            excludedInternalTransferPaise = summaryAcc.excludedInternalTransfersPaise,
            excludedMandateCapPaise = summaryAcc.excludedMandateCapsPaise,
            expiredOptOutMandatePaise = summaryAcc.monthlyExpiredOptOutMandatePaise,
            supersededNoticeCount = summaryAcc.supersededCount,
            expiredNoticeCount = summaryAcc.expiredMandates.size,
            accounts = accounts,
            openUpcomingMandates = summaryAcc.openUpcomingMandates,
            expiredMandates = summaryAcc.expiredMandates,
            mandateRegistrations = summaryAcc.mandateRegistrations,
            settledActivity = summaryAcc.settledActivity,
            allTransactions = descendingVisibleRows,
            syncedReminders = reminders,
            spendChartBuckets = chartBuckets,
        )
    }

    private fun deriveAccountSnapshots(rows: List<FinancialTransaction>): List<FinancialAccountRef> {
        val accumulatorsByAccount = LinkedHashMap<String, AccountSnapshotAccumulator>()

        for (row in rows) {
            val acc =
                accumulatorsByAccount.getOrPut(row.accountId) {
                    AccountSnapshotAccumulator(latest = row)
                }
            if (row.occurredAtEpochMillis >= acc.latest.occurredAtEpochMillis) {
                acc.latest = row
            }
            if (row.reportedBalanceAfterPaise != null &&
                (
                    acc.latestWithBalance == null ||
                        row.occurredAtEpochMillis >= acc.latestWithBalance!!.occurredAtEpochMillis
                )
            ) {
                acc.latestWithBalance = row
            }
            if (row.availableLimitAfterPaise != null &&
                (
                    acc.latestWithLimit == null ||
                        row.occurredAtEpochMillis >= acc.latestWithLimit!!.occurredAtEpochMillis
                )
            ) {
                acc.latestWithLimit = row
            }
            if (row.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND &&
                row.direction == TransactionDirection.DEBIT
            ) {
                acc.upiSpendPaise += row.amountPaise
            }
        }

        val refs = ArrayList<FinancialAccountRef>(accumulatorsByAccount.size)
        for ((accountId, acc) in accumulatorsByAccount) {
            val latest = acc.latest
            val latestWithBalance = acc.latestWithBalance
            val latestWithLimit = acc.latestWithLimit
            val anchorTxn =
                when (latest.accountKind) {
                    AccountKind.RUPAY_CREDIT_CARD -> latestWithLimit ?: latest
                    else -> latestWithBalance ?: latest
                }

            refs.add(
                FinancialAccountRef(
                    accountId = accountId,
                    institution = latest.institution,
                    displayName = "${latest.institution} ··${latest.last4}",
                    accountKind = latest.accountKind,
                    last4 = latest.last4,
                    reportedBalancePaise = latestWithBalance?.reportedBalanceAfterPaise,
                    availableCreditLimitPaise = latestWithLimit?.availableLimitAfterPaise,
                    cycleUpiSpendPaise = acc.upiSpendPaise,
                    lastSmsTimestampMillis = anchorTxn.occurredAtEpochMillis,
                    lastSmsId = anchorTxn.sourceSmsId,
                ),
            )
        }

        return sortAccountRefs(refs)
    }

    @Suppress("CyclomaticComplexMethod")
    private fun mergePersistedAccounts(
        derivedAccounts: List<FinancialAccountRef>,
        persistedAccounts: List<FinancialAccountRef>?,
    ): List<FinancialAccountRef> {
        if (persistedAccounts.isNullOrEmpty()) return derivedAccounts
        if (derivedAccounts.isEmpty()) return sortAccountRefs(persistedAccounts)
        val persistedById = persistedAccounts.associateBy { it.accountId }
        val merged =
            derivedAccounts
                .map { derived ->
                    val persisted = persistedById[derived.accountId] ?: return@map derived
                    val usePersistedAnchor =
                        persisted.lastSmsTimestampMillis >= derived.lastSmsTimestampMillis &&
                            (
                                persisted.availableCreditLimitPaise != derived.availableCreditLimitPaise ||
                                    persisted.reportedBalancePaise != derived.reportedBalancePaise
                            )
                    derived.copy(
                        reportedBalancePaise =
                            if (usePersistedAnchor) {
                                persisted.reportedBalancePaise ?: derived.reportedBalancePaise
                            } else {
                                derived.reportedBalancePaise ?: persisted.reportedBalancePaise
                            },
                        availableCreditLimitPaise =
                            if (usePersistedAnchor) {
                                persisted.availableCreditLimitPaise ?: derived.availableCreditLimitPaise
                            } else {
                                derived.availableCreditLimitPaise ?: persisted.availableCreditLimitPaise
                            },
                        lastSmsTimestampMillis =
                            if (usePersistedAnchor) {
                                persisted.lastSmsTimestampMillis
                            } else {
                                derived.lastSmsTimestampMillis
                            },
                        lastSmsId =
                            if (usePersistedAnchor) {
                                persisted.lastSmsId
                            } else {
                                derived.lastSmsId
                            },
                    )
                }.toMutableList()
        val derivedIds = derivedAccounts.map { it.accountId }.toSet()
        for (persisted in persistedAccounts) {
            if (persisted.accountId !in derivedIds) {
                merged.add(persisted)
            }
        }
        return sortAccountRefs(merged)
    }

    private fun sortAccountRefs(refs: List<FinancialAccountRef>): List<FinancialAccountRef> =
        refs.sortedWith(
            compareBy<FinancialAccountRef> {
                when (it.accountKind) {
                    AccountKind.BANK_ACCOUNT -> 0
                    AccountKind.RUPAY_CREDIT_CARD -> 1
                    AccountKind.WALLET -> 2
                }
            }.thenBy { it.displayName },
        )

    private fun toSmartReminderItem(txn: FinancialTransaction): SmartReminderItem {
        val reminderState =
            when (txn.mandateStatus) {
                MandateLifecycleStatus.OPEN -> ReminderLifecycleState.ACTIVE
                MandateLifecycleStatus.SUPERSEDED -> ReminderLifecycleState.COMPLETED
                MandateLifecycleStatus.EXPIRED -> ReminderLifecycleState.EXPIRED
                MandateLifecycleStatus.NONE -> ReminderLifecycleState.DISMISSED
            }
        return SmartReminderItem(
            reminderId = "rem_${txn.id}",
            sourceSmsId = txn.sourceSmsId,
            linkedTransactionId = txn.id,
            title = "${txn.merchantDisplayName} AutoPay",
            provider = "${txn.institution} ··${txn.last4}",
            amountPaise = txn.amountPaise,
            dueAtEpochMillis = txn.scheduledDebitEpochMillis ?: txn.occurredAtEpochMillis,
            umnOrMandateRef = txn.umnOrMandateRef,
            accountLast4 = txn.last4,
            state = reminderState,
        )
    }

    private fun buildSpendChartBuckets(
        autoPayPaise: Long,
        ruPayUpiPaise: Long,
        directBankAndWalletPaise: Long,
        totalSpendPaise: Long,
    ): List<SpendBreakdownBucket> {
        val denom = totalSpendPaise.coerceAtLeast(1L).toFloat()
        return listOf(
            SpendBreakdownBucket(
                key = "autopay_settled",
                label = "AutoPay Settled",
                amountPaise = autoPayPaise,
                shareFraction = autoPayPaise / denom,
            ),
            SpendBreakdownBucket(
                key = "rupay_credit_upi",
                label = "RuPay Credit UPI",
                amountPaise = ruPayUpiPaise,
                shareFraction = ruPayUpiPaise / denom,
            ),
            SpendBreakdownBucket(
                key = "direct_bank_wallet",
                label = "Direct UPI & Wallet",
                amountPaise = directBankAndWalletPaise,
                shareFraction = directBankAndWalletPaise / denom,
            ),
        )
    }

    companion object {
        const val FORTY_EIGHT_HOURS_MS: Long = 48L * 60L * 60L * 1000L
        private val TWELVE_DIGIT_RRN = Regex("^\\d{12}$")
    }
}

private enum class RowTimeOrder {
    ASCENDING,
    DESCENDING,
    UNSORTED,
}

private data class DuplicateDebitKey(
    val rrn: String,
    val amountPaise: Long,
    val state: FinancialTransactionState,
)

private data class BankTransferRrnKey(
    val rrn: String,
    val amountPaise: Long,
)

private data class BankTransferCounterpartyKey(
    val counterpartyLast4: String,
    val amountPaise: Long,
)

private data class OpenMandateKey(
    val last4: String,
    val amountPaise: Long,
)

private class AccountSnapshotAccumulator(
    var latest: FinancialTransaction,
    var latestWithBalance: FinancialTransaction? = null,
    var latestWithLimit: FinancialTransaction? = null,
    var upiSpendPaise: Long = 0L,
)

private class LedgerReconciliationIndex(
    private val windowMs: Long,
    private val twelveDigitRrn: Regex,
) {
    private val debitIndexByKey = HashMap<DuplicateDebitKey, Int>()
    private val bankTransferIndexByRrn = HashMap<BankTransferRrnKey, Int>()
    private val bankTransferIndexByCounterparty = HashMap<BankTransferCounterpartyKey, Int>()
    val openMandateIndicesByKey = HashMap<OpenMandateKey, MutableList<Int>>()

    fun findDuplicateDebitIndex(extracted: FinancialTransaction): Int? {
        val rrn = extracted.rrn ?: return null
        if (extracted.direction != TransactionDirection.DEBIT) return null
        return debitIndexByKey[DuplicateDebitKey(rrn, extracted.amountPaise, extracted.state)]
    }

    fun isRuPayCardBillReceipt(row: FinancialTransaction): Boolean =
        row.state == FinancialTransactionState.INTERNAL_TRANSFER &&
            row.accountKind == AccountKind.RUPAY_CREDIT_CARD &&
            row.direction == TransactionDirection.CREDIT

    fun isAutoPaySettlementCandidate(row: FinancialTransaction): Boolean {
        val rrn = row.rrn ?: return false
        return row.state == FinancialTransactionState.POSTED_EXPENSE &&
            row.direction == TransactionDirection.DEBIT &&
            twelveDigitRrn.matches(rrn)
    }

    fun findPairedBankTransferIndex(
        rows: List<FinancialTransaction>,
        receipt: FinancialTransaction,
    ): Int {
        val rrnMatchIdx =
            receipt.rrn?.let { rrn ->
                bankTransferIndexByRrn[BankTransferRrnKey(rrn, receipt.amountPaise)]
            } ?: -1
        val counterpartyCandidateIdx =
            bankTransferIndexByCounterparty[BankTransferCounterpartyKey(receipt.last4, receipt.amountPaise)]
        val counterpartyMatchIdx =
            if (counterpartyCandidateIdx != null &&
                abs(receipt.occurredAtEpochMillis - rows[counterpartyCandidateIdx].occurredAtEpochMillis) <= windowMs
            ) {
                counterpartyCandidateIdx
            } else {
                -1
            }
        return maxOf(rrnMatchIdx, counterpartyMatchIdx)
    }

    fun pairCardBillReceipt(
        rows: MutableList<FinancialTransaction>,
        pairedBankDebitIdx: Int,
        receipt: FinancialTransaction,
    ) {
        val bankDebit = rows[pairedBankDebitIdx]
        val updatedBankDebit =
            bankDebit.copy(
                pairedSourceSmsId = receipt.sourceSmsId,
                counterpartyAccountId = receipt.accountId,
                counterpartyLast4 = receipt.last4,
                availableLimitAfterPaise = receipt.availableLimitAfterPaise ?: bankDebit.availableLimitAfterPaise,
            )
        rows[pairedBankDebitIdx] = updatedBankDebit
        if (updatedBankDebit.counterpartyLast4 != bankDebit.counterpartyLast4) {
            val cpKey = BankTransferCounterpartyKey(updatedBankDebit.counterpartyLast4!!, updatedBankDebit.amountPaise)
            val prevIdx = bankTransferIndexByCounterparty[cpKey]
            if (prevIdx == null || pairedBankDebitIdx > prevIdx) {
                bankTransferIndexByCounterparty[cpKey] = pairedBankDebitIdx
            }
        }
        rows.add(receipt.copy(pairedSourceSmsId = bankDebit.sourceSmsId))
    }

    fun supersedeMatchedMandate(
        rows: MutableList<FinancialTransaction>,
        candidateNoticeIdx: Int,
        extracted: FinancialTransaction,
    ) {
        val matchedNotice = rows[candidateNoticeIdx]
        val settledTxn =
            extracted.copy(
                matchedMandateId = matchedNotice.id,
                umnOrMandateRef = extracted.umnOrMandateRef ?: matchedNotice.umnOrMandateRef,
                paymentRail = PaymentRail.UPI_AUTOPAY,
            )
        rows[candidateNoticeIdx] =
            matchedNotice.copy(
                mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                supersededByTransactionId = settledTxn.id,
            )
        val mandateKey = OpenMandateKey(matchedNotice.last4, matchedNotice.amountPaise)
        openMandateIndicesByKey[mandateKey]?.let { bucket ->
            bucket.remove(candidateNoticeIdx)
            if (bucket.isEmpty()) {
                openMandateIndicesByKey.remove(mandateKey)
            }
        }
        val settledIdx = rows.size
        rows.add(settledTxn)
        debitIndexByKey.putIfAbsent(
            DuplicateDebitKey(settledTxn.rrn!!, settledTxn.amountPaise, settledTxn.state),
            settledIdx,
        )
    }

    fun registerNewRow(
        row: FinancialTransaction,
        index: Int,
    ) {
        if (row.rrn != null && row.direction == TransactionDirection.DEBIT) {
            debitIndexByKey.putIfAbsent(DuplicateDebitKey(row.rrn!!, row.amountPaise, row.state), index)
        }
        if (row.state == FinancialTransactionState.INTERNAL_TRANSFER && row.accountKind == AccountKind.BANK_ACCOUNT) {
            row.rrn?.let { rrn -> bankTransferIndexByRrn[BankTransferRrnKey(rrn, row.amountPaise)] = index }
            row.counterpartyLast4?.let { cpLast4 ->
                bankTransferIndexByCounterparty[BankTransferCounterpartyKey(cpLast4, row.amountPaise)] = index
            }
        }
        if (row.state == FinancialTransactionState.UPCOMING_MANDATE && row.mandateStatus == MandateLifecycleStatus.OPEN) {
            openMandateIndicesByKey
                .getOrPut(OpenMandateKey(row.last4, row.amountPaise)) { mutableListOf() }
                .add(index)
        }
    }

    fun expireRemainingOpenMandates(
        rows: MutableList<FinancialTransaction>,
        effectiveReferenceTime: Long,
    ) {
        for (bucket in openMandateIndicesByKey.values) {
            for (idx in bucket) {
                val row = rows[idx]
                val anchorTime = row.scheduledDebitEpochMillis ?: row.occurredAtEpochMillis
                if (effectiveReferenceTime > anchorTime + windowMs) {
                    rows[idx] = row.copy(mandateStatus = MandateLifecycleStatus.EXPIRED)
                }
            }
        }
    }
}

private class SummaryPassAccumulator {
    var netSpendPaise: Long = 0L
    var settledExpenseCount: Int = 0
    var excludedInternalTransfersPaise: Long = 0L
    var excludedMandateCapsPaise: Long = 0L
    var monthlyExpiredOptOutMandatePaise: Long = 0L
    var supersededCount: Int = 0
    var autoPayPaise: Long = 0L
    var directBankAndWalletPaise: Long = 0L
    var ruPayUpiPaise: Long = 0L
    val expiredMandates: MutableList<FinancialTransaction> = mutableListOf()
    val openUpcomingMandates: MutableList<FinancialTransaction> = mutableListOf()
    val mandateRegistrations: MutableList<FinancialTransaction> = mutableListOf()
    val settledActivity: MutableList<FinancialTransaction> = mutableListOf()
    val derivedReminders: MutableList<SmartReminderItem> = mutableListOf()

    fun recordRow(
        row: FinancialTransaction,
        inTargetMonth: Boolean,
        reminderMapper: (FinancialTransaction) -> SmartReminderItem,
    ) {
        if (inTargetMonth && row.countsTowardMonthlySpend) {
            recordMonthlySpend(row)
        }
        recordStateRow(row, inTargetMonth)
        if (shouldCreateReminder(row)) {
            derivedReminders.add(reminderMapper(row))
        }
    }

    private fun recordMonthlySpend(row: FinancialTransaction) {
        netSpendPaise += row.amountPaise
        settledExpenseCount++
        when (row.state) {
            FinancialTransactionState.POSTED_EXPENSE ->
                if (row.isAutoPayMatched) {
                    autoPayPaise += row.amountPaise
                } else {
                    directBankAndWalletPaise += row.amountPaise
                }
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND -> ruPayUpiPaise += row.amountPaise
            else -> Unit
        }
    }

    private fun recordStateRow(
        row: FinancialTransaction,
        inTargetMonth: Boolean,
    ) {
        when (row.state) {
            FinancialTransactionState.POSTED_EXPENSE,
            FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
            -> settledActivity.add(row)
            FinancialTransactionState.INTERNAL_TRANSFER -> {
                settledActivity.add(row)
                if (inTargetMonth) excludedInternalTransfersPaise += row.amountPaise
            }
            FinancialTransactionState.MANDATE_REGISTRATION -> {
                mandateRegistrations.add(row)
                if (inTargetMonth) excludedMandateCapsPaise += row.maxMandateCapPaise ?: row.amountPaise
            }
            FinancialTransactionState.UPCOMING_MANDATE -> recordUpcomingMandate(row, inTargetMonth)
        }
    }

    private fun recordUpcomingMandate(
        row: FinancialTransaction,
        inTargetMonth: Boolean,
    ) {
        when (row.mandateStatus) {
            MandateLifecycleStatus.OPEN -> openUpcomingMandates.add(row)
            MandateLifecycleStatus.EXPIRED -> {
                expiredMandates.add(row)
                if (inTargetMonth) monthlyExpiredOptOutMandatePaise += row.amountPaise
            }
            MandateLifecycleStatus.SUPERSEDED -> supersededCount++
            MandateLifecycleStatus.NONE -> Unit
        }
    }

    private fun shouldCreateReminder(row: FinancialTransaction): Boolean =
        row.state == FinancialTransactionState.UPCOMING_MANDATE ||
            (row.userOverridden && row.umnOrMandateRef != null && row.scheduledDebitEpochMillis != null)
}

private fun isSecondaryPairedCardReceipt(row: FinancialTransaction): Boolean =
    row.state == FinancialTransactionState.INTERNAL_TRANSFER &&
        row.accountKind == AccountKind.RUPAY_CREDIT_CARD &&
        row.direction == TransactionDirection.CREDIT &&
        row.pairedSourceSmsId != null

private fun inspectRowTimeOrderAndMax(rows: List<FinancialTransaction>): Pair<RowTimeOrder, Long> {
    if (rows.isEmpty()) return RowTimeOrder.ASCENDING to 0L
    var isAscending = true
    var isDescending = true
    var prevTs = rows[0].occurredAtEpochMillis
    var maxTs = prevTs
    for (i in 1 until rows.size) {
        val ts = rows[i].occurredAtEpochMillis
        if (ts > maxTs) maxTs = ts
        if (ts < prevTs) isAscending = false
        if (ts > prevTs) isDescending = false
        prevTs = ts
    }
    val order =
        when {
            isDescending -> RowTimeOrder.DESCENDING
            isAscending -> RowTimeOrder.ASCENDING
            else -> RowTimeOrder.UNSORTED
        }
    return order to maxTs
}

private fun collectVisibleRowsDescending(
    rows: List<FinancialTransaction>,
    rowTimeOrder: RowTimeOrder,
): List<FinancialTransaction> {
    val result = ArrayList<FinancialTransaction>(rows.size)
    when (rowTimeOrder) {
        RowTimeOrder.DESCENDING -> appendVisibleRowsForward(rows, result)
        RowTimeOrder.ASCENDING -> appendVisibleRowsAscendingReversed(rows, result)
        RowTimeOrder.UNSORTED -> {
            appendVisibleRowsForward(rows, result)
            result.sortByDescending { it.occurredAtEpochMillis }
        }
    }
    return result
}

private fun appendVisibleRowsForward(
    rows: List<FinancialTransaction>,
    destination: MutableList<FinancialTransaction>,
) {
    for (row in rows) {
        if (!isSecondaryPairedCardReceipt(row)) {
            destination.add(row)
        }
    }
}

private fun appendVisibleRowsAscendingReversed(
    rows: List<FinancialTransaction>,
    destination: MutableList<FinancialTransaction>,
) {
    // Reverse distinct timestamps while preserving relative order of equal-timestamp ties
    // to match stable List.sortedByDescending { it.occurredAtEpochMillis }.
    var end = rows.lastIndex
    while (end >= 0) {
        val ts = rows[end].occurredAtEpochMillis
        var start = end
        while (start > 0 && rows[start - 1].occurredAtEpochMillis == ts) {
            start--
        }
        for (i in start..end) {
            val row = rows[i]
            if (!isSecondaryPairedCardReceipt(row)) {
                destination.add(row)
            }
        }
        end = start - 1
    }
}

/**
 * Reproduces the baseline SPEC.md Section 4.6 naive Passbook spend calculator prior to the
 * 5-state ledger upgrade (which treats mandate caps, 24h pre-debit alerts, and bank-to-card /
 * bank-to-wallet transfers as immediate posted debits while only skipping failed/declined
 * alerts, credit receipts, and exact 12-digit RRN duplicates).
 */
object BaselineSpec46Simulator {
    private val FAILED_REGEX = Regex("\\b(failed|declined|unsuccessful|could not be processed|timed out)\\b", RegexOption.IGNORE_CASE)
    private val CREDIT_RECEIPT_REGEX = Regex("\\b(payment of .* received|credited to)\\b", RegexOption.IGNORE_CASE)
    private val AMOUNT_REGEX = Regex("(?:inr|rs\\.?|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE)
    private val RRN_REGEX =
        Regex("(?:upi\\s*ref(?:\\s*no\\.?)?|rrn|ref(?:\\s*no\\.?)?|utr)\\s*[:#-]?\\s*(\\d{12})\\b", RegexOption.IGNORE_CASE)

    fun simulateNaiveMonthlySpendPaise(messages: List<PassbookSmsRecord>): Long {
        val seenRrns = mutableSetOf<String>()
        var totalPaise = 0L

        for (sms in messages.sortedBy { it.timestampEpochMillis }) {
            val body = sms.body
            if (FAILED_REGEX.containsMatchIn(body)) continue
            if (CREDIT_RECEIPT_REGEX.containsMatchIn(body)) continue

            val rrn = RRN_REGEX.find(body)?.groupValues?.getOrNull(1)
            if (rrn != null && !seenRrns.add(rrn)) continue

            val amountStr = AMOUNT_REGEX.find(body)?.groupValues?.getOrNull(1) ?: continue
            val rupees = amountStr.replace(",", "").toDoubleOrNull() ?: continue
            totalPaise += kotlin.math.round(rupees * 100.0).toLong()
        }
        return totalPaise
    }
}
