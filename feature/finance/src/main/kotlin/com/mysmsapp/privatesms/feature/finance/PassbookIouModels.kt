package com.mysmsapp.privatesms.feature.finance

import android.content.res.Resources
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.util.Locale
import kotlin.math.abs

enum class PassbookIouDirection {
    LENT,
    BORROWED,
    ;

    companion object {
        fun fromStoredValue(raw: String?): PassbookIouDirection =
            when (raw?.trim()?.uppercase(Locale.ROOT)) {
                "BORROWED" -> BORROWED
                else -> LENT
            }
    }
}

enum class PassbookIouStatus {
    OPEN,
    SETTLED,
    ;

    companion object {
        fun fromStoredValue(raw: String?): PassbookIouStatus =
            when (raw?.trim()?.uppercase(Locale.ROOT)) {
                "SETTLED" -> SETTLED
                else -> OPEN
            }
    }
}

enum class PassbookIouFilter {
    OPEN,
    SETTLED,
    ALL,
}

enum class PassbookSplitMode {
    EQUAL,
    EXACT,
    PERCENTAGE,
    SHARES,
    ;

    companion object {
        fun fromStoredValue(raw: String?): PassbookSplitMode? =
            when (raw?.trim()?.uppercase(Locale.ROOT)) {
                "EQUAL" -> EQUAL
                "EXACT" -> EXACT
                "PERCENTAGE" -> PERCENTAGE
                "SHARES" -> SHARES
                else -> null
            }
    }
}

data class PassbookIouEntry(
    val iouId: String,
    val counterpartyName: String,
    val normalizedCounterpartyKey: String,
    val direction: PassbookIouDirection,
    val principalAmountPaise: Long,
    val currencyCode: String = "INR",
    val sourceTransactionId: String? = null,
    val dueDateEpochMillis: Long? = null,
    val note: String? = null,
    val settlementStatus: PassbookIouStatus = PassbookIouStatus.OPEN,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
    val splitGroupId: String? = null,
    val splitMode: PassbookSplitMode? = null,
)

data class PassbookIouSettlementLink(
    val settlementId: String,
    val iouId: String,
    val repaymentTransactionId: String? = null,
    val amountPaise: Long,
    val note: String? = null,
    val settledAtEpochMillis: Long = 0L,
    val createdAtEpochMillis: Long = 0L,
    val updatedAtEpochMillis: Long = 0L,
)

data class PassbookIouEntrySummary(
    val entry: PassbookIouEntry,
    val settlements: List<PassbookIouSettlementLink>,
    val principalPaise: Long,
    val settledPaise: Long,
    val remainingPaise: Long,
    val effectiveStatus: PassbookIouStatus,
)

data class PassbookIouCounterpartyBalance(
    val normalizedCounterpartyKey: String,
    val displayName: String,
    val currencyCode: String,
    /** Positive means counterparty owes user; negative means user owes counterparty; zero means settled/even. */
    val netBalancePaise: Long,
    val openEntryCount: Int,
    val settledEntryCount: Int,
    val isSettled: Boolean,
    val entries: List<PassbookIouEntrySummary>,
)

data class PassbookIouCurrencyTotals(
    val currencyCode: String,
    val totalOwedToUserPaise: Long = 0L,
    val totalUserOwesPaise: Long = 0L,
    val netBalancePaise: Long = 0L,
)

data class PassbookIouLedgerSummary(
    val totalOwedToUserPaise: Long = 0L,
    val totalUserOwesPaise: Long = 0L,
    val netBalancePaise: Long = 0L,
    val counterparties: List<PassbookIouCounterpartyBalance> = emptyList(),
    val entriesBySourceTransactionId: Map<String, List<PassbookIouEntrySummary>> = emptyMap(),
    /**
     * Primary display currency code derived from ledger entries (falls back to "INR" when empty).
     * Scalar totals mirror the primary currency only and never sum across distinct currencies.
     */
    val currencyCode: String = "INR",
    val currencyTotals: List<PassbookIouCurrencyTotals> = emptyList(),
) {
    val hasAnyEntries: Boolean
        get() = counterparties.isNotEmpty()

    val openCounterpartyCount: Int
        get() = counterparties.count { !it.isSettled }

    val settledCounterpartyCount: Int
        get() = counterparties.count { it.isSettled }

    fun filterCounterparties(filter: PassbookIouFilter): List<PassbookIouCounterpartyBalance> =
        when (filter) {
            PassbookIouFilter.OPEN -> counterparties.filterNot { it.isSettled }
            PassbookIouFilter.SETTLED -> counterparties.filter { it.isSettled }
            PassbookIouFilter.ALL -> counterparties
        }

    companion object {
        val EMPTY = PassbookIouLedgerSummary()
    }
}

