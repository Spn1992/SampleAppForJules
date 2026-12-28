package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.MaskedAmountDisplay
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.TransactionDirection
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

enum class PassbookActivityViewMode {
    LIST,
    CALENDAR,
}

enum class PassbookCalendarBillSource {
    UPCOMING_MANDATE,
    RECURRING_COMMITMENT,
    MANUAL_RECURRING,
    CARD_BILL_DUE,
}

data class PassbookCalendarBillItem(
    val id: String,
    val source: PassbookCalendarBillSource,
    val dueDate: LocalDate,
    val title: String,
    val amountPaise: Long?,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    val accountLast4: String,
    val transactionId: String? = null,
    val reminderId: String? = null,
    val recurringItem: PassbookRecurringBillItem? = null,
    val manualTemplateId: String? = null,
    val direction: TransactionDirection = TransactionDirection.DEBIT,
)

data class PassbookCalendarDayAggregate(
    val date: LocalDate,
    val isInActivePeriod: Boolean,
    val isToday: Boolean,
    val isSelected: Boolean,
    val netSpendPaise: Long = 0L,
    val displaySpendCurrencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    val displaySpendMinorUnits: Long = 0L,
    val incomePaise: Long = 0L,
    val hasCredit: Boolean = false,
    val transactionCount: Int = 0,
    val bills: List<PassbookCalendarBillItem> = emptyList(),
) {
    val hasSpend: Boolean
        get() = displaySpendMinorUnits > 0L

    val hasBills: Boolean
        get() = bills.isNotEmpty()
}

data class PassbookActivityCalendarMonth(
    val displayedYearMonth: YearMonth,
    val navigableYearMonths: List<YearMonth>,
    val activePeriodDateRange: Pair<LocalDate, LocalDate>?,
    val isMultiMonthScope: Boolean,
    val leadingEmptyCellCount: Int,
    val days: List<PassbookCalendarDayAggregate>,
    val selectedDate: LocalDate?,
    val selectedDateBills: List<PassbookCalendarBillItem>,
) {
    val canNavigatePreviousMonth: Boolean
        get() = navigableYearMonths.indexOf(displayedYearMonth) > 0

    val canNavigateNextMonth: Boolean
        get() {
            val idx = navigableYearMonths.indexOf(displayedYearMonth)
            return idx in 0 until navigableYearMonths.lastIndex
        }
}

internal data class PassbookCalendarDayBucket(
    val inrNetSpendPaise: Long = 0L,
    val foreignSpendByCode: Map<String, Long> = emptyMap(),
    val incomePaise: Long = 0L,
    val hasCredit: Boolean = false,
    val transactionCount: Int = 0,
)

internal data class PassbookCalendarBaseIndex(
    val bucketsByDate: Map<LocalDate, PassbookCalendarDayBucket>,
    val billsByDate: Map<LocalDate, List<PassbookCalendarBillItem>>,
)

private data class MutableDayBucket(
    var inrNetSpendPaise: Long = 0L,
    val foreignSpendByCode: LinkedHashMap<String, Long> = LinkedHashMap(),
    var incomePaise: Long = 0L,
    var hasCredit: Boolean = false,
    var transactionCount: Int = 0,
) {
    fun toImmutable(): PassbookCalendarDayBucket =
        PassbookCalendarDayBucket(
            inrNetSpendPaise = inrNetSpendPaise,
            foreignSpendByCode =
                if (foreignSpendByCode.isEmpty()) {
                    emptyMap()
                } else {
                    LinkedHashMap(foreignSpendByCode)
                },
            incomePaise = incomePaise,
            hasCredit = hasCredit,
            transactionCount = transactionCount,
        )
}

@Suppress("TooManyFunctions")
object PassbookActivityCalendarCalculator {
    private val INDIA_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")
    private const val DAYS_PER_WEEK = 7
    private const val THOUSAND_UNITS = 1_000L
    private const val LAKH_UNITS = 100_000L
    private const val MILLION_UNITS = 1_000_000L

    fun localDateOf(
        epochMillis: Long,
        zoneId: ZoneId = INDIA_ZONE,
    ): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()

