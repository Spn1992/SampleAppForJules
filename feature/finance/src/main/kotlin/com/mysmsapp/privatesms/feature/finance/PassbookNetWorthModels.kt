package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

enum class PassbookManualAccountSide(
    val storageValue: String,
) {
    ASSET("ASSET"),
    LIABILITY("LIABILITY"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): PassbookManualAccountSide =
            entries.firstOrNull { it.storageValue.equals(raw?.trim(), ignoreCase = true) } ?: ASSET
    }
}

enum class PassbookManualAccountCategory(
    val storageValue: String,
    val side: PassbookManualAccountSide,
    val defaultLabel: String,
) {
    FIXED_DEPOSIT("FIXED_DEPOSIT", PassbookManualAccountSide.ASSET, "Fixed Deposit"),
    MUTUAL_FUNDS("MUTUAL_FUNDS", PassbookManualAccountSide.ASSET, "Mutual Funds"),
    STOCKS("STOCKS", PassbookManualAccountSide.ASSET, "Stocks"),
    EPF_PPF("EPF_PPF", PassbookManualAccountSide.ASSET, "EPF / PPF"),
    GOLD("GOLD", PassbookManualAccountSide.ASSET, "Gold"),
    PROPERTY("PROPERTY", PassbookManualAccountSide.ASSET, "Property"),
    OTHER_ASSET("OTHER_ASSET", PassbookManualAccountSide.ASSET, "Other Asset"),
    HOME_LOAN("HOME_LOAN", PassbookManualAccountSide.LIABILITY, "Home Loan"),
    CAR_LOAN("CAR_LOAN", PassbookManualAccountSide.LIABILITY, "Car Loan"),
    EDUCATION_LOAN("EDUCATION_LOAN", PassbookManualAccountSide.LIABILITY, "Education Loan"),
    PERSONAL_LOAN("PERSONAL_LOAN", PassbookManualAccountSide.LIABILITY, "Personal Loan"),
    OTHER_LIABILITY("OTHER_LIABILITY", PassbookManualAccountSide.LIABILITY, "Other Liability"),
    ;

    companion object {
        fun forSide(side: PassbookManualAccountSide): List<PassbookManualAccountCategory> = entries.filter { it.side == side }

        fun defaultFor(side: PassbookManualAccountSide): PassbookManualAccountCategory =
            when (side) {
                PassbookManualAccountSide.ASSET -> FIXED_DEPOSIT
                PassbookManualAccountSide.LIABILITY -> HOME_LOAN
            }

        fun fromStorageValue(
            raw: String?,
            side: PassbookManualAccountSide,
        ): PassbookManualAccountCategory =
            entries.firstOrNull {
                it.storageValue.equals(raw?.trim(), ignoreCase = true) && it.side == side
            } ?: entries.firstOrNull {
                it.storageValue.equals(raw?.trim(), ignoreCase = true)
            } ?: defaultFor(side)
    }
}

data class PassbookManualAccount(
    val accountId: String,
    val name: String,
    val side: PassbookManualAccountSide,
    val category: PassbookManualAccountCategory,
    val currentBalancePaise: Long,
    val currencyCode: String = "INR",
    val note: String? = null,
    val isHidden: Boolean = false,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
) {
    fun withAdjustedBalance(
        deltaPaise: Long,
        updatedAtEpochMillis: Long,
    ): PassbookManualAccount =
        copy(
            currentBalancePaise = (currentBalancePaise + deltaPaise).coerceAtLeast(0L),
            updatedAtEpochMillis = updatedAtEpochMillis,
        )
}

/**
 * Computes the signed balance delta (in paise) that [entry] applies to a manual Net Worth [account].
 *
 * - For [PassbookManualAccountSide.ASSET]: inflows (transfer destination or credit) increase
 *   balance (`+amountPaise`); outflows (transfer source or debit) decrease balance (`-amountPaise`).
 * - For [PassbookManualAccountSide.LIABILITY]: repayments (transfer destination or credit) reduce
 *   owed balance (`-amountPaise`); draws/charges (transfer source or debit) increase owed balance
 *   (`+amountPaise`).
 */
