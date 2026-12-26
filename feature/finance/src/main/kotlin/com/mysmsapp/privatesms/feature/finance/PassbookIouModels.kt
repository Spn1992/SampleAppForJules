package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import java.util.Locale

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
    val owedToUserPaise: Long,
    val userOwesPaise: Long,
    /** Positive means counterparty owes user; negative means user owes counterparty; zero means settled/even. */
    val netBalancePaise: Long,
    val openEntryCount: Int,
    val settledEntryCount: Int,
    val isSettled: Boolean,
    val entries: List<PassbookIouEntrySummary>,
)

data class PassbookIouLedgerSummary(
    val totalOwedToUserPaise: Long = 0L,
    val totalUserOwesPaise: Long = 0L,
    val netBalancePaise: Long = 0L,
    val counterparties: List<PassbookIouCounterpartyBalance> = emptyList(),
    val entriesBySourceTransactionId: Map<String, PassbookIouEntrySummary> = emptyMap(),
    /**
     * Primary display currency code derived from ledger entries (falls back to "INR" when empty).
     * Mixed-currency aggregation across distinct currencies is not converted; the primary entry currency is displayed.
     */
    val currencyCode: String = "INR",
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

    fun computeEffectiveStatus(
        principalAmountPaise: Long,
        totalSettledPaise: Long,
        storedStatus: PassbookIouStatus = PassbookIouStatus.OPEN,
    ): PassbookIouStatus {
        val principal = principalAmountPaise.coerceAtLeast(1L)
        val settled = totalSettledPaise.coerceAtLeast(0L)
        return if (settled >= principal || storedStatus == PassbookIouStatus.SETTLED) {
            PassbookIouStatus.SETTLED
        } else {
            PassbookIouStatus.OPEN
        }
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
                }.toMap()

        val counterparties = buildCounterpartyBalances(entrySummaries)

        val totalOwedToUserPaise =
            counterparties
                .filter { it.netBalancePaise > 0L }
                .sumOf { it.netBalancePaise }
        val totalUserOwesPaise =
            counterparties
                .filter { it.netBalancePaise < 0L }
                .sumOf { -it.netBalancePaise }

        val displayCurrencyCode =
            normalizeCurrencyCode(
                entrySummaries.firstOrNull()?.entry?.currencyCode,
            )

        return PassbookIouLedgerSummary(
            totalOwedToUserPaise = totalOwedToUserPaise,
            totalUserOwesPaise = totalUserOwesPaise,
            netBalancePaise = totalOwedToUserPaise - totalUserOwesPaise,
            counterparties = counterparties,
            entriesBySourceTransactionId = entriesBySourceTransactionId,
            currencyCode = displayCurrencyCode,
        )
    }

    private fun buildCounterpartyBalances(entrySummaries: List<PassbookIouEntrySummary>): List<PassbookIouCounterpartyBalance> =
        entrySummaries
            .groupBy { it.entry.normalizedCounterpartyKey }
            .map { (normalizedKey, group) ->
                val displayName =
                    group.maxByOrNull { it.entry.updatedAtEpochMillis }?.entry?.counterpartyName
                        ?: normalizedKey
                val currencyCode = normalizeCurrencyCode(group.firstOrNull()?.entry?.currencyCode)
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
                    owedToUserPaise = owedToUserPaise,
                    userOwesPaise = userOwesPaise,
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
                    .thenBy { it.displayName.lowercase(Locale.ROOT) },
            )

    const val MAX_COUNTERPARTY_NAME_LENGTH = 80
    const val MAX_IOU_NOTE_LENGTH = 240
}