    fun resolveActivePeriodDateRange(
        periodScope: PassbookPeriodScope,
        selectedYearMonth: YearMonth?,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
    ): Pair<LocalDate, LocalDate>? {
        val normalizedStartDay = SmsDateFormatter.normalizeFinancialMonthStartDay(financialMonthStartDay)
        return when (periodScope) {
            PassbookPeriodScope.Month ->
                selectedYearMonth?.let { SmsDateFormatter.financialCycleDateRange(it, normalizedStartDay) }
            is PassbookPeriodScope.Quarter -> {
                val startMonth = (periodScope.quarter - 1) * 3 + 1
                val start = LocalDate.of(periodScope.year, startMonth, 1)
                start to start.plusMonths(3).minusDays(1)
            }
            is PassbookPeriodScope.Year ->
                LocalDate.of(periodScope.year, 1, 1) to LocalDate.of(periodScope.year, 12, 31)
            is PassbookPeriodScope.CustomRange ->
                periodScope.startDate to periodScope.endDate
        }
    }

    fun resolveNavigableYearMonths(
        periodScope: PassbookPeriodScope,
        selectedYearMonth: YearMonth?,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        referenceTimeMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = INDIA_ZONE,
    ): List<YearMonth> {
        val dateRange =
            resolveActivePeriodDateRange(
                periodScope = periodScope,
                selectedYearMonth = selectedYearMonth,
                financialMonthStartDay = financialMonthStartDay,
            )
        if (dateRange != null) {
            return enumerateYearMonths(YearMonth.from(dateRange.first), YearMonth.from(dateRange.second))
        }
        val fallback = selectedYearMonth ?: YearMonth.from(localDateOf(referenceTimeMillis, zoneId))
        return listOf(fallback)
    }

    private fun enumerateYearMonths(
        start: YearMonth,
        end: YearMonth,
    ): List<YearMonth> {
        if (start.isAfter(end)) return listOf(start)
        val result = ArrayList<YearMonth>()
        var cursor = start
        while (!cursor.isAfter(end)) {
            result.add(cursor)
            cursor = cursor.plusMonths(1)
        }
        return result
    }

    @Suppress("LongParameterList")
    fun mergeUpcomingBills(
        openUpcomingMandates: List<FinancialTransaction>,
        recurringBills: List<PassbookRecurringBillItem>,
        cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        selectedAccount: FinancialAccountRef? = null,
        zoneId: ZoneId = INDIA_ZONE,
        manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
        processedOccurrenceKeys: Set<String> = emptySet(),
        referenceTimeMillis: Long = System.currentTimeMillis(),
    ): Map<LocalDate, List<PassbookCalendarBillItem>> {
        val grouped = LinkedHashMap<LocalDate, MutableList<PassbookCalendarBillItem>>()
        val mandateKeysByDate =
            appendOpenMandateBills(
                openUpcomingMandates = openUpcomingMandates,
                selectedAccount = selectedAccount,
                zoneId = zoneId,
                grouped = grouped,
            )
        appendRecurringBills(
            recurringBills = recurringBills,
            mandateKeysByDate = mandateKeysByDate,
            selectedAccount = selectedAccount,
            zoneId = zoneId,
            grouped = grouped,
        )
        appendManualRecurringBills(
            manualRecurringTemplates = manualRecurringTemplates,
            processedOccurrenceKeys = processedOccurrenceKeys,
            selectedAccount = selectedAccount,
            referenceTimeMillis = referenceTimeMillis,
            zoneId = zoneId,
            grouped = grouped,
        )
        appendCardDueBills(
            cardBillDueByAccountId = cardBillDueByAccountId,
            selectedAccount = selectedAccount,
            zoneId = zoneId,
            grouped = grouped,
        )
        val comparator =
            compareBy<PassbookCalendarBillItem> { it.source.ordinal }
                .thenByDescending { it.amountPaise ?: 0L }
                .thenBy { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.id }

        return grouped.mapValues { (_, items) -> items.sortedWith(comparator) }
    }

