package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class PassbookRecurringCadence(
    val label: String,
    @StringRes val labelResId: Int,
) {
    DAILY("Daily", R.string.passbook_recurring_cadence_daily),
    WEEKLY("Weekly", R.string.passbook_recurring_cadence_weekly),
    MONTHLY("Monthly", R.string.passbook_recurring_cadence_monthly),
    QUARTERLY("Quarterly", R.string.passbook_recurring_cadence_quarterly),
    ANNUAL("Annual", R.string.passbook_recurring_cadence_annual),
    IRREGULAR("Irregular", R.string.passbook_recurring_cadence_irregular),
    ;

    val isPeriodic: Boolean
        get() = this != IRREGULAR

    fun monthlyEquivalentPaise(cycleAmountPaise: Long): Long =
        when (this) {
            DAILY -> (cycleAmountPaise.toDouble() * 365.0 / 12.0).roundToLong()
            WEEKLY -> (cycleAmountPaise.toDouble() * 52.0 / 12.0).roundToLong()
            MONTHLY -> cycleAmountPaise
            QUARTERLY -> (cycleAmountPaise.toDouble() / 3.0).roundToLong()
            ANNUAL -> (cycleAmountPaise.toDouble() / 12.0).roundToLong()
            IRREGULAR -> 0L
        }

    fun annualizedPaise(cycleAmountPaise: Long): Long =
        when (this) {
            DAILY -> cycleAmountPaise * 365L
            WEEKLY -> cycleAmountPaise * 52L
            MONTHLY -> cycleAmountPaise * 12L
            QUARTERLY -> cycleAmountPaise * 4L
            ANNUAL -> cycleAmountPaise
            IRREGULAR -> 0L
        }

    companion object {
        val manualEntries: List<PassbookRecurringCadence> =
            listOf(DAILY, WEEKLY, MONTHLY, QUARTERLY, ANNUAL)

        fun fromPersistedNameOrNull(raw: String?): PassbookRecurringCadence? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }
    }
}

enum class PassbookCommitmentKind(
    val label: String,
    @StringRes val labelResId: Int,
    val displayOrder: Int,
) {
    SUBSCRIPTION("Subscriptions", R.string.passbook_recurring_group_subscriptions, 0),
    EMI("EMIs", R.string.passbook_recurring_group_emis, 1),
    SIP("SIPs", R.string.passbook_recurring_group_sips, 2),
    BILL("Bills", R.string.passbook_recurring_group_bills, 3),
    ;

    companion object {
        fun fromPersistedNameOrNull(raw: String?): PassbookCommitmentKind? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }

        fun fromCategory(
            category: PassbookExpenseCategory,
            isAutoPayOrMandate: Boolean = false,
        ): PassbookCommitmentKind =
            when (category) {
                PassbookExpenseCategory.EMI_AND_LOANS -> EMI
                PassbookExpenseCategory.SIP_AND_INVESTMENTS -> SIP
                PassbookExpenseCategory.SUBSCRIPTIONS -> SUBSCRIPTION
                PassbookExpenseCategory.BILLS_AND_UTILITIES -> BILL
                else -> if (isAutoPayOrMandate) SUBSCRIPTION else BILL
            }
    }
}

enum class PassbookCommitmentLifecycleState(
    val label: String,
    @StringRes val labelResId: Int,
) {
    ACTIVE("Active", R.string.passbook_recurring_lifecycle_active),
    PAUSED("Paused", R.string.passbook_recurring_lifecycle_paused),
    CANCELLED("Cancelled", R.string.passbook_recurring_lifecycle_cancelled),
    ;

    companion object {
        fun fromPersistedNameOrNull(raw: String?): PassbookCommitmentLifecycleState? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }
    }
}

data class PassbookRecurringPriceChange(
    val deltaPaise: Long,
    val deltaPercent: Int,
) {
    val isIncrease: Boolean
        get() = deltaPaise > 0L
}

data class PassbookRecurringCommitmentOverride(
    val merchantKey: String,
    val lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
    val remainingInstallments: Int? = null,
    val cadenceOverride: PassbookRecurringCadence? = null,
    val commitmentKindOverride: PassbookCommitmentKind? = null,
    val updatedAtEpochMillis: Long = 0L,
    val reminderEnabled: Boolean = true,
    val reminderLeadDays: Int? = null,
)

