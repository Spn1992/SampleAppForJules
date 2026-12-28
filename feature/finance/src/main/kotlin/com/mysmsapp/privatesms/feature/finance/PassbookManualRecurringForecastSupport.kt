package com.mysmsapp.privatesms.feature.finance

import java.time.LocalDate

internal object PassbookManualRecurringForecastSupport {
    fun appendManualRecurringDebitBills(
        input: PassbookForwardCashflowInput,
        today: LocalDate,
        windowEnd: LocalDate,
        target: MutableList<PassbookForecastBillItem>,
    ) {
        if (!isManualCashAccountInScope(input)) return
        input.manualRecurringTemplates
            .asSequence()
            .filter { it.isActive && it.isDebit && it.amountPaise > 0L && it.merchantName.isNotBlank() }
            .forEach { template ->
                val rangeStart = if (template.startDate.isBefore(today)) template.startDate else today
                val dates =
                    PassbookManualRecurringScheduleEngine.projectUpcomingDatesInRange(
                        template = template,
                        processedKeys = input.processedOccurrenceKeys,
                        rangeStart = rangeStart,
                        rangeEnd = windowEnd,
                    )
                dates.forEach { dueDate ->
                    target.add(
                        PassbookForecastBillItem(
                            id = "manual_recurring:${template.id}:$dueDate",
                            source = PassbookCalendarBillSource.MANUAL_RECURRING,
                            dueDate = dueDate,
                            title = template.merchantName.trim(),
                            amountPaise = template.amountPaise,
                            accountId = MANUAL_CASH_ACCOUNT_ID,
                            accountLast4 = MANUAL_CASH_LAST4,
                            isOverdue = dueDate.isBefore(today),
                        ),
                    )
                }
            }
    }

    fun collectManualRecurringCredits(
        input: PassbookForwardCashflowInput,
        today: LocalDate,
        windowEnd: LocalDate,
    ): List<Pair<LocalDate, Long>> {
        if (!isManualCashAccountInScope(input)) return emptyList()
        val credits = ArrayList<Pair<LocalDate, Long>>()
        input.manualRecurringTemplates
            .asSequence()
            .filter { it.isActive && it.isCredit && it.amountPaise > 0L }
            .forEach { template ->
                val dates =
                    PassbookManualRecurringScheduleEngine.projectUpcomingDatesInRange(
                        template = template,
                        processedKeys = input.processedOccurrenceKeys,
                        rangeStart = today,
                        rangeEnd = windowEnd,
                    )
                dates.forEach { dueDate ->
                    credits.add(dueDate to template.amountPaise)
                }
            }
        return credits
    }

    fun computeManualMonthlyCreditEquivalentPaise(input: PassbookForwardCashflowInput): Long {
        if (!isManualCashAccountInScope(input)) return 0L
        return input.manualRecurringTemplates
            .asSequence()
            .filter { it.isActive && it.isCredit && it.amountPaise > 0L }
            .sumOf { it.cadence.monthlyEquivalentPaise(it.amountPaise) }
    }

    private fun isManualCashAccountInScope(input: PassbookForwardCashflowInput): Boolean {
        if (input.manualRecurringTemplates.isEmpty()) return false
        if (MANUAL_CASH_ACCOUNT_ID in input.hiddenAccountIds) return false
        return input.selectedAccountId == null || input.selectedAccountId == MANUAL_CASH_ACCOUNT_ID
    }
}