    private fun appendOpenMandateBills(
        openUpcomingMandates: List<FinancialTransaction>,
        selectedAccount: FinancialAccountRef?,
        zoneId: ZoneId,
        grouped: MutableMap<LocalDate, MutableList<PassbookCalendarBillItem>>,
    ): Map<LocalDate, List<String>> {
        val mandateKeysByDate = HashMap<LocalDate, MutableList<String>>()
        openUpcomingMandates
            .asSequence()
            .filter { it.mandateStatus == MandateLifecycleStatus.OPEN }
            .filter { selectedAccount == null || it.accountId == selectedAccount.accountId }
            .forEach { mandate ->
                val dueEpoch = mandate.scheduledDebitEpochMillis ?: mandate.occurredAtEpochMillis
                val dueDate = localDateOf(dueEpoch, zoneId)
                val normalizedKey = normalizeMerchantRuleKey(mandate.merchantNormalized)
                mandateKeysByDate.getOrPut(dueDate) { mutableListOf() }.add(normalizedKey)
                grouped.getOrPut(dueDate) { mutableListOf() }.add(
                    PassbookCalendarBillItem(
                        id = "mandate:${mandate.id}",
                        source = PassbookCalendarBillSource.UPCOMING_MANDATE,
                        dueDate = dueDate,
                        title = mandate.merchantDisplayName,
                        amountPaise = mandate.amountPaise.takeIf { it > 0L },
                        currencyCode = mandate.currencyCode,
                        accountLast4 = mandate.last4,
                        transactionId = mandate.id,
                    ),
                )
            }
        return mandateKeysByDate
    }

    private fun appendRecurringBills(
        recurringBills: List<PassbookRecurringBillItem>,
        mandateKeysByDate: Map<LocalDate, List<String>>,
        selectedAccount: FinancialAccountRef?,
        zoneId: ZoneId,
        grouped: MutableMap<LocalDate, MutableList<PassbookCalendarBillItem>>,
    ) {
        recurringBills
            .asSequence()
            .filter { it.manualTemplateId == null }
            .filter { it.isActiveCommitment && it.projectedNextDebitEpochMillis != null }
            .filter { item ->
                selectedAccount == null ||
                    if (item.accountId.isNotBlank()) {
                        item.accountId == selectedAccount.accountId
                    } else {
                        item.accountLast4.isNotBlank() && item.accountLast4 == selectedAccount.last4
                    }
            }.forEach { item ->
                val dueDate = localDateOf(item.projectedNextDebitEpochMillis!!, zoneId)
                val existingMandates = mandateKeysByDate[dueDate].orEmpty()
                val isDuplicateOfMandate =
                    existingMandates.any { mandateKey ->
                        mandateKey == item.merchantKey ||
                            MerchantNormalizer.areNormalizedEquivalent(mandateKey, item.merchantKey)
                    }
                if (isDuplicateOfMandate) return@forEach
                grouped.getOrPut(dueDate) { mutableListOf() }.add(
                    PassbookCalendarBillItem(
                        id = "recurring:${item.merchantKey}:$dueDate",
                        source = PassbookCalendarBillSource.RECURRING_COMMITMENT,
                        dueDate = dueDate,
                        title = item.merchantDisplayName,
                        amountPaise = item.amountPaise.takeIf { it > 0L },
                        currencyCode = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
                        accountLast4 = item.accountLast4,
                        recurringItem = item,
                    ),
                )
            }
    }

    @Suppress("LongParameterList")
    private fun appendManualRecurringBills(
        manualRecurringTemplates: List<ManualRecurringTemplate>,
        processedOccurrenceKeys: Set<String>,
        selectedAccount: FinancialAccountRef?,
        referenceTimeMillis: Long,
        zoneId: ZoneId,
        grouped: MutableMap<LocalDate, MutableList<PassbookCalendarBillItem>>,
    ) {
        if (manualRecurringTemplates.isEmpty()) return
        if (selectedAccount != null && selectedAccount.accountId != MANUAL_CASH_ACCOUNT_ID) return
        val today = localDateOf(referenceTimeMillis, zoneId)
        val horizonEnd = today.plusMonths(12)
        manualRecurringTemplates
            .asSequence()
            .filter { it.isActive && it.amountPaise > 0L && it.merchantName.isNotBlank() }
            .forEach { template ->
                val rangeStart = if (template.startDate.isBefore(today)) template.startDate else today
                val projectedDates =
                    PassbookManualRecurringScheduleEngine.projectUpcomingDatesInRange(
                        template = template,
                        processedKeys = processedOccurrenceKeys,
                        rangeStart = rangeStart,
                        rangeEnd = horizonEnd,
                    )
                projectedDates.forEach { dueDate ->
                    grouped.getOrPut(dueDate) { mutableListOf() }.add(
                        PassbookCalendarBillItem(
                            id = "manual_recurring:${template.id}:$dueDate",
                            source = PassbookCalendarBillSource.MANUAL_RECURRING,
                            dueDate = dueDate,
                            title = template.merchantName.trim(),
                            amountPaise = template.amountPaise,
                            currencyCode = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
                            accountLast4 = MANUAL_CASH_LAST4,
                            manualTemplateId = template.id,
                            direction = template.direction,
                        ),
                    )
                }
            }
    }