fun computeManualAccountBalanceDeltaPaise(
    account: PassbookManualAccount,
    entry: ManualCashExpense,
): Long {
    if (entry.amountPaise <= 0L) return 0L
    val sourceId = entry.accountId.trim()
    val destId = entry.counterpartyAccountId?.trim()?.takeIf { it.isNotEmpty() }
    if (sourceId == destId) return 0L
    val signedAssetDelta =
        when (entry.direction) {
            TransactionDirection.NEUTRAL ->
                when (account.accountId) {
                    destId -> entry.amountPaise
                    sourceId -> -entry.amountPaise
                    else -> 0L
                }
            TransactionDirection.CREDIT -> if (account.accountId == sourceId) entry.amountPaise else 0L
            TransactionDirection.DEBIT -> if (account.accountId == sourceId) -entry.amountPaise else 0L
            TransactionDirection.NOTICE -> 0L
        }
    return when (account.side) {
        PassbookManualAccountSide.ASSET -> signedAssetDelta
        PassbookManualAccountSide.LIABILITY -> -signedAssetDelta
    }
}

/**
 * Applies opt-in balance adjustments to matching [PassbookManualAccount] rows for [entry].
 * When [applyAdjustment] is false, returns [manualAccounts] unchanged.
 */
fun applyManualEntryBalanceAdjustments(
    manualAccounts: List<PassbookManualAccount>,
    entry: ManualCashExpense,
    applyAdjustment: Boolean,
    updatedAtEpochMillis: Long = entry.updatedAtEpochMillis,
): List<PassbookManualAccount> {
    if (!applyAdjustment || manualAccounts.isEmpty()) return manualAccounts
    return manualAccounts.map { account ->
        val delta = computeManualAccountBalanceDeltaPaise(account, entry)
        if (delta == 0L) {
            account
        } else {
            account.withAdjustedBalance(deltaPaise = delta, updatedAtEpochMillis = updatedAtEpochMillis)
        }
    }
}

/**
 * Computes the net signed balance delta (`newDelta - oldDelta`, in paise) per affected manual
 * Net Worth account when transitioning from [previousEntry] to [nextEntry].
 *
 * Entries that are `null` or have [ManualCashExpense.adjustsManualNetWorthBalance] set to `false`
 * contribute a zero delta, so:
 * - Creating an adjusted entry yields `+newDelta`.
 * - Editing an entry yields `newDelta - oldDelta` across both previous and new accounts.
 * - Toggling adjustment off or deleting an adjusted entry yields `-oldDelta`.
 */
fun computeManualEntryNetWorthReconciliationDeltasPaise(
    manualAccounts: List<PassbookManualAccount>,
    previousEntry: ManualCashExpense?,
    nextEntry: ManualCashExpense?,
): Map<String, Long> {
    if (manualAccounts.isEmpty()) return emptyMap()
    val deltas = LinkedHashMap<String, Long>()
    for (account in manualAccounts) {
        val oldDelta =
            if (previousEntry != null && previousEntry.adjustsManualNetWorthBalance) {
                computeManualAccountBalanceDeltaPaise(account, previousEntry)
            } else {
                0L
            }
        val newDelta =
            if (nextEntry != null && nextEntry.adjustsManualNetWorthBalance) {
                computeManualAccountBalanceDeltaPaise(account, nextEntry)
            } else {
                0L
            }
        val netDelta = newDelta - oldDelta
        if (netDelta != 0L) {
            deltas[account.accountId] = netDelta
        }
    }
    return deltas
}

data class PassbookNetWorthSnapshot(
    val snapshotId: String,
    val monthKey: String,
    val liquidAssetsPaise: Long,
    val manualAssetsPaise: Long,
    val cardDuesPaise: Long,
    val manualLiabilitiesPaise: Long,
    val netWorthPaise: Long,
    val capturedAtEpochMillis: Long,
) {
    val totalAssetsPaise: Long
        get() = liquidAssetsPaise + manualAssetsPaise

    val totalLiabilitiesPaise: Long
        get() = cardDuesPaise + manualLiabilitiesPaise
}

