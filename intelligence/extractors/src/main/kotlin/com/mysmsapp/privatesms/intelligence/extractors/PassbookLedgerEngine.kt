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
                ?: sortedSms.maxOfOrNull { it.timestampEpochMillis }
                ?: 0L

        val ledgerRows = mutableListOf<FinancialTransaction>()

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
            if (extracted.rrn != null && extracted.direction == TransactionDirection.DEBIT) {
                val duplicateIdx =
                    ledgerRows.indexOfFirst { existing ->
                        existing.rrn == extracted.rrn &&
                            existing.amountPaise == extracted.amountPaise &&
                            existing.direction == TransactionDirection.DEBIT &&
                            existing.state == extracted.state
                    }
                if (duplicateIdx >= 0) {
                    val existing = ledgerRows[duplicateIdx]
                    ledgerRows[duplicateIdx] = mergeDuplicateDebit(existing, extracted)
                    continue
                }
            }

            // 2. Pair credit card bill repayment receipt (e.g. SMS-10) with bank card-bill debit (e.g. SMS-09)
            if (extracted.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                extracted.accountKind == AccountKind.RUPAY_CREDIT_CARD &&
                extracted.direction == TransactionDirection.CREDIT
            ) {
                val pairedBankDebitIdx =
                    ledgerRows.indexOfLast { existing ->
                        existing.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                            existing.accountKind == AccountKind.BANK_ACCOUNT &&
                            existing.amountPaise == extracted.amountPaise &&
                            (
                                (extracted.rrn != null && existing.rrn == extracted.rrn) ||
                                    (
                                        existing.counterpartyLast4 == extracted.last4 &&
                                            abs(extracted.occurredAtEpochMillis - existing.occurredAtEpochMillis) <= FORTY_EIGHT_HOURS_MS
                                    )
                            )
                    }
                if (pairedBankDebitIdx >= 0) {
                    val bankDebit = ledgerRows[pairedBankDebitIdx]
                    ledgerRows[pairedBankDebitIdx] =
                        bankDebit.copy(
                            pairedSourceSmsId = extracted.sourceSmsId,
                            counterpartyAccountId = extracted.accountId,
                            counterpartyLast4 = extracted.last4,
                            availableLimitAfterPaise = extracted.availableLimitAfterPaise ?: bankDebit.availableLimitAfterPaise,
                        )
                    // Still keep the receipt's account limit snapshot by recording it as a paired secondary metadata row?
                    // Even better: store limit timestamp via a dedicated helper or carry it on the paired row;
                    // let's keep a full internal list for account limit tracking AND avoid double-counting in activity/transfers!
                    ledgerRows.add(
                        extracted.copy(
                            pairedSourceSmsId = bankDebit.sourceSmsId,
                        ),
                    )
                    continue
                }
            }

            // 3. Requirement 4: Match settled POSTED_EXPENSE with 12-digit RRN against OPEN UPCOMING_MANDATE within 48h
            if (extracted.state == FinancialTransactionState.POSTED_EXPENSE &&
                extracted.direction == TransactionDirection.DEBIT &&
                extracted.rrn != null &&
                TWELVE_DIGIT_RRN.matches(extracted.rrn!!)
            ) {
                val candidateNoticeIdx = findMatchingOpenMandateIndex(ledgerRows, extracted)
                if (candidateNoticeIdx >= 0) {
                    val matchedNotice = ledgerRows[candidateNoticeIdx]
                    val settledTxn =
                        extracted.copy(
                            matchedMandateId = matchedNotice.id,
                            umnOrMandateRef = extracted.umnOrMandateRef ?: matchedNotice.umnOrMandateRef,
                            paymentRail = PaymentRail.UPI_AUTOPAY,
                        )
                    ledgerRows[candidateNoticeIdx] =
                        matchedNotice.copy(
                            mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                            supersededByTransactionId = settledTxn.id,
                        )
                    ledgerRows.add(settledTxn)
                    continue
                }
            }

            ledgerRows.add(extracted)
        }

        // 4. Requirement 5: Expire unmatched OPEN UPCOMING_MANDATE rows 48h after scheduled debit date
        val expiryAppliedRows = applyMandateExpiry(ledgerRows, effectiveReferenceTime)

        // 5. Requirement 8: Apply local user state / merchant overrides
        val overriddenRows = applyUserOverrides(expiryAppliedRows, userOverrides)

        return buildMonthlySummary(
            rows = overriddenRows,
            referenceTimeEpochMillis = effectiveReferenceTime,
            monthLabelOverride = monthLabelOverride,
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
        val effectiveReferenceTime =
            referenceTimeEpochMillis
                ?: transactions.maxOfOrNull { it.occurredAtEpochMillis }
                ?: 0L
        val expiryAppliedRows = applyMandateExpiry(transactions, effectiveReferenceTime)
        val overriddenRows = applyUserOverrides(expiryAppliedRows, userOverrides)
        return buildMonthlySummary(
            rows = overriddenRows,
            referenceTimeEpochMillis = effectiveReferenceTime,
            monthLabelOverride = monthLabelOverride,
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
        settledDebit: FinancialTransaction,
    ): Int {
        var bestIdx = -1
        var bestTimeDelta = Long.MAX_VALUE

        for (idx in rows.indices) {
            val candidate = rows[idx]
            if (candidate.state != FinancialTransactionState.UPCOMING_MANDATE) continue
            if (candidate.mandateStatus != MandateLifecycleStatus.OPEN) continue
            if (candidate.last4 != settledDebit.last4) continue
            if (candidate.amountPaise != settledDebit.amountPaise) continue
            if (!MerchantNormalizer.areEquivalent(candidate.merchantNormalized, settledDebit.merchantNormalized)) {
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
        persistedAccounts: List<FinancialAccountRef>? = null,
        persistedReminders: List<SmartReminderItem>? = null,
    ): MonthlyPassbookSummary {
        // Hide secondary paired card-receipt row from visible list so a paired RRN transfer shows once
        val visibleRows =
            rows.filterNot { row ->
                row.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                    row.accountKind == AccountKind.RUPAY_CREDIT_CARD &&
                    row.direction == TransactionDirection.CREDIT &&
                    row.pairedSourceSmsId != null
            }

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
        val monthlyVisibleRows =
            visibleRows.filter { it.occurredAtEpochMillis in monthStartInclusive until nextMonthStartExclusive }

        val settledExpenses = monthlyVisibleRows.filter { it.countsTowardMonthlySpend }
        val netSpendPaise = settledExpenses.sumOf { it.amountPaise }

        val excludedInternalTransfersPaise =
            monthlyVisibleRows
                .filter { it.state == FinancialTransactionState.INTERNAL_TRANSFER }
                .sumOf { it.amountPaise }

        val excludedMandateCapsPaise =
            monthlyVisibleRows
                .filter { it.state == FinancialTransactionState.MANDATE_REGISTRATION }
                .sumOf { it.maxMandateCapPaise ?: it.amountPaise }

        val expiredMandates =
            visibleRows.filter {
                it.state == FinancialTransactionState.UPCOMING_MANDATE &&
                    it.mandateStatus == MandateLifecycleStatus.EXPIRED
            }
        val monthlyExpiredOptOutMandatePaise =
            monthlyVisibleRows
                .filter {
                    it.state == FinancialTransactionState.UPCOMING_MANDATE &&
                        it.mandateStatus == MandateLifecycleStatus.EXPIRED
                }.sumOf { it.amountPaise }

        val openUpcomingMandates =
            visibleRows
                .filter {
                    it.state == FinancialTransactionState.UPCOMING_MANDATE &&
                        it.mandateStatus == MandateLifecycleStatus.OPEN
                }.sortedBy { it.scheduledDebitEpochMillis ?: it.occurredAtEpochMillis }

        val supersededCount =
            visibleRows.count {
                it.state == FinancialTransactionState.UPCOMING_MANDATE &&
                    it.mandateStatus == MandateLifecycleStatus.SUPERSEDED
            }

        val mandateRegistrations =
            visibleRows
                .filter { it.state == FinancialTransactionState.MANDATE_REGISTRATION }
                .sortedByDescending { it.occurredAtEpochMillis }

        val settledActivity =
            visibleRows
                .filter {
                    it.state == FinancialTransactionState.POSTED_EXPENSE ||
                        it.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND ||
                        it.state == FinancialTransactionState.INTERNAL_TRANSFER
                }.sortedByDescending { it.occurredAtEpochMillis }

        val derivedAccounts = deriveAccountSnapshots(rows)
        val accounts = mergePersistedAccounts(derivedAccounts, persistedAccounts)
        val derivedReminders = deriveSyncedReminders(visibleRows)
        val reminders =
            if (derivedReminders.isEmpty() && !persistedReminders.isNullOrEmpty()) {
                persistedReminders.sortedBy { it.dueAtEpochMillis }
            } else {
                derivedReminders
            }
        val chartBuckets = deriveSpendChartBuckets(settledExpenses, netSpendPaise)

        val monthLabel = monthLabelOverride ?: SmsDateFormatter.formatMonthYear(targetReferenceTime)

        return MonthlyPassbookSummary(
            monthLabel = monthLabel,
            netSpendPaise = netSpendPaise,
            settledExpenseCount = settledExpenses.size,
            excludedInternalTransferPaise = excludedInternalTransfersPaise,
            excludedMandateCapPaise = excludedMandateCapsPaise,
            expiredOptOutMandatePaise = monthlyExpiredOptOutMandatePaise,
            supersededNoticeCount = supersededCount,
            expiredNoticeCount = expiredMandates.size,
            accounts = accounts,
            openUpcomingMandates = openUpcomingMandates,
            expiredMandates = expiredMandates,
            mandateRegistrations = mandateRegistrations,
            settledActivity = settledActivity,
            allTransactions = visibleRows.sortedByDescending { it.occurredAtEpochMillis },
            syncedReminders = reminders,
            spendChartBuckets = chartBuckets,
        )
    }

    private fun deriveAccountSnapshots(rows: List<FinancialTransaction>): List<FinancialAccountRef> {
        val byAccount = rows.groupBy { it.accountId }
        val refs = mutableListOf<FinancialAccountRef>()

        for ((accountId, txns) in byAccount) {
            val ordered = txns.sortedBy { it.occurredAtEpochMillis }
            val latest = ordered.last()
            val latestWithBalance = ordered.lastOrNull { it.reportedBalanceAfterPaise != null }
            val latestWithLimit = ordered.lastOrNull { it.availableLimitAfterPaise != null }

            val upiSpendPaise =
                ordered
                    .filter { it.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND && it.direction == TransactionDirection.DEBIT }
                    .sumOf { it.amountPaise }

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
                    cycleUpiSpendPaise = upiSpendPaise,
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

    private fun deriveSyncedReminders(rows: List<FinancialTransaction>): List<SmartReminderItem> =
        rows
            .filter {
                it.state == FinancialTransactionState.UPCOMING_MANDATE ||
                    (it.userOverridden && it.umnOrMandateRef != null && it.scheduledDebitEpochMillis != null)
            }.map { txn ->
                val reminderState =
                    when (txn.mandateStatus) {
                        MandateLifecycleStatus.OPEN -> ReminderLifecycleState.ACTIVE
                        MandateLifecycleStatus.SUPERSEDED -> ReminderLifecycleState.COMPLETED
                        MandateLifecycleStatus.EXPIRED -> ReminderLifecycleState.EXPIRED
                        MandateLifecycleStatus.NONE -> ReminderLifecycleState.DISMISSED
                    }
                SmartReminderItem(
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
            }.sortedBy { it.dueAtEpochMillis }

    private fun deriveSpendChartBuckets(
        settledExpenses: List<FinancialTransaction>,
        totalSpendPaise: Long,
    ): List<SpendBreakdownBucket> {
        val autoPayPaise =
            settledExpenses
                .filter { it.state == FinancialTransactionState.POSTED_EXPENSE && it.isAutoPayMatched }
                .sumOf { it.amountPaise }

        val directBankAndWalletPaise =
            settledExpenses
                .filter { it.state == FinancialTransactionState.POSTED_EXPENSE && !it.isAutoPayMatched }
                .sumOf { it.amountPaise }

        val ruPayUpiPaise =
            settledExpenses
                .filter { it.state == FinancialTransactionState.CREDIT_CARD_UPI_SPEND }
                .sumOf { it.amountPaise }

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