    private fun appendCardDueBills(
        cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        selectedAccount: FinancialAccountRef?,
        zoneId: ZoneId,
        grouped: MutableMap<LocalDate, MutableList<PassbookCalendarBillItem>>,
    ) {
        cardBillDueByAccountId.values
            .asSequence()
            .filter { it.dueEpochMillis > 0L }
            .filter { selectedAccount == null || it.accountId == selectedAccount.accountId }
            .forEach { cardDue ->
                val remainingDue = cardDue.remainingDuePaise
                if (remainingDue != null && remainingDue <= 0L) return@forEach
                val dueDate = localDateOf(cardDue.dueEpochMillis, zoneId)
                grouped.getOrPut(dueDate) { mutableListOf() }.add(
                    PassbookCalendarBillItem(
                        id = "card_bill:${cardDue.accountId}:${cardDue.reminderId}",
                        source = PassbookCalendarBillSource.CARD_BILL_DUE,
                        dueDate = dueDate,
                        title = cardDue.providerName,
                        amountPaise = remainingDue,
                        currencyCode = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
                        accountLast4 = cardDue.maskedLast4,
                        reminderId = cardDue.reminderId,
                    ),
                )
            }
    }

    @Suppress("LongParameterList")
    internal fun buildCalendarBaseIndex(
        settledTransactions: List<FinancialTransaction>,
        openUpcomingMandates: List<FinancialTransaction>,
        recurringBills: List<PassbookRecurringBillItem>,
        cardBillDueByAccountId: Map<String, CardBillDueSummary>,
        selectedAccount: FinancialAccountRef? = null,
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        excludedIncomeSmsIds: Set<String> = emptySet(),
        linkedRefundCreditIds: Set<String> = emptySet(),
        selectedCategoryKey: PassbookCategoryKey? = null,
        customCategoriesById: Map<String, PassbookCustomCategory> = emptyMap(),
        zoneId: ZoneId = INDIA_ZONE,
        manualRecurringTemplates: List<ManualRecurringTemplate> = emptyList(),
        processedOccurrenceKeys: Set<String> = emptySet(),
        referenceTimeMillis: Long = System.currentTimeMillis(),
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    ): PassbookCalendarBaseIndex {
        val bucketsByDate =
            aggregateTransactionsByDate(
                transactions = settledTransactions,
                context =
                    SpendAggregationContext(
                        annotations = annotations,
                        refundTotalsByDebitId = refundTotalsByDebitId,
                        excludedIncomeSmsIds = excludedIncomeSmsIds,
                        linkedRefundCreditIds = linkedRefundCreditIds,
                        selectedCategoryKey = selectedCategoryKey,
                        customCategoriesById = customCategoriesById,
                        offlineFxRates = offlineFxRates,
                    ),
                zoneId = zoneId,
            )
        val billsByDate =
            mergeUpcomingBills(
                openUpcomingMandates = openUpcomingMandates,
                recurringBills = recurringBills,
                cardBillDueByAccountId = cardBillDueByAccountId,
                selectedAccount = selectedAccount,
                zoneId = zoneId,
                manualRecurringTemplates = manualRecurringTemplates,
                processedOccurrenceKeys = processedOccurrenceKeys,
                referenceTimeMillis = referenceTimeMillis,
            )
        return PassbookCalendarBaseIndex(
            bucketsByDate = bucketsByDate,
            billsByDate = billsByDate,
        )
    }