/**
 * Pure-Kotlin calculator for Passbook IOU balances, settlements, and per-counterparty netting.
 */
object PassbookIouCalculator {
    private val MULTIPLE_WHITESPACE_REGEX = Regex("\\s+")

    fun sanitizeCounterpartyName(raw: String): String =
        AccountMaskValidator
            .redactAccountRuns(raw)
            .trim()
            .replace(MULTIPLE_WHITESPACE_REGEX, " ")
            .take(MAX_COUNTERPARTY_NAME_LENGTH)

    fun normalizeCounterpartyKey(raw: String): String =
        sanitizeCounterpartyName(raw)
            .lowercase(Locale.ROOT)

    fun sanitizeNote(raw: String?): String? =
        raw
            ?.let { AccountMaskValidator.redactAccountRuns(it).trim() }
            ?.takeIf { it.isNotEmpty() }
            ?.take(MAX_IOU_NOTE_LENGTH)

    fun normalizeCurrencyCode(raw: String?): String =
        raw
            ?.trim()
            ?.uppercase(Locale.ROOT)
            ?.takeIf { it.length == 3 && it.all(Char::isLetter) }
            ?: "INR"

    fun isCompatibleRepaymentTransaction(
        entry: PassbookIouEntry,
        transaction: FinancialTransaction,
    ): Boolean =
        transaction.id != entry.sourceTransactionId &&
            normalizeCurrencyCode(transaction.currencyCode) == normalizeCurrencyCode(entry.currencyCode)

    fun filterRepaymentCandidates(
        entry: PassbookIouEntry,
        candidateTransactions: List<FinancialTransaction>,
        limit: Int = DEFAULT_MAX_REPAYMENT_CANDIDATES,
    ): List<FinancialTransaction> {
        val preferredDirection =
            if (entry.direction == PassbookIouDirection.LENT) {
                TransactionDirection.CREDIT
            } else {
                TransactionDirection.DEBIT
            }
        return candidateTransactions
            .asSequence()
            .filter { isCompatibleRepaymentTransaction(entry, it) }
            .sortedWith(
                compareByDescending<FinancialTransaction> { it.direction == preferredDirection }
                    .thenByDescending { it.occurredAtEpochMillis },
            ).take(limit)
            .toList()
    }

    fun evaluateEntry(
        entry: PassbookIouEntry,
        settlements: List<PassbookIouSettlementLink>,
    ): PassbookIouEntrySummary {
        val sortedSettlements =
            settlements
                .asSequence()
                .filter { it.iouId == entry.iouId && it.amountPaise > 0L }
                .sortedWith(
                    compareByDescending<PassbookIouSettlementLink> { it.settledAtEpochMillis }
                        .thenByDescending { it.updatedAtEpochMillis }
                        .thenBy { it.settlementId },
                ).toList()
        val principalPaise = entry.principalAmountPaise.coerceAtLeast(1L)
        val settledPaise = sortedSettlements.sumOf { it.amountPaise }.coerceAtLeast(0L)
        val remainingPaise =
            if (entry.settlementStatus == PassbookIouStatus.SETTLED) {
                0L
            } else {
                (principalPaise - settledPaise).coerceAtLeast(0L)
            }
        val effectiveStatus =
            if (remainingPaise == 0L) {
                PassbookIouStatus.SETTLED
            } else {
                PassbookIouStatus.OPEN
            }
        return PassbookIouEntrySummary(
            entry = entry,
            settlements = sortedSettlements,
            principalPaise = principalPaise,
            settledPaise = settledPaise,
            remainingPaise = remainingPaise,
            effectiveStatus = effectiveStatus,
        )
    }