data class PassbookRecurringCommitmentGroup(
    val kind: PassbookCommitmentKind,
    val items: List<PassbookRecurringBillItem>,
    val activeMonthlyPaise: Long,
)

private data class SettledDebitSample(
    val txn: FinancialTransaction,
    val effectiveSpendPaise: Long,
    val displayNameOverride: String? = null,
)

private data class OpenMandateSample(
    val txn: FinancialTransaction,
    val amountInrPaise: Long,
    val displayNameOverride: String? = null,
)

private data class CommitmentCollectionContext(
    val selectedAccountId: String?,
    val annotations: Map<String, TransactionAnnotation>,
    val refundTotalsByDebitId: Map<String, Long>,
    val offlineFxRates: Map<String, OfflineFxRate>,
    val compiledRuleIndex: CompiledMerchantRuleIndex,
)

private data class MerchantCommitmentInputs(
    val merchantKey: String,
    val settledDebits: List<SettledDebitSample>,
    val openMandates: List<OpenMandateSample>,
)

/**
 * Deterministic, 100% offline cadence inference, next-debit projection, and cycle-over-cycle
 * price-change detector operating strictly on local [FinancialTransaction] ledger rows.
 */
@Suppress("TooManyFunctions")
object PassbookRecurringCommitmentsEngine {
    private const val MILLIS_PER_DAY = 86_400_000L
    private const val MONTHLY_MIN_DAYS = 25L
    private const val MONTHLY_MAX_DAYS = 35L
    private const val QUARTERLY_MIN_DAYS = 80L
    private const val QUARTERLY_MAX_DAYS = 105L
    private const val ANNUAL_MIN_DAYS = 345L
    private const val ANNUAL_MAX_DAYS = 385L