data class PassbookNetWorthSummary(
    val liquidAssetsPaise: Long,
    val hasLiquidBalance: Boolean,
    val manualAssetsPaise: Long,
    val totalAssetsPaise: Long,
    val cardDuesPaise: Long,
    val manualLiabilitiesPaise: Long,
    val totalLiabilitiesPaise: Long,
    val netLiquidPositionPaise: Long?,
    val totalNetWorthPaise: Long,
    val visibleManualAssetCount: Int,
    val visibleManualLiabilityCount: Int,
    val hiddenManualAccountCount: Int,
) {
    val hasAnyData: Boolean
        get() =
            hasLiquidBalance ||
                cardDuesPaise > 0L ||
                visibleManualAssetCount > 0 ||
                visibleManualLiabilityCount > 0

    val visibleManualAccountCount: Int
        get() = visibleManualAssetCount + visibleManualLiabilityCount

    companion object {
        val EMPTY =
            PassbookNetWorthSummary(
                liquidAssetsPaise = 0L,
                hasLiquidBalance = false,
                manualAssetsPaise = 0L,
                totalAssetsPaise = 0L,
                cardDuesPaise = 0L,
                manualLiabilitiesPaise = 0L,
                totalLiabilitiesPaise = 0L,
                netLiquidPositionPaise = null,
                totalNetWorthPaise = 0L,
                visibleManualAssetCount = 0,
                visibleManualLiabilityCount = 0,
                hiddenManualAccountCount = 0,
            )
    }
}

data class PassbookNetWorthTrendPoint(
    val monthKey: String,
    val monthLabel: String,
    val netWorthPaise: Long,
    val totalAssetsPaise: Long,
    val totalLiabilitiesPaise: Long,
    val deltaFromPreviousPaise: Long?,
    val isCurrentMonth: Boolean,
)

data class PassbookNetWorthTrendSummary(
    val points: List<PassbookNetWorthTrendPoint>,
    val maxAbsNetWorthPaise: Long,
    val latestDeltaPaise: Long?,
) {
    val isEmpty: Boolean
        get() = points.isEmpty()

    companion object {
        val EMPTY =
            PassbookNetWorthTrendSummary(
                points = emptyList(),
                maxAbsNetWorthPaise = 0L,
                latestDeltaPaise = null,
            )
    }
}

internal const val DEFAULT_NET_WORTH_TREND_MONTHS = 6
private val NET_WORTH_MONTH_LABEL_FORMATTER = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