    fun evaluateLedger(
        entries: List<PassbookIouEntry>,
        settlementLinks: List<PassbookIouSettlementLink>,
    ): PassbookIouLedgerSummary {
        if (entries.isEmpty()) return PassbookIouLedgerSummary.EMPTY

        val settlementsByIouId = settlementLinks.groupBy { it.iouId }
        val entrySummaries =
            entries
                .sortedWith(
                    compareBy<PassbookIouEntry> { it.settlementStatus == PassbookIouStatus.SETTLED }
                        .thenByDescending { it.updatedAtEpochMillis }
                        .thenBy { it.iouId },
                ).map { entry ->
                    evaluateEntry(
                        entry = entry,
                        settlements = settlementsByIouId[entry.iouId].orEmpty(),
                    )
                }

        val entriesBySourceTransactionId =
            entrySummaries
                .mapNotNull { summary ->
                    val sourceId =
                        summary.entry.sourceTransactionId
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    sourceId?.let { it to summary }
                }.groupBy(
                    keySelector = { it.first },
                    valueTransform = { it.second },
                )

        val counterparties = buildCounterpartyBalances(entrySummaries)
        val currencyTotals = buildCurrencyTotals(counterparties)
        val primaryTotals = currencyTotals.firstOrNull()

        return PassbookIouLedgerSummary(
            totalOwedToUserPaise = primaryTotals?.totalOwedToUserPaise ?: 0L,
            totalUserOwesPaise = primaryTotals?.totalUserOwesPaise ?: 0L,
            netBalancePaise = primaryTotals?.netBalancePaise ?: 0L,
            counterparties = counterparties,
            entriesBySourceTransactionId = entriesBySourceTransactionId,
            currencyCode = primaryTotals?.currencyCode ?: "INR",
            currencyTotals = currencyTotals,
        )
    }

    private fun buildCurrencyTotals(counterparties: List<PassbookIouCounterpartyBalance>): List<PassbookIouCurrencyTotals> {
        val grouped = counterparties.groupBy { normalizeCurrencyCode(it.currencyCode) }
        val sortedCodes =
            grouped.keys.sortedWith(
                compareBy<String> { it != FinancialTransaction.DEFAULT_CURRENCY_CODE }
                    .thenBy { it },
            )
        return sortedCodes.map { code ->
            val group = grouped[code].orEmpty()
            val owed = group.filter { it.netBalancePaise > 0L }.sumOf { it.netBalancePaise }
            val owes = group.filter { it.netBalancePaise < 0L }.sumOf { -it.netBalancePaise }
            PassbookIouCurrencyTotals(
                currencyCode = code,
                totalOwedToUserPaise = owed,
                totalUserOwesPaise = owes,
                netBalancePaise = owed - owes,
            )
        }
    }

    private fun buildCounterpartyBalances(entrySummaries: List<PassbookIouEntrySummary>): List<PassbookIouCounterpartyBalance> =
        entrySummaries
            .groupBy { it.entry.normalizedCounterpartyKey to normalizeCurrencyCode(it.entry.currencyCode) }
            .map { (groupKey, group) ->
                val (normalizedKey, currencyCode) = groupKey
                val displayName =
                    group.maxByOrNull { it.entry.updatedAtEpochMillis }?.entry?.counterpartyName
                        ?: normalizedKey
                val owedToUserPaise =
                    group
                        .filter { it.entry.direction == PassbookIouDirection.LENT }
                        .sumOf { it.remainingPaise }
                val userOwesPaise =
                    group
                        .filter { it.entry.direction == PassbookIouDirection.BORROWED }
                        .sumOf { it.remainingPaise }
                val openEntryCount = group.count { it.effectiveStatus == PassbookIouStatus.OPEN }
                val settledEntryCount = group.count { it.effectiveStatus == PassbookIouStatus.SETTLED }
                PassbookIouCounterpartyBalance(
                    normalizedCounterpartyKey = normalizedKey,
                    displayName = displayName,
                    currencyCode = currencyCode,
                    netBalancePaise = owedToUserPaise - userOwesPaise,
                    openEntryCount = openEntryCount,
                    settledEntryCount = settledEntryCount,
                    isSettled = openEntryCount == 0,
                    entries =
                        group.sortedWith(
                            compareBy<PassbookIouEntrySummary> { it.effectiveStatus == PassbookIouStatus.SETTLED }
                                .thenByDescending { it.entry.updatedAtEpochMillis }
                                .thenBy { it.entry.iouId },
                        ),
                )
            }.sortedWith(
                compareBy<PassbookIouCounterpartyBalance> { it.isSettled }
                    .thenByDescending { kotlin.math.abs(it.netBalancePaise) }
                    .thenBy { it.displayName.lowercase(Locale.ROOT) }
                    .thenBy { it.currencyCode },
            )

    const val MAX_COUNTERPARTY_NAME_LENGTH = 80
    const val MAX_IOU_NOTE_LENGTH = 240
    const val DEFAULT_MAX_REPAYMENT_CANDIDATES = 12
}

data class PassbookSplitSummaryItem(
    val counterpartyName: String,
    val amountPaise: Long,
    val status: PassbookIouStatus? = null,
)

/**
 * Plain-text formatters for draft-only SMS reminders and shareable IOU / bill-split summaries
 * backed by localized Android string and plural resources. Every user-provided label and note is
 * redacted with [AccountMaskValidator] so raw account numbers are never exported.
 */