    @Suppress("LongParameterList", "LongMethod")
    internal fun projectCalendarMonth(
        baseIndex: PassbookCalendarBaseIndex,
        periodScope: PassbookPeriodScope,
        selectedYearMonth: YearMonth?,
        requestedDisplayedYearMonth: YearMonth? = null,
        selectedDate: LocalDate? = null,
        selectedCurrencyCode: String? = null,
        selectedTrendYearMonth: YearMonth? = null,
        financialMonthStartDay: Int = SmsDateFormatter.DEFAULT_FINANCIAL_MONTH_START_DAY,
        referenceTimeMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = INDIA_ZONE,
    ): PassbookActivityCalendarMonth {
        val navigableMonths =
            if (selectedTrendYearMonth != null) {
                listOf(selectedTrendYearMonth)
            } else {
                resolveNavigableYearMonths(
                    periodScope = periodScope,
                    selectedYearMonth = selectedYearMonth,
                    financialMonthStartDay = financialMonthStartDay,
                    referenceTimeMillis = referenceTimeMillis,
                    zoneId = zoneId,
                )
            }
        val displayedYearMonth =
            resolveDisplayedYearMonth(
                requestedDisplayedYearMonth = requestedDisplayedYearMonth,
                selectedDate = selectedDate,
                navigableMonths = navigableMonths,
                referenceTimeMillis = referenceTimeMillis,
                zoneId = zoneId,
            )
        val activeDateRange =
            if (selectedTrendYearMonth != null) {
                selectedTrendYearMonth.atDay(1) to selectedTrendYearMonth.atEndOfMonth()
            } else {
                resolveActivePeriodDateRange(
                    periodScope = periodScope,
                    selectedYearMonth = selectedYearMonth,
                    financialMonthStartDay = financialMonthStartDay,
                )
            }
        val today = localDateOf(referenceTimeMillis, zoneId)
        val normalizedCurrencyFilter = selectedCurrencyCode?.let(InrCurrencyFormatter::normalizeCurrencyCode)
        val daysInMonth = displayedYearMonth.lengthOfMonth()
        val days =
            (1..daysInMonth).map { dayOfMonth ->
                val date = displayedYearMonth.atDay(dayOfMonth)
                val bucket = baseIndex.bucketsByDate[date]
                val (displayCurrency, displaySpendMinor) =
                    resolveDisplaySpend(bucket, normalizedCurrencyFilter)
                val inPeriod = activeDateRange == null || date in activeDateRange.first..activeDateRange.second
                PassbookCalendarDayAggregate(
                    date = date,
                    isInActivePeriod = inPeriod,
                    isToday = date == today,
                    isSelected = date == selectedDate,
                    netSpendPaise = bucket?.inrNetSpendPaise ?: 0L,
                    displaySpendCurrencyCode = displayCurrency,
                    displaySpendMinorUnits = displaySpendMinor,
                    incomePaise = bucket?.incomePaise ?: 0L,
                    hasCredit = bucket?.hasCredit == true,
                    transactionCount = bucket?.transactionCount ?: 0,
                    bills = baseIndex.billsByDate[date].orEmpty(),
                )
            }
        val firstDayOfMonth = displayedYearMonth.atDay(1)
        val leadingEmptyCellCount = firstDayOfMonth.dayOfWeek.value % DAYS_PER_WEEK
        return PassbookActivityCalendarMonth(
            displayedYearMonth = displayedYearMonth,
            navigableYearMonths = navigableMonths,
            activePeriodDateRange = activeDateRange,
            isMultiMonthScope = periodScope !is PassbookPeriodScope.Month,
            leadingEmptyCellCount = leadingEmptyCellCount,
            days = days,
            selectedDate = selectedDate,
            selectedDateBills = selectedDate?.let { baseIndex.billsByDate[it].orEmpty() }.orEmpty(),
        )
    }

    private fun resolveDisplayedYearMonth(
        requestedDisplayedYearMonth: YearMonth?,
        selectedDate: LocalDate?,
        navigableMonths: List<YearMonth>,
        referenceTimeMillis: Long,
        zoneId: ZoneId,
    ): YearMonth {
        if (requestedDisplayedYearMonth != null && requestedDisplayedYearMonth in navigableMonths) {
            return requestedDisplayedYearMonth
        }
        val selectedDateMonth = selectedDate?.let(YearMonth::from)
        if (selectedDateMonth != null && selectedDateMonth in navigableMonths) {
            return selectedDateMonth
        }
        val todayMonth = YearMonth.from(localDateOf(referenceTimeMillis, zoneId))
        if (todayMonth in navigableMonths) {
            return todayMonth
        }
        return navigableMonths.last()
    }