    @Suppress("LongParameterList")
    fun computeSummary(
        summary: MonthlyPassbookSummary,
        periodBounds: Pair<Long, Long>?,
        selectedAccountId: String?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        maxItems: Int = Int.MAX_VALUE,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride> = emptyMap(),
        cadenceHistory: List<RecurringCadenceDebitProjection> = emptyList(),
        manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
        processedOccurrenceKeys: Set<String> = emptySet(),
        referenceTimeMillis: Long = System.currentTimeMillis(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        compiledRuleIndex: CompiledMerchantRuleIndex = CompiledMerchantRuleIndex.EMPTY,
    ): PassbookRecurringBillsSummary {
        val collectionContext =
            CommitmentCollectionContext(
                selectedAccountId = selectedAccountId,
                annotations = annotations,
                refundTotalsByDebitId = refundTotalsByDebitId,
                offlineFxRates = offlineFxRates,
                compiledRuleIndex = compiledRuleIndex,
            )
        val inputsByMerchant =
            collectMerchantInputs(
                summary = summary,
                context = collectionContext,
            )
        val cadenceEpochsByMerchant =
            groupCadenceHistoryByMerchant(cadenceHistory, collectionContext)

        val detectedItems =
            inputsByMerchant.values.mapNotNull { input ->
                val normalizedLookupKey = input.merchantKey.trim().lowercase(Locale.ROOT)
                buildCommitmentItem(
                    input = input,
                    periodBounds = periodBounds,
                    categorizer = categorizer,
                    financialMonthStartDay = financialMonthStartDay,
                    override = resolveCommitmentOverride(input, commitmentOverrides),
                    extendedDebitEpochs = cadenceEpochsByMerchant[normalizedLookupKey].orEmpty(),
                )
            }
        val manualItems =
            buildManualRecurringBillItems(
                templates = manualRecurringTemplates,
                selectedAccountId = selectedAccountId,
                periodBounds = periodBounds,
                processedOccurrenceKeys = processedOccurrenceKeys,
                referenceTimeMillis = referenceTimeMillis,
                customCategories = customCategories,
            )
        return summarizeRecurringBillItems(detectedItems + manualItems, maxItems)
    }

    private fun summarizeRecurringBillItems(
        allItems: List<PassbookRecurringBillItem>,
        maxItems: Int,
    ): PassbookRecurringBillsSummary {
        if (allItems.isEmpty()) return PassbookRecurringBillsSummary()
        val sortedAll = sortItems(allItems)
        val visibleItems = sortedAll.take(maxItems.coerceAtLeast(1))
        val activeItems = sortedAll.filter { it.isActiveCommitment }
        return PassbookRecurringBillsSummary(
            items = visibleItems,
            totalMonthlyPaise = activeItems.sumOf { it.monthlyEquivalentPaise },
            totalAnnualizedPaise = activeItems.sumOf { it.annualizedPaise },
            upcomingCount = activeItems.count { it.status == PassbookRecurringBillStatus.UPCOMING },
            paidCount = activeItems.count { it.status == PassbookRecurringBillStatus.PAID_THIS_MONTH },
            activeCount = activeItems.size,
            pausedCount = sortedAll.count { it.lifecycleState == PassbookCommitmentLifecycleState.PAUSED },
            cancelledCount = sortedAll.count { it.lifecycleState == PassbookCommitmentLifecycleState.CANCELLED },
            groupedSections = groupItems(visibleItems),
        )
    }

    fun groupItems(items: List<PassbookRecurringBillItem>): List<PassbookRecurringCommitmentGroup> {
        if (items.isEmpty()) return emptyList()
        return PassbookCommitmentKind.entries
            .sortedBy { it.displayOrder }
            .mapNotNull { kind ->
                val groupItems = items.filter { it.commitmentKind == kind }
                if (groupItems.isEmpty()) {
                    null
                } else {
                    val active = groupItems.filter { it.isActiveCommitment }
                    PassbookRecurringCommitmentGroup(
                        kind = kind,
                        items = groupItems,
                        activeMonthlyPaise = active.sumOf { it.monthlyEquivalentPaise },
                    )
                }
            }
    }

    internal fun inferCadenceFromSortedEpochs(
        sortedEpochMillis: List<Long>,
        fallbackCadence: PassbookRecurringCadence = PassbookRecurringCadence.IRREGULAR,
    ): PassbookRecurringCadence {
        if (sortedEpochMillis.size < 2) return fallbackCadence
        val intervals = ArrayList<Long>(sortedEpochMillis.size - 1)
        var prevEpochDay = Long.MIN_VALUE
        for (i in sortedEpochMillis.indices) {
            val epochDay = sortedEpochMillis[i].floorDiv(MILLIS_PER_DAY)
            if (prevEpochDay != Long.MIN_VALUE && epochDay > prevEpochDay) {
                intervals.add(epochDay - prevEpochDay)
            }
            prevEpochDay = epochDay
        }
        if (intervals.isEmpty()) return fallbackCadence
        intervals.sort()
        return cadenceForMedianDays(computeMedianDays(intervals))
    }

    private fun inferCadenceFromSortedDebits(
        sortedDebits: List<SettledDebitSample>,
        fallbackCadence: PassbookRecurringCadence,
    ): PassbookRecurringCadence {
        if (sortedDebits.size < 2) return fallbackCadence
        val intervals = ArrayList<Long>(sortedDebits.size - 1)
        var prevEpochDay = Long.MIN_VALUE
        for (i in sortedDebits.indices) {
            val epochDay = sortedDebits[i].txn.occurredAtEpochMillis.floorDiv(MILLIS_PER_DAY)
            if (prevEpochDay != Long.MIN_VALUE && epochDay > prevEpochDay) {
                intervals.add(epochDay - prevEpochDay)
            }
            prevEpochDay = epochDay
        }
        if (intervals.isEmpty()) return fallbackCadence
        intervals.sort()
        return cadenceForMedianDays(computeMedianDays(intervals))
    }

    private fun cadenceForMedianDays(medianDays: Long): PassbookRecurringCadence =
        when (medianDays) {
            in MONTHLY_MIN_DAYS..MONTHLY_MAX_DAYS -> PassbookRecurringCadence.MONTHLY
            in QUARTERLY_MIN_DAYS..QUARTERLY_MAX_DAYS -> PassbookRecurringCadence.QUARTERLY
            in ANNUAL_MIN_DAYS..ANNUAL_MAX_DAYS -> PassbookRecurringCadence.ANNUAL
            else -> PassbookRecurringCadence.IRREGULAR
        }

    @Suppress("LongParameterList")
    fun projectNextDebitEpochMillis(
        lastDebitEpochMillis: Long?,
        cadence: PassbookRecurringCadence,
        openMandateEpochMillis: Long? = null,
        lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
        remainingInstallments: Int? = null,
        zoneId: ZoneId = ZoneId.of("Asia/Kolkata"),
    ): Long? {
        if (lifecycleState != PassbookCommitmentLifecycleState.ACTIVE) return null
        if (remainingInstallments != null && remainingInstallments <= 0) return null
        if (openMandateEpochMillis != null) return openMandateEpochMillis
        val anchor = lastDebitEpochMillis ?: return null
        val zoned = Instant.ofEpochMilli(anchor).atZone(zoneId)
        val nextDate: LocalDate =
            when (cadence) {
                PassbookRecurringCadence.DAILY -> zoned.toLocalDate().plusDays(1)
                PassbookRecurringCadence.WEEKLY -> zoned.toLocalDate().plusWeeks(1)
                PassbookRecurringCadence.MONTHLY -> zoned.toLocalDate().plusMonths(1)
                PassbookRecurringCadence.QUARTERLY -> zoned.toLocalDate().plusMonths(3)
                PassbookRecurringCadence.ANNUAL -> zoned.toLocalDate().plusYears(1)
                PassbookRecurringCadence.IRREGULAR -> return null
            }
        return nextDate
            .atTime(zoned.toLocalTime())
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()
    }

    fun detectPriceChange(
        previousAmountPaise: Long?,
        latestAmountPaise: Long,
    ): PassbookRecurringPriceChange? {
        if (previousAmountPaise == null || previousAmountPaise <= 0L || latestAmountPaise <= 0L) return null
        val delta = latestAmountPaise - previousAmountPaise
        if (delta == 0L) return null
        val magnitudePct = ((abs(delta).toDouble() * 100.0) / previousAmountPaise.toDouble()).roundToInt()
        val signedPct = if (delta < 0L) -magnitudePct else magnitudePct
        return PassbookRecurringPriceChange(
            deltaPaise = delta,
            deltaPercent = signedPct,
        )
    }

    private fun computeMedianDays(sortedIntervals: List<Long>): Long {
        val mid = sortedIntervals.size / 2
        return if (sortedIntervals.size % 2 == 1) {
            sortedIntervals[mid]
        } else {
            (sortedIntervals[mid - 1] + sortedIntervals[mid]) / 2L
        }
    }

    private fun mergeDebitEpochs(
        sortedDebits: List<SettledDebitSample>,
        extendedDebitEpochs: List<Long>,
    ): List<Long> {
        if (extendedDebitEpochs.isEmpty()) {
            return sortedDebits.map { it.txn.occurredAtEpochMillis }
        }
        val merged = ArrayList<Long>(sortedDebits.size + extendedDebitEpochs.size)
        sortedDebits.forEach { merged.add(it.txn.occurredAtEpochMillis) }
        merged.addAll(extendedDebitEpochs)
        merged.sort()
        return merged
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList", "ReturnCount")
    private fun buildCommitmentItem(
        input: MerchantCommitmentInputs,
        periodBounds: Pair<Long, Long>?,
        categorizer: (FinancialTransaction) -> PassbookResolvedCategory,
        financialMonthStartDay: Int,
        override: PassbookRecurringCommitmentOverride?,
        extendedDebitEpochs: List<Long> = emptyList(),
    ): PassbookRecurringBillItem? {
        val latestSettled = input.settledDebits.lastOrNull()
        val matchingMandate = findOpenMandateForPeriod(input.openMandates, periodBounds)
        val anchorTxn = latestSettled?.txn ?: matchingMandate?.txn ?: return null
        val resolvedCategory = categorizer(anchorTxn)
        val builtInCategory = resolvedCategory.builtIn ?: PassbookExpenseCategory.OTHER

        val distinctMonths: Set<YearMonth> =
            input.settledDebits
                .map {
                    SmsDateFormatter.financialCycleYearMonthOf(
                        it.txn.occurredAtEpochMillis,
                        financialMonthStartDay,
                    )
                }.toSet()
        val hasAutoPay = input.settledDebits.any { it.txn.isAutoPayMatched } || matchingMandate != null
        val isRecurringCategory =
            builtInCategory == PassbookExpenseCategory.SUBSCRIPTIONS ||
                builtInCategory == PassbookExpenseCategory.EMI_AND_LOANS ||
                builtInCategory == PassbookExpenseCategory.SIP_AND_INVESTMENTS ||
                builtInCategory == PassbookExpenseCategory.BILLS_AND_UTILITIES
        val fallbackCadence =
            if (hasAutoPay || isRecurringCategory) {
                PassbookRecurringCadence.MONTHLY
            } else {
                PassbookRecurringCadence.IRREGULAR
            }
        val mergedDebitEpochs = mergeDebitEpochs(input.settledDebits, extendedDebitEpochs)
        val inferredCadence =
            if (extendedDebitEpochs.isNotEmpty()) {
                if (mergedDebitEpochs.size < 2) {
                    fallbackCadence
                } else {
                    inferCadenceFromSortedEpochs(mergedDebitEpochs, fallbackCadence)
                }
            } else {
                inferCadenceFromSortedDebits(
                    sortedDebits = input.settledDebits,
                    fallbackCadence = fallbackCadence,
                )
            }
        val hasPeriodicMultiMonthHistory =
            distinctMonths.size >= 2 && inferredCadence.isPeriodic
        val hasExtendedRecurringCadence =
            extendedDebitEpochs.isNotEmpty() &&
                mergedDebitEpochs.size >= 2 &&
                inferredCadence.isPeriodic
        val isRecurring =
            hasAutoPay ||
                isRecurringCategory ||
                hasPeriodicMultiMonthHistory ||
                hasExtendedRecurringCadence ||
                override != null
        if (!isRecurring) return null

        val cadence = override?.cadenceOverride ?: inferredCadence
        val lifecycleState = override?.lifecycleState ?: PassbookCommitmentLifecycleState.ACTIVE
        val remainingInstallments = override?.remainingInstallments
        val commitmentKind =
            override?.commitmentKindOverride
                ?: PassbookCommitmentKind.fromCategory(builtInCategory, hasAutoPay)

        val openMandateTimestamp =
            matchingMandate?.txn?.let { it.scheduledDebitEpochMillis ?: it.occurredAtEpochMillis }
        val projectedNextMillis =
            projectNextDebitEpochMillis(
                lastDebitEpochMillis = latestSettled?.txn?.occurredAtEpochMillis,
                cadence = cadence,
                openMandateEpochMillis = openMandateTimestamp,
                lifecycleState = lifecycleState,
                remainingInstallments = remainingInstallments,
            )

        val settledInPeriod =
            if (periodBounds == null) {
                input.settledDebits
            } else {
                input.settledDebits.filter {
                    it.txn.occurredAtEpochMillis in periodBounds.first until periodBounds.second
                }
            }

        val projectedFallsInPeriod =
            periodBounds != null &&
                projectedNextMillis != null &&
                projectedNextMillis in periodBounds.first until periodBounds.second

        val hasActivityInPeriod =
            settledInPeriod.isNotEmpty() || matchingMandate != null || projectedFallsInPeriod
        if (periodBounds != null && !hasActivityInPeriod) {
            return null
        }

        val status =
            when {
                settledInPeriod.isNotEmpty() -> PassbookRecurringBillStatus.PAID_THIS_MONTH
                matchingMandate != null || projectedFallsInPeriod -> PassbookRecurringBillStatus.UPCOMING
                else -> PassbookRecurringBillStatus.PAID_THIS_MONTH
            }

        val latestCycleAmountPaise =
            when {
                status == PassbookRecurringBillStatus.UPCOMING && matchingMandate != null ->
                    matchingMandate.amountInrPaise
                settledInPeriod.isNotEmpty() -> settledInPeriod.last().effectiveSpendPaise
                latestSettled != null -> latestSettled.effectiveSpendPaise
                else -> matchingMandate?.amountInrPaise ?: 0L
            }

        val previousAmountPaise =
            when {
                status == PassbookRecurringBillStatus.UPCOMING && matchingMandate != null ->
                    latestSettled?.effectiveSpendPaise
                input.settledDebits.size >= 2 ->
                    input.settledDebits[input.settledDebits.lastIndex - 1].effectiveSpendPaise
                else -> null
            }

        val displayDateMillis =
            when {
                status == PassbookRecurringBillStatus.UPCOMING && openMandateTimestamp != null -> openMandateTimestamp
                status == PassbookRecurringBillStatus.UPCOMING && projectedNextMillis != null -> projectedNextMillis
                settledInPeriod.isNotEmpty() -> settledInPeriod.last().txn.occurredAtEpochMillis
                else -> anchorTxn.occurredAtEpochMillis
            }

        val anchorDisplayOverride =
            if (latestSettled != null) {
                latestSettled.displayNameOverride
            } else {
                matchingMandate?.displayNameOverride
            }
        val displayName = anchorDisplayOverride ?: resolveMerchantDisplay(anchorTxn)
        return PassbookRecurringBillItem(
            merchantKey = input.merchantKey,
            merchantDisplayName = displayName,
            amountPaise = latestCycleAmountPaise,
            category = builtInCategory,
            status = status,
            dateEpochMillis = displayDateMillis,
            accountLast4 = anchorTxn.last4,
            categoryKey = resolvedCategory.key,
            categoryLabel = resolvedCategory.label,
            cadence = cadence,
            commitmentKind = commitmentKind,
            lifecycleState = lifecycleState,
            projectedNextDebitEpochMillis = projectedNextMillis,
            priceChange = detectPriceChange(previousAmountPaise, latestCycleAmountPaise),
            remainingInstallments = remainingInstallments,
            monthlyEquivalentPaise = cadence.monthlyEquivalentPaise(latestCycleAmountPaise),
            annualizedPaise = cadence.annualizedPaise(latestCycleAmountPaise),
            accountId = anchorTxn.accountId,
            reminderEnabled = override?.reminderEnabled ?: true,
            reminderLeadDays = override?.reminderLeadDays,
            currencyCode = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
        )
    }

    private fun findOpenMandateForPeriod(
        openMandates: List<OpenMandateSample>,
        periodBounds: Pair<Long, Long>?,
    ): OpenMandateSample? {
        if (openMandates.isEmpty()) return null
        if (periodBounds == null) return openMandates.first()
        return openMandates.firstOrNull { mandate ->
            val ts = mandate.txn.scheduledDebitEpochMillis ?: mandate.txn.occurredAtEpochMillis
            ts in periodBounds.first until periodBounds.second
        }
    }

    private fun sortItems(items: List<PassbookRecurringBillItem>): List<PassbookRecurringBillItem> =
        items.sortedWith(
            compareBy<PassbookRecurringBillItem> {
                when {
                    it.isActiveCommitment -> 0
                    it.lifecycleState == PassbookCommitmentLifecycleState.ACTIVE -> 1
                    it.lifecycleState == PassbookCommitmentLifecycleState.PAUSED -> 2
                    else -> 3
                }
            }.thenBy {
                if (it.status == PassbookRecurringBillStatus.UPCOMING) 0 else 1
            }.thenByDescending { it.monthlyEquivalentPaise }
                .thenBy { it.merchantDisplayName },
        )

    @Suppress("LongParameterList")
    private fun buildManualRecurringBillItems(
        templates: List<ManualRecurringTemplate>,
        selectedAccountId: String?,
        periodBounds: Pair<Long, Long>?,
        processedOccurrenceKeys: Set<String>,
        referenceTimeMillis: Long,
        customCategories: List<PassbookCustomCategory>,
    ): List<PassbookRecurringBillItem> {
        if (templates.isEmpty()) return emptyList()
        if (selectedAccountId != null && selectedAccountId != MANUAL_CASH_ACCOUNT_ID) return emptyList()
        val today = PassbookManualRecurringScheduleEngine.localDateOf(referenceTimeMillis)
        val customById = customCategories.associateBy { it.id }
        return templates
            .asSequence()
            .filter { it.isDebit && it.amountPaise > 0L && it.merchantName.isNotBlank() }
            .map { template ->
                buildManualRecurringBillItem(
                    template = template,
                    periodBounds = periodBounds,
                    processedOccurrenceKeys = processedOccurrenceKeys,
                    today = today,
                    customById = customById,
                )
            }.toList()
    }

    private fun buildManualRecurringBillItem(
        template: ManualRecurringTemplate,
        periodBounds: Pair<Long, Long>?,
        processedOccurrenceKeys: Set<String>,
        today: LocalDate,
        customById: Map<String, PassbookCustomCategory>,
    ): PassbookRecurringBillItem {
        val builtInCategory = template.categoryKey?.builtInOrNull ?: PassbookExpenseCategory.BILLS_AND_UTILITIES
        val resolvedCategory =
            resolveManualTemplateCategory(template.categoryKey, builtInCategory, customById)
        val nextDueDate =
            PassbookManualRecurringScheduleEngine.nextUpcomingDueDate(
                template = template,
                processedKeys = processedOccurrenceKeys,
                fromDate = today,
            )
        val projectedNextMillis =
            nextDueDate?.let { PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(it) }
        val lastProcessedMillis =
            template.lastProcessedDueDate?.let { PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(it) }
        val paidInPeriod =
            lastProcessedMillis != null &&
                (periodBounds == null || lastProcessedMillis in periodBounds.first until periodBounds.second)
        val status =
            if (template.isActive && projectedNextMillis != null && !paidInPeriod) {
                PassbookRecurringBillStatus.UPCOMING
            } else {
                PassbookRecurringBillStatus.PAID_THIS_MONTH
            }
        val displayDateMillis =
            projectedNextMillis
                ?: lastProcessedMillis
                ?: PassbookManualRecurringScheduleEngine.dueDateNoonEpochMillis(template.startDate)
        return PassbookRecurringBillItem(
            merchantKey = template.merchantKey,
            merchantDisplayName = template.merchantName.trim(),
            amountPaise = template.amountPaise,
            category = builtInCategory,
            status = status,
            dateEpochMillis = displayDateMillis,
            accountLast4 = MANUAL_CASH_LAST4,
            categoryKey = resolvedCategory.key,
            categoryLabel = resolvedCategory.label,
            cadence = template.cadence,
            commitmentKind = PassbookCommitmentKind.fromCategory(builtInCategory),
            lifecycleState = template.lifecycleState,
            projectedNextDebitEpochMillis = projectedNextMillis,
            priceChange = null,
            remainingInstallments = template.remainingCount,
            monthlyEquivalentPaise = template.cadence.monthlyEquivalentPaise(template.amountPaise),
            annualizedPaise = template.cadence.annualizedPaise(template.amountPaise),
            accountId = MANUAL_CASH_ACCOUNT_ID,
            manualTemplateId = template.id,
            reminderEnabled = template.reminderEnabled,
            reminderLeadDays = template.reminderLeadDays,
        )
    }

    private fun resolveManualTemplateCategory(
        categoryKey: PassbookCategoryKey?,
        fallbackBuiltIn: PassbookExpenseCategory,
        customById: Map<String, PassbookCustomCategory>,
    ): PassbookResolvedCategory {
        val customId = categoryKey?.customIdOrNull
        if (customId != null) {
            customById[customId]?.let { custom ->
                return PassbookResolvedCategory.ofCustom(custom)
            }
        }
        return PassbookResolvedCategory.ofBuiltIn(categoryKey?.builtInOrNull ?: fallbackBuiltIn)
    }
}

private fun resolveCommitmentOverride(
    input: MerchantCommitmentInputs,
    commitmentOverrides: Map<String, PassbookRecurringCommitmentOverride>,
): PassbookRecurringCommitmentOverride? {
    // Primary lookup uses the effective canonical (possibly renamed) merchantKey;
    // falls back to the anchor's raw key when an override predates a rename rule.
    commitmentOverrides[input.merchantKey]?.let { return it }
    val anchorRawKey =
        (input.settledDebits.lastOrNull()?.txn ?: input.openMandates.firstOrNull()?.txn)
            ?.let(::resolveMerchantKey)
    return anchorRawKey?.let { commitmentOverrides[it] }
}

private fun collectMerchantInputs(
    summary: MonthlyPassbookSummary,
    context: CommitmentCollectionContext,
): Map<String, MerchantCommitmentInputs> {
    val debitsByKey = collectSettledDebitsByKey(summary.settledActivity, context)
    val mandatesByKey = collectOpenMandatesByKey(summary.openUpcomingMandates, context)
    val allKeys = LinkedHashSet<String>()
    allKeys.addAll(debitsByKey.keys)
    allKeys.addAll(mandatesByKey.keys)
    return allKeys.associateWith { key ->
        MerchantCommitmentInputs(
            merchantKey = key,
            settledDebits = debitsByKey[key].orEmpty().sortedBy { it.txn.occurredAtEpochMillis },
            openMandates =
                mandatesByKey[key].orEmpty().sortedBy {
                    it.txn.scheduledDebitEpochMillis ?: it.txn.occurredAtEpochMillis
                },
        )
    }
}

private fun collectSettledDebitsByKey(
    settledActivity: List<FinancialTransaction>,
    context: CommitmentCollectionContext,
): Map<String, List<SettledDebitSample>> {
    val debitsByKey = LinkedHashMap<String, MutableList<SettledDebitSample>>()
    settledActivity.forEach { txn ->
        if (context.selectedAccountId != null && txn.accountId != context.selectedAccountId) return@forEach
        if (isManualRecurringPostedTransaction(txn)) return@forEach
        val actions = context.compiledRuleIndex.resolveActions(txn)
        val spend =
            effectiveSpendInrPaise(
                transaction = txn,
                annotation = context.annotations[txn.id],
                linkedRefundPaise = context.refundTotalsByDebitId[txn.id] ?: 0L,
                offlineFxRates = context.offlineFxRates,
                ruleExcludedFromSpend = actions?.excludeFromSpend == true,
            )
        if (spend <= 0L) return@forEach
        val renameTarget = actions?.normalizedRenameMerchantTo
        val key = resolveEffectiveMerchantKey(txn, renameTarget)
        debitsByKey.getOrPut(key) { mutableListOf() }.add(
            SettledDebitSample(txn = txn, effectiveSpendPaise = spend, displayNameOverride = renameTarget),
        )
    }
    return debitsByKey
}

private fun collectOpenMandatesByKey(
    openUpcomingMandates: List<FinancialTransaction>,
    context: CommitmentCollectionContext,
): Map<String, List<OpenMandateSample>> {
    val mandatesByKey = LinkedHashMap<String, MutableList<OpenMandateSample>>()
    openUpcomingMandates.forEach { mandate ->
        if (mandate.mandateStatus != MandateLifecycleStatus.OPEN || mandate.amountPaise <= 0L) return@forEach
        if (context.selectedAccountId != null && mandate.accountId != context.selectedAccountId) return@forEach
        val annotation = context.annotations[mandate.id]
        val actions = context.compiledRuleIndex.resolveActions(mandate)
        if (PassbookMerchantRuleEngine.isExcludedByAnnotationOrRule(annotation, actions)) return@forEach
        val amountInrPaise =
            PassbookOfflineFxResolver.resolveInrPaise(
                transaction = mandate,
                annotation = annotation,
                offlineFxRates = context.offlineFxRates,
            ) ?: return@forEach
        if (amountInrPaise <= 0L) return@forEach
        val renameTarget = actions?.normalizedRenameMerchantTo
        val key = resolveEffectiveMerchantKey(mandate, renameTarget)
        mandatesByKey.getOrPut(key) { mutableListOf() }.add(
            OpenMandateSample(txn = mandate, amountInrPaise = amountInrPaise, displayNameOverride = renameTarget),
        )
    }
    return mandatesByKey
}

private fun groupCadenceHistoryByMerchant(
    cadenceHistory: List<RecurringCadenceDebitProjection>,
    context: CommitmentCollectionContext,
): Map<String, List<Long>> {
    if (cadenceHistory.isEmpty()) return emptyMap()
    val grouped = LinkedHashMap<String, MutableList<Long>>()
    cadenceHistory.forEach { row ->
        if (context.selectedAccountId != null && row.accountId != context.selectedAccountId) return@forEach
        if (
            !isRecurringCadenceHistoryRowEligible(
                row = row,
                annotations = context.annotations,
                refundTotalsByDebitId = context.refundTotalsByDebitId,
                offlineFxRates = context.offlineFxRates,
                compiledRuleIndex = context.compiledRuleIndex,
            )
        ) {
            return@forEach
        }
        val actions = context.compiledRuleIndex.resolveActionsForMerchantKey(row.merchantKey)
        val renamedKey =
            actions
                ?.normalizedRenameMerchantTo
                ?.let(PassbookMonthlyBudgetEntity::normalizeMerchantKey)
                ?.takeIf { it.isNotEmpty() }
        val key = (renamedKey ?: row.merchantKey).trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return@forEach
        grouped.getOrPut(key) { mutableListOf() }.add(row.occurredAtEpochMillis)
    }
    return grouped
}

private fun resolveMerchantDisplay(txn: FinancialTransaction): String =
    txn.merchantDisplayName
        .trim()
        .ifEmpty { txn.merchantRaw.trim() }

private fun resolveMerchantKey(txn: FinancialTransaction): String =
    txn.merchantNormalized.trim().ifEmpty { resolveMerchantDisplay(txn).lowercase(Locale.ROOT) }

private fun resolveEffectiveMerchantKey(
    txn: FinancialTransaction,
    renameMerchantTo: String?,
): String {
    val renamedKey =
        renameMerchantTo
            ?.let(PassbookMonthlyBudgetEntity::normalizeMerchantKey)
            ?.takeIf { it.isNotEmpty() }
    return renamedKey ?: resolveMerchantKey(txn)
}