object PassbookIouTextFormatter {
    fun formatCounterpartyReminderSms(
        resources: Resources,
        counterparty: PassbookIouCounterpartyBalance,
    ): String {
        val safeName =
            PassbookIouCalculator
                .sanitizeCounterpartyName(counterparty.displayName)
                .ifEmpty { resources.getString(R.string.passbook_iou_export_reminder_fallback_name) }
        val currencyCode = PassbookIouCalculator.normalizeCurrencyCode(counterparty.currencyCode)
        val formattedAbsNet = InrCurrencyFormatter.formatAmount(abs(counterparty.netBalancePaise), currencyCode)
        val openCount = counterparty.openEntryCount
        val openItemsLabel =
            resources.getQuantityString(R.plurals.passbook_iou_export_open_items, openCount, openCount)
        return when {
            counterparty.netBalancePaise > 0L ->
                resources.getString(
                    R.string.passbook_iou_export_reminder_they_owe,
                    safeName,
                    formattedAbsNet,
                    openItemsLabel,
                )
            counterparty.netBalancePaise < 0L ->
                resources.getString(
                    R.string.passbook_iou_export_reminder_you_owe,
                    safeName,
                    formattedAbsNet,
                    openItemsLabel,
                )
            openCount > 0 ->
                resources.getString(
                    R.string.passbook_iou_export_reminder_net_zero_open,
                    safeName,
                    openItemsLabel,
                    formattedAbsNet,
                )
            else ->
                resources.getString(R.string.passbook_iou_export_reminder_settled, safeName)
        }
    }

    fun formatCounterpartySummaryText(
        resources: Resources,
        counterparty: PassbookIouCounterpartyBalance,
    ): String {
        val safeName =
            PassbookIouCalculator
                .sanitizeCounterpartyName(counterparty.displayName)
                .ifEmpty { resources.getString(R.string.passbook_iou_export_summary_fallback_name) }
        val currencyCode = PassbookIouCalculator.normalizeCurrencyCode(counterparty.currencyCode)
        val formattedAbsNet = InrCurrencyFormatter.formatAmount(abs(counterparty.netBalancePaise), currencyCode)
        val netLine =
            when {
                counterparty.netBalancePaise > 0L ->
                    resources.getString(
                        R.string.passbook_iou_export_summary_net_they_owe,
                        safeName,
                        formattedAbsNet,
                    )
                counterparty.netBalancePaise < 0L ->
                    resources.getString(
                        R.string.passbook_iou_export_summary_net_you_owe,
                        safeName,
                        formattedAbsNet,
                    )
                else ->
                    resources.getString(R.string.passbook_iou_export_summary_net_settled, formattedAbsNet)
            }
        return buildString {
            appendLine(resources.getString(R.string.passbook_iou_export_summary_header, safeName, currencyCode))
            appendLine(netLine)
            append(
                resources.getString(
                    R.string.passbook_iou_export_summary_counts,
                    counterparty.openEntryCount,
                    counterparty.settledEntryCount,
                ),
            )
            counterparty.entries.forEach { summary ->
                appendLine()
                append(formatCounterpartyEntryLine(resources, summary, currencyCode))
            }
        }
    }

    private fun formatCounterpartyEntryLine(
        resources: Resources,
        summary: PassbookIouEntrySummary,
        currencyCode: String,
    ): String {
        val directionLabel =
            resources.getString(
                if (summary.entry.direction == PassbookIouDirection.LENT) {
                    R.string.passbook_iou_direction_lent
                } else {
                    R.string.passbook_iou_direction_borrowed
                },
            )
        val statusLabel =
            resources.getString(
                if (summary.effectiveStatus == PassbookIouStatus.SETTLED) {
                    R.string.passbook_iou_status_settled
                } else {
                    R.string.passbook_iou_status_open
                },
            )
        val remaining = InrCurrencyFormatter.formatAmount(summary.remainingPaise, currencyCode)
        val principal = InrCurrencyFormatter.formatAmount(summary.principalPaise, currencyCode)
        val safeNote = PassbookIouCalculator.sanitizeNote(summary.entry.note)
        return if (safeNote != null) {
            resources.getString(
                R.string.passbook_iou_export_summary_entry_line_with_note,
                directionLabel,
                statusLabel,
                remaining,
                principal,
                safeNote,
            )
        } else {
            resources.getString(
                R.string.passbook_iou_export_summary_entry_line,
                directionLabel,
                statusLabel,
                remaining,
                principal,
            )
        }
    }