internal fun formatNetWorthMonthKey(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = Instant.ofEpochMilli(epochMillis).atZone(zoneId).let { YearMonth.of(it.year, it.month).toString() }

internal fun formatNetWorthMonthLabel(monthKey: String): String =
    runCatching { YearMonth.parse(monthKey).format(NET_WORTH_MONTH_LABEL_FORMATTER) }
        .getOrDefault(monthKey)

internal fun netWorthSnapshotIdForMonth(monthKey: String): String = "nw_snapshot_$monthKey"

internal fun computeNetWorthSummary(
    liquidBalanceSummary: PassbookLiquidBalanceSummary,
    manualAccounts: List<PassbookManualAccount>,
): PassbookNetWorthSummary {
    val visibleManual = manualAccounts.filterNot { it.isHidden }
    val hiddenCount = manualAccounts.size - visibleManual.size
    val visibleAssets = visibleManual.filter { it.side == PassbookManualAccountSide.ASSET }
    val visibleLiabilities = visibleManual.filter { it.side == PassbookManualAccountSide.LIABILITY }

    val liquidAssetsPaise = liquidBalanceSummary.totalLiquidBalancePaise ?: 0L
    val manualAssetsPaise = visibleAssets.sumOf { it.currentBalancePaise }
    val totalAssetsPaise = liquidAssetsPaise + manualAssetsPaise

    val cardDuesPaise = liquidBalanceSummary.totalCardDuesPaise
    val manualLiabilitiesPaise = visibleLiabilities.sumOf { it.currentBalancePaise }
    val totalLiabilitiesPaise = cardDuesPaise + manualLiabilitiesPaise

    return PassbookNetWorthSummary(
        liquidAssetsPaise = liquidAssetsPaise,
        hasLiquidBalance = liquidBalanceSummary.hasLiquidBalance,
        manualAssetsPaise = manualAssetsPaise,
        totalAssetsPaise = totalAssetsPaise,
        cardDuesPaise = cardDuesPaise,
        manualLiabilitiesPaise = manualLiabilitiesPaise,
        totalLiabilitiesPaise = totalLiabilitiesPaise,
        netLiquidPositionPaise = liquidBalanceSummary.netLiquidPositionPaise,
        totalNetWorthPaise = totalAssetsPaise - totalLiabilitiesPaise,
        visibleManualAssetCount = visibleAssets.size,
        visibleManualLiabilityCount = visibleLiabilities.size,
        hiddenManualAccountCount = hiddenCount,
    )
}

internal fun computeNetWorthSummary(
    liquidPositionSummary: PassbookLiquidPositionSummary,
    manualAccounts: List<PassbookManualAccount>,
): PassbookNetWorthSummary =
    computeNetWorthSummary(
        liquidBalanceSummary =
            PassbookLiquidBalanceSummary(
                totalLiquidBalancePaise = liquidPositionSummary.totalLiquidBalancePaise,
                totalCardDuesPaise = liquidPositionSummary.totalCardDuesPaise,
                netLiquidPositionPaise = liquidPositionSummary.netLiquidPositionPaise,
                reportingLiquidAccountCount = liquidPositionSummary.reportingLiquidAccountCount,
                totalLiquidAccountCount = liquidPositionSummary.totalLiquidAccountCount,
                reportingCardDueCount = liquidPositionSummary.reportingCardDueCount,
                oldestBalanceSmsTimestampMillis = liquidPositionSummary.oldestBalanceSmsTimestampMillis,
                includesManualCash = liquidPositionSummary.includesManualCash,
            ),
        manualAccounts = manualAccounts,
    )

internal fun computeNetWorthTrendSummary(
    snapshots: List<PassbookNetWorthSnapshot>,
    currentSummary: PassbookNetWorthSummary,
    referenceTimeMillis: Long,
    maxMonths: Int = DEFAULT_NET_WORTH_TREND_MONTHS,
    zoneId: ZoneId = ZoneId.systemDefault(),
): PassbookNetWorthTrendSummary {
    val currentMonthKey = formatNetWorthMonthKey(referenceTimeMillis, zoneId)
    val byMonth = LinkedHashMap<String, PassbookNetWorthSnapshot>()
    snapshots
        .sortedBy { it.monthKey }
        .forEach { snapshot -> byMonth[snapshot.monthKey] = snapshot }

    if (currentSummary.hasAnyData) {
        val existingCurrent = byMonth[currentMonthKey]
        byMonth[currentMonthKey] =
            PassbookNetWorthSnapshot(
                snapshotId = existingCurrent?.snapshotId ?: netWorthSnapshotIdForMonth(currentMonthKey),
                monthKey = currentMonthKey,
                liquidAssetsPaise = currentSummary.liquidAssetsPaise,
                manualAssetsPaise = currentSummary.manualAssetsPaise,
                cardDuesPaise = currentSummary.cardDuesPaise,
                manualLiabilitiesPaise = currentSummary.manualLiabilitiesPaise,
                netWorthPaise = currentSummary.totalNetWorthPaise,
                capturedAtEpochMillis = existingCurrent?.capturedAtEpochMillis ?: referenceTimeMillis,
            )
    } else {
        byMonth.remove(currentMonthKey)
    }

    if (byMonth.isEmpty()) return PassbookNetWorthTrendSummary.EMPTY

    val ordered = byMonth.values.sortedBy { it.monthKey }.takeLast(maxMonths.coerceAtLeast(1))
    val points =
        ordered.mapIndexed { index, snapshot ->
            val previous = ordered.getOrNull(index - 1)
            PassbookNetWorthTrendPoint(
                monthKey = snapshot.monthKey,
                monthLabel = formatNetWorthMonthLabel(snapshot.monthKey),
                netWorthPaise = snapshot.netWorthPaise,
                totalAssetsPaise = snapshot.totalAssetsPaise,
                totalLiabilitiesPaise = snapshot.totalLiabilitiesPaise,
                deltaFromPreviousPaise = previous?.let { snapshot.netWorthPaise - it.netWorthPaise },
                isCurrentMonth = snapshot.monthKey == currentMonthKey,
            )
        }
    val maxAbs = points.maxOfOrNull { abs(it.netWorthPaise) } ?: 0L
    return PassbookNetWorthTrendSummary(
        points = points,
        maxAbsNetWorthPaise = maxAbs,
        latestDeltaPaise = points.lastOrNull()?.deltaFromPreviousPaise,
    )
}