    private data class SpendAggregationContext(
        val annotations: Map<String, TransactionAnnotation>,
        val refundTotalsByDebitId: Map<String, Long>,
        val excludedIncomeSmsIds: Set<String>,
        val linkedRefundCreditIds: Set<String>,
        val selectedCategoryKey: PassbookCategoryKey? = null,
        val customCategoriesById: Map<String, PassbookCustomCategory> = emptyMap(),
        val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    )

    private fun resolveTransactionCalendarSpend(
        txn: FinancialTransaction,
        context: SpendAggregationContext,
    ): Long {
        val annotation = context.annotations[txn.id]
        val linkedRefundPaise = context.refundTotalsByDebitId[txn.id] ?: 0L
        val selectedCategoryKey = context.selectedCategoryKey
        val hasPositiveSplits =
            selectedCategoryKey != null &&
                annotation?.categorySplits?.any { it.amountPaise > 0L } == true
        if (!hasPositiveSplits) {
            return effectiveSpendPaise(
                transaction = txn,
                annotation = annotation,
                linkedRefundPaise = linkedRefundPaise,
            )
        }
        return resolveCategoryAllocationsPaise(
            transaction = txn,
            annotation = annotation,
            fallbackCategory = PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER),
            customCategoriesById = context.customCategoriesById,
            linkedRefundPaise = linkedRefundPaise,
        ).sumOf { allocation ->
            if (allocation.categoryKey == selectedCategoryKey) allocation.amountPaise else 0L
        }
    }

    private fun resolveTransactionCalendarSpendInr(
        txn: FinancialTransaction,
        context: SpendAggregationContext,
    ): Long {
        val annotation = context.annotations[txn.id]
        val linkedRefundPaise = context.refundTotalsByDebitId[txn.id] ?: 0L
        val selectedCategoryKey = context.selectedCategoryKey
        val hasPositiveSplits =
            selectedCategoryKey != null &&
                annotation?.categorySplits?.any { it.amountPaise > 0L } == true
        if (!hasPositiveSplits) {
            return effectiveSpendInrPaise(
                transaction = txn,
                annotation = annotation,
                linkedRefundPaise = linkedRefundPaise,
                offlineFxRates = context.offlineFxRates,
            )
        }
        return resolveCategoryAllocationsInrPaise(
            transaction = txn,
            annotation = annotation,
            fallbackCategory = PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER),
            customCategoriesById = context.customCategoriesById,
            linkedRefundPaise = linkedRefundPaise,
            offlineFxRates = context.offlineFxRates,
        ).sumOf { allocation ->
            if (allocation.categoryKey == selectedCategoryKey) allocation.amountPaise else 0L
        }
    }

    private fun aggregateTransactionsByDate(
        transactions: List<FinancialTransaction>,
        context: SpendAggregationContext,
        zoneId: ZoneId,
    ): Map<LocalDate, PassbookCalendarDayBucket> {
        val buckets = HashMap<LocalDate, MutableDayBucket>()
        transactions.forEach { txn ->
            val date = localDateOf(txn.occurredAtEpochMillis, zoneId)
            val bucket = buckets.getOrPut(date) { MutableDayBucket() }
            bucket.transactionCount += 1
            if (countsTowardPassbookIncome(txn, context.excludedIncomeSmsIds, context.linkedRefundCreditIds)) {
                bucket.hasCredit = true
                val resolvedIncome =
                    PassbookOfflineFxResolver.resolveInrPaise(
                        transaction = txn,
                        annotation = context.annotations[txn.id],
                        offlineFxRates = context.offlineFxRates,
                    )
                if (resolvedIncome != null && resolvedIncome > 0L) {
                    bucket.incomePaise += resolvedIncome
                }
            }
            val effectiveSpend = resolveTransactionCalendarSpend(txn, context)
            if (effectiveSpend > 0L) {
                recordSpendIntoBucket(txn, effectiveSpend, context, bucket)
            }
        }
        return buckets.mapValues { (_, bucket) -> bucket.toImmutable() }
    }

    private fun recordSpendIntoBucket(
        txn: FinancialTransaction,
        effectiveSpend: Long,
        context: SpendAggregationContext,
        bucket: MutableDayBucket,
    ) {
        if (txn.isInr) {
            bucket.inrNetSpendPaise += effectiveSpend
            return
        }
        val code = InrCurrencyFormatter.normalizeCurrencyCode(txn.currencyCode)
        bucket.foreignSpendByCode[code] = (bucket.foreignSpendByCode[code] ?: 0L) + effectiveSpend
        val inrSpend = resolveTransactionCalendarSpendInr(txn, context)
        if (inrSpend > 0L) {
            bucket.inrNetSpendPaise += inrSpend
        }
    }

    private fun resolveDisplaySpend(
        bucket: PassbookCalendarDayBucket?,
        normalizedCurrencyFilter: String?,
    ): Pair<String, Long> {
        if (bucket == null) return InrCurrencyFormatter.DEFAULT_CURRENCY_CODE to 0L
        if (normalizedCurrencyFilter != null) {
            val minor =
                if (normalizedCurrencyFilter == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) {
                    bucket.inrNetSpendPaise
                } else {
                    bucket.foreignSpendByCode[normalizedCurrencyFilter] ?: 0L
                }
            return normalizedCurrencyFilter to minor
        }
        if (bucket.inrNetSpendPaise > 0L) {
            return InrCurrencyFormatter.DEFAULT_CURRENCY_CODE to bucket.inrNetSpendPaise
        }
        val firstForeign = bucket.foreignSpendByCode.entries.firstOrNull { it.value > 0L }
        return if (firstForeign != null) {
            firstForeign.key to firstForeign.value
        } else {
            InrCurrencyFormatter.DEFAULT_CURRENCY_CODE to 0L
        }
    }

    /**
     * Formats a compact daily spend amount for a 7-column calendar cell while always providing
     * a full privacy-safe [MaskedAmountDisplay] for both visual rendering and TalkBack speech.
     */
    fun formatCompactSpendDisplay(
        amountMinorUnits: Long,
        hideBalances: Boolean,
        hiddenAmountLabel: String,
        currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    ): MaskedAmountDisplay {
        val code = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
        val symbol = InrCurrencyFormatter.currencySymbolOrPrefix(code)
        if (hideBalances) {
            return MaskedAmountDisplay(
                visualText = "${symbol.trim()}••",
                spokenText = hiddenAmountLabel,
            )
        }
        val spokenFull =
            InrCurrencyFormatter.formatAmount(
                amountMinorUnits = amountMinorUnits,
                currencyCode = code,
            )
        val absMinor = abs(amountMinorUnits)
        val wholeUnits =
            if (InrCurrencyFormatter.isZeroDecimalCurrency(code)) {
                absMinor
            } else {
                (absMinor / 100.0).roundToLong()
            }
        val compactPrefix = if (code == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) symbol else symbol.trim()
        val compactNumber =
            when {
                code == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE && wholeUnits >= LAKH_UNITS ->
                    formatCompactUnit(wholeUnits, LAKH_UNITS, "L")
                code != InrCurrencyFormatter.DEFAULT_CURRENCY_CODE && wholeUnits >= MILLION_UNITS ->
                    formatCompactUnit(wholeUnits, MILLION_UNITS, "M")
                wholeUnits >= THOUSAND_UNITS ->
                    formatCompactUnit(wholeUnits, THOUSAND_UNITS, "k")
                else -> wholeUnits.toString()
            }
        return MaskedAmountDisplay(
            visualText = "$compactPrefix$compactNumber",
            spokenText = spokenFull,
        )
    }

    private fun formatCompactUnit(
        wholeUnits: Long,
        divisor: Long,
        suffix: String,
    ): String {
        val tenths = ((wholeUnits * 10L) + (divisor / 2L)) / divisor
        val wholePart = tenths / 10L
        val decimalPart = tenths % 10L
        return if (decimalPart == 0L || wholePart >= 10L) {
            "$wholePart$suffix"
        } else {
            "$wholePart.$decimalPart$suffix"
        }
    }
}