    @Suppress("LongParameterList")
    fun formatBillSplitSummaryText(
        resources: Resources,
        merchantName: String?,
        totalAmountPaise: Long,
        currencyCode: String,
        summaries: List<PassbookIouEntrySummary>,
        splitMode: PassbookSplitMode? = null,
        note: String? = null,
    ): String {
        val items =
            summaries.map { summary ->
                PassbookSplitSummaryItem(
                    counterpartyName = summary.entry.counterpartyName,
                    amountPaise = summary.principalPaise,
                    status = summary.effectiveStatus,
                )
            }
        val effectiveMode = splitMode ?: summaries.firstNotNullOfOrNull { it.entry.splitMode }
        val effectiveNote = note ?: summaries.firstNotNullOfOrNull { it.entry.note }
        val counterpartyTotalPaise = summaries.sumOf { it.principalPaise }
        val selfSharePaise = (totalAmountPaise - counterpartyTotalPaise).coerceAtLeast(0L)
        return formatBillSplitDraftSummaryText(
            resources = resources,
            merchantName = merchantName,
            totalAmountPaise = totalAmountPaise,
            currencyCode = currencyCode,
            items = items,
            selfSharePaise = selfSharePaise,
            splitMode = effectiveMode,
            note = effectiveNote,
        )
    }

    @Suppress("LongParameterList")
    fun formatBillSplitDraftSummaryText(
        resources: Resources,
        merchantName: String?,
        totalAmountPaise: Long,
        currencyCode: String,
        items: List<PassbookSplitSummaryItem>,
        selfSharePaise: Long = 0L,
        splitMode: PassbookSplitMode? = null,
        note: String? = null,
    ): String {
        val normalizedCurrency = PassbookIouCalculator.normalizeCurrencyCode(currencyCode)
        val safeMerchant =
            merchantName
                ?.let { PassbookIouCalculator.sanitizeCounterpartyName(it) }
                ?.takeIf { it.isNotEmpty() }
                ?: resources.getString(R.string.passbook_iou_export_split_fallback_merchant)
        val formattedTotal = InrCurrencyFormatter.formatAmount(totalAmountPaise.coerceAtLeast(0L), normalizedCurrency)
        val safeNote = PassbookIouCalculator.sanitizeNote(note)
        return buildString {
            append(
                if (splitMode != null) {
                    resources.getString(
                        R.string.passbook_iou_export_split_header_with_mode,
                        safeMerchant,
                        formattedTotal,
                        formatSplitModeName(resources, splitMode),
                    )
                } else {
                    resources.getString(R.string.passbook_iou_export_split_header, safeMerchant, formattedTotal)
                },
            )
            if (selfSharePaise > 0L) {
                val formattedSelf = InrCurrencyFormatter.formatAmount(selfSharePaise, normalizedCurrency)
                appendLine()
                append(resources.getString(R.string.passbook_iou_export_split_self_share, formattedSelf))
            }
            items.forEach { item ->
                appendLine()
                append(formatSplitParticipantLine(resources, item, normalizedCurrency))
            }
            if (safeNote != null) {
                appendLine()
                append(resources.getString(R.string.passbook_iou_export_split_note, safeNote))
            }
        }
    }

    private fun formatSplitParticipantLine(
        resources: Resources,
        item: PassbookSplitSummaryItem,
        normalizedCurrency: String,
    ): String {
        val safeCounterparty =
            PassbookIouCalculator
                .sanitizeCounterpartyName(item.counterpartyName)
                .ifEmpty { resources.getString(R.string.passbook_iou_export_split_fallback_participant) }
        val formattedShare = InrCurrencyFormatter.formatAmount(item.amountPaise.coerceAtLeast(0L), normalizedCurrency)
        return if (item.status != null) {
            val statusLabel =
                resources.getString(
                    if (item.status == PassbookIouStatus.SETTLED) {
                        R.string.passbook_iou_status_settled
                    } else {
                        R.string.passbook_iou_status_open
                    },
                )
            resources.getString(
                R.string.passbook_iou_export_split_participant_line_with_status,
                safeCounterparty,
                formattedShare,
                statusLabel,
            )
        } else {
            resources.getString(
                R.string.passbook_iou_export_split_participant_line,
                safeCounterparty,
                formattedShare,
            )
        }
    }

    private fun formatSplitModeName(
        resources: Resources,
        mode: PassbookSplitMode,
    ): String =
        resources.getString(
            when (mode) {
                PassbookSplitMode.EQUAL -> R.string.passbook_split_mode_equal
                PassbookSplitMode.EXACT -> R.string.passbook_split_mode_exact
                PassbookSplitMode.PERCENTAGE -> R.string.passbook_split_mode_percentage
                PassbookSplitMode.SHARES -> R.string.passbook_split_mode_shares
            },
        )
}
