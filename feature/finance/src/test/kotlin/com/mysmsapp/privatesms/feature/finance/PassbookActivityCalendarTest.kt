package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.IndianFinancialSmsExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class PassbookActivityCalendarTest {
    private val indiaZone = ZoneId.of("Asia/Kolkata")

    private fun istNoon(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(12, 0)
            .atZone(indiaZone)
            .toInstant()
            .toEpochMilli()

    private fun sampleDebit(
        id: String,
        merchant: String,
        amountPaise: Long,
        dateMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "acc_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = dateMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            currencyCode = "INR",
        )

    private fun sampleCredit(
        id: String,
        merchant: String,
        amountPaise: Long,
        dateMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = "acc_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = dateMillis,
            paymentRail = PaymentRail.NEFT,
            direction = TransactionDirection.CREDIT,
        )

    @Test
    fun dailySpendAggregationAppliesEffectiveSpendRulesAndCreditIndicators() {
        val march10 = istNoon(2026, 3, 10)
        val march12 = istNoon(2026, 3, 12)
        val txns =
            listOf(
                sampleDebit(id = "t1", merchant = "Swiggy", amountPaise = 100_000L, dateMillis = march10),
                sampleDebit(id = "t2", merchant = "Uber", amountPaise = 40_000L, dateMillis = march10),
                sampleDebit(id = "t3", merchant = "Excluded", amountPaise = 99_000L, dateMillis = march10),
                sampleCredit(id = "t4", merchant = "Salary", amountPaise = 5_000_000L, dateMillis = march12),
            )
        val annotations =
            mapOf(
                "t2" to TransactionAnnotation(transactionId = "t2", personalSharePaise = 15_000L),
                "t3" to TransactionAnnotation(transactionId = "t3", excludedFromSpend = true),
            )
        val refunds = mapOf("t1" to 25_000L)

        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = txns,
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                annotations = annotations,
                refundTotalsByDebitId = refunds,
                zoneId = indiaZone,
            )
        val month =
            PassbookActivityCalendarCalculator.projectCalendarMonth(
                baseIndex = baseIndex,
                periodScope = PassbookPeriodScope.Month,
                selectedYearMonth = YearMonth.of(2026, 3),
                referenceTimeMillis = march12,
                zoneId = indiaZone,
            )

        val day10 = month.days.first { it.date == LocalDate.of(2026, 3, 10) }
        val day12 = month.days.first { it.date == LocalDate.of(2026, 3, 12) }
        // t1: 1000 - 250 refund = 750; t2: personal share 150; t3: excluded = 0 -> 900.00 (90_000 paise)
        assertEquals(90_000L, day10.netSpendPaise)
        assertEquals(90_000L, day10.displaySpendMinorUnits)
        assertFalse(day10.hasCredit)
        assertEquals(3, day10.transactionCount)

        assertEquals(0L, day12.netSpendPaise)
        assertTrue(day12.hasCredit)
        assertEquals(5_000_000L, day12.incomePaise)
        assertTrue(day12.isToday)
    }

    @Suppress("LongParameterList")
    private fun projectMarchDay(
        day: Int,
        transactions: List<FinancialTransaction>,
        annotations: Map<String, TransactionAnnotation>,
        refunds: Map<String, Long> = emptyMap(),
        selectedCategoryKey: PassbookCategoryKey? = null,
        customCategoriesById: Map<String, PassbookCustomCategory> = emptyMap(),
    ): Pair<PassbookCalendarBaseIndex, PassbookCalendarDayAggregate> {
        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = transactions,
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                annotations = annotations,
                refundTotalsByDebitId = refunds,
                selectedCategoryKey = selectedCategoryKey,
                customCategoriesById = customCategoriesById,
                zoneId = indiaZone,
            )
        val dayAgg =
            PassbookActivityCalendarCalculator
                .projectCalendarMonth(
                    baseIndex = baseIndex,
                    periodScope = PassbookPeriodScope.Month,
                    selectedYearMonth = YearMonth.of(2026, 3),
                    referenceTimeMillis = istNoon(2026, 3, day),
                    zoneId = indiaZone,
                ).days
                .first { it.date == LocalDate.of(2026, 3, day) }
        return baseIndex to dayAgg
    }

    @Test
    fun splitTransactionsUnderCategoryFilterAttributeOnlyMatchedSplitLeg() {
        val march10 = istNoon(2026, 3, 10)
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val shoppingKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        val txns =
            listOf(
                sampleDebit(id = "t_split", merchant = "SuperMart", amountPaise = 100_000L, dateMillis = march10),
                sampleDebit(id = "t_food", merchant = "Swiggy", amountPaise = 25_000L, dateMillis = march10),
            )
        val annotations =
            mapOf(
                "t_split" to
                    TransactionAnnotation(
                        transactionId = "t_split",
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(categoryKey = foodKey, amountPaise = 30_000L),
                                TransactionCategorySplit(categoryKey = shoppingKey, amountPaise = 70_000L),
                            ),
                    ),
            )

        val (_, unfilteredDay) = projectMarchDay(day = 10, transactions = txns, annotations = annotations)
        assertEquals(125_000L, unfilteredDay.netSpendPaise)
        assertEquals(125_000L, unfilteredDay.displaySpendMinorUnits)
        assertEquals(2, unfilteredDay.transactionCount)

        val (_, foodDay) =
            projectMarchDay(day = 10, transactions = txns, annotations = annotations, selectedCategoryKey = foodKey)
        assertEquals(55_000L, foodDay.netSpendPaise)
        assertEquals(55_000L, foodDay.displaySpendMinorUnits)
        assertEquals(2, foodDay.transactionCount)
    }

    @Test
    fun splitTransactionsScaleProportionallyWithLinkedRefundsAndPersonalShare() {
        val march11 = istNoon(2026, 3, 11)
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val shoppingKey = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        // Base 100_000L -> personalSharePaise 60_000L -> linked refund 20_000L -> effective spend 40_000L.
        // Raw splits 25% FOOD / 75% SHOPPING scale to 10_000L FOOD and 30_000L SHOPPING.
        val txns =
            listOf(
                sampleDebit(id = "t_scaled", merchant = "MegaStore", amountPaise = 100_000L, dateMillis = march11),
                sampleDebit(id = "t_refunded", merchant = "FullRefund", amountPaise = 50_000L, dateMillis = march11),
                sampleDebit(id = "t_excluded", merchant = "ExcludedSplit", amountPaise = 80_000L, dateMillis = march11),
            )
        val annotations =
            mapOf(
                "t_scaled" to
                    TransactionAnnotation(
                        transactionId = "t_scaled",
                        personalSharePaise = 60_000L,
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(categoryKey = foodKey, amountPaise = 25_000L),
                                TransactionCategorySplit(categoryKey = shoppingKey, amountPaise = 75_000L),
                            ),
                    ),
                "t_refunded" to
                    TransactionAnnotation(
                        transactionId = "t_refunded",
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(categoryKey = foodKey, amountPaise = 25_000L),
                                TransactionCategorySplit(categoryKey = shoppingKey, amountPaise = 25_000L),
                            ),
                    ),
                "t_excluded" to
                    TransactionAnnotation(
                        transactionId = "t_excluded",
                        excludedFromSpend = true,
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(categoryKey = foodKey, amountPaise = 40_000L),
                                TransactionCategorySplit(categoryKey = shoppingKey, amountPaise = 40_000L),
                            ),
                    ),
            )
        val refunds = mapOf("t_scaled" to 20_000L, "t_refunded" to 50_000L)

        val (_, foodDay) =
            projectMarchDay(day = 11, transactions = txns, annotations = annotations, refunds = refunds, selectedCategoryKey = foodKey)
        assertEquals(10_000L, foodDay.netSpendPaise)

        val (_, shoppingDay) =
            projectMarchDay(day = 11, transactions = txns, annotations = annotations, refunds = refunds, selectedCategoryKey = shoppingKey)
        assertEquals(30_000L, shoppingDay.netSpendPaise)
    }

    @Test
    fun deletedCustomCategorySplitLegsRemapToOtherUnderCategoryFilter() {
        val march14 = istNoon(2026, 3, 14)
        val activeCustom = PassbookCustomCategory(id = "pets", label = "Pets")
        val deletedCustomKey = PassbookCategoryKey.custom("deleted_hobby")
        val otherKey = PassbookCategoryKey.of(PassbookExpenseCategory.OTHER)
        val txns = listOf(sampleDebit(id = "t_custom_split", merchant = "Marketplace", amountPaise = 90_000L, dateMillis = march14))
        val annotations =
            mapOf(
                "t_custom_split" to
                    TransactionAnnotation(
                        transactionId = "t_custom_split",
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(categoryKey = activeCustom.key, amountPaise = 40_000L),
                                TransactionCategorySplit(categoryKey = deletedCustomKey, amountPaise = 35_000L),
                                TransactionCategorySplit(categoryKey = otherKey, amountPaise = 15_000L),
                            ),
                    ),
            )
        val customCategoriesById = mapOf(activeCustom.id to activeCustom)

        val (_, otherDay) =
            projectMarchDay(
                day = 14,
                transactions = txns,
                annotations = annotations,
                selectedCategoryKey = otherKey,
                customCategoriesById = customCategoriesById,
            )
        assertEquals(50_000L, otherDay.netSpendPaise)

        val (_, activeCustomDay) =
            projectMarchDay(
                day = 14,
                transactions = txns,
                annotations = annotations,
                selectedCategoryKey = activeCustom.key,
                customCategoriesById = customCategoriesById,
            )
        assertEquals(40_000L, activeCustomDay.netSpendPaise)
    }

    @Test
    fun foreignCurrencySplitLegsAttributeOnlyMatchedCategoryUnderFilter() {
        val march16 = istNoon(2026, 3, 16)
        val travelKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)
        val foodKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val usdSplitTxn =
            sampleDebit(id = "t_usd", merchant = "Airport Lounge", amountPaise = 20_000L, dateMillis = march16)
                .copy(currencyCode = "USD")
        val annotations =
            mapOf(
                "t_usd" to
                    TransactionAnnotation(
                        transactionId = "t_usd",
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(categoryKey = travelKey, amountPaise = 12_500L),
                                TransactionCategorySplit(categoryKey = foodKey, amountPaise = 7_500L),
                            ),
                    ),
            )

        val (travelIndex, travelDay) =
            projectMarchDay(day = 16, transactions = listOf(usdSplitTxn), annotations = annotations, selectedCategoryKey = travelKey)

        assertEquals(0L, travelDay.netSpendPaise)
        assertEquals("USD", travelDay.displaySpendCurrencyCode)
        assertEquals(12_500L, travelDay.displaySpendMinorUnits)
        assertEquals(12_500L, travelIndex.bucketsByDate[LocalDate.of(2026, 3, 16)]?.foreignSpendByCode?.get("USD"))
    }

    @Test
    fun financialMonthStartDaySpansTwoNavigableCalendarMonthsWithPeriodBoundaries() {
        val cycleYearMonth = YearMonth.of(2026, 3)
        val navigable =
            PassbookActivityCalendarCalculator.resolveNavigableYearMonths(
                periodScope = PassbookPeriodScope.Month,
                selectedYearMonth = cycleYearMonth,
                financialMonthStartDay = 15,
                referenceTimeMillis = istNoon(2026, 3, 20),
                zoneId = indiaZone,
            )
        assertEquals(listOf(YearMonth.of(2026, 3), YearMonth.of(2026, 4)), navigable)

        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                zoneId = indiaZone,
            )
        val marchView =
            PassbookActivityCalendarCalculator.projectCalendarMonth(
                baseIndex = baseIndex,
                periodScope = PassbookPeriodScope.Month,
                selectedYearMonth = cycleYearMonth,
                requestedDisplayedYearMonth = YearMonth.of(2026, 3),
                financialMonthStartDay = 15,
                referenceTimeMillis = istNoon(2026, 3, 20),
                zoneId = indiaZone,
            )
        assertFalse(marchView.canNavigatePreviousMonth)
        assertTrue(marchView.canNavigateNextMonth)
        assertFalse(marchView.days.first { it.date == LocalDate.of(2026, 3, 14) }.isInActivePeriod)
        assertTrue(marchView.days.first { it.date == LocalDate.of(2026, 3, 15) }.isInActivePeriod)

        val aprilView =
            PassbookActivityCalendarCalculator.projectCalendarMonth(
                baseIndex = baseIndex,
                periodScope = PassbookPeriodScope.Month,
                selectedYearMonth = cycleYearMonth,
                requestedDisplayedYearMonth = YearMonth.of(2026, 4),
                financialMonthStartDay = 15,
                referenceTimeMillis = istNoon(2026, 3, 20),
                zoneId = indiaZone,
            )
        assertTrue(aprilView.canNavigatePreviousMonth)
        assertFalse(aprilView.canNavigateNextMonth)
        assertTrue(aprilView.days.first { it.date == LocalDate.of(2026, 4, 14) }.isInActivePeriod)
        assertFalse(aprilView.days.first { it.date == LocalDate.of(2026, 4, 15) }.isInActivePeriod)
    }

    private fun sampleOpenMandate(dueDateMillis: Long): FinancialTransaction =
        FinancialTransaction(
            id = "mandate_netflix",
            sourceSmsId = "sms_m1",
            accountId = "acc_hdfc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            merchantRaw = "NETFLIX ENTERTAINMENT",
            merchantNormalized = "netflix",
            merchantDisplayName = "Netflix",
            amountPaise = 64_900L,
            scheduledDebitEpochMillis = dueDateMillis,
            occurredAtEpochMillis = istNoon(2026, 3, 19),
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.DEBIT,
        )

    private fun sampleRecurringBill(
        merchantKey: String,
        displayName: String,
        amountPaise: Long,
        dueDateMillis: Long,
        lifecycleState: PassbookCommitmentLifecycleState = PassbookCommitmentLifecycleState.ACTIVE,
    ): PassbookRecurringBillItem =
        PassbookRecurringBillItem(
            merchantKey = merchantKey,
            merchantDisplayName = displayName,
            amountPaise = amountPaise,
            category = PassbookExpenseCategory.SUBSCRIPTIONS,
            status = PassbookRecurringBillStatus.UPCOMING,
            dateEpochMillis = istNoon(2026, 2, 20),
            accountLast4 = "1234",
            lifecycleState = lifecycleState,
            projectedNextDebitEpochMillis = dueDateMillis,
            accountId = "acc_hdfc_1234",
        )

    private fun sampleAccountRef(
        accountId: String,
        institution: String,
        last4: String,
        timestampMillis: Long,
        accountKind: AccountKind = AccountKind.BANK_ACCOUNT,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = institution,
            displayName = if (last4.isBlank()) institution else "$institution ••$last4",
            accountKind = accountKind,
            last4 = last4,
            reportedBalancePaise = 1_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = timestampMillis,
            lastSmsId = "sms_$accountId",
        )

    private fun sampleSbiCardBill(cardDueMillis: Long): CardBillDueSummary =
        CardBillDueSummary(
            accountId = "acc_sbi_9876",
            reminderId = "rem_sbi_9876",
            totalDuePaise = 1_240_000L,
            dueEpochMillis = cardDueMillis,
            providerName = "SBI Card",
            maskedLast4 = "9876",
        )

    private fun sampleSbiCardAccount(cardDueMillis: Long): FinancialAccountRef =
        FinancialAccountRef(
            accountId = "acc_sbi_9876",
            institution = "SBI Card",
            displayName = "SBI Card ••9876",
            accountKind = AccountKind.CREDIT_CARD,
            last4 = "9876",
            reportedBalancePaise = null,
            availableCreditLimitPaise = 5_000_000L,
            lastSmsTimestampMillis = cardDueMillis,
            lastSmsId = "sms_sbi_card",
        )

    @Test
    fun billDueDateMergingCombinesMandatesRecurringAndCardBillsWithDeduplication() {
        val dueDateMillis = istNoon(2026, 3, 20)
        val cardDueMillis = istNoon(2026, 3, 22)
        val openMandate = sampleOpenMandate(dueDateMillis)
        val duplicateRecurring = sampleRecurringBill("netflix", "Netflix", 64_900L, dueDateMillis)
        val uniqueRecurring = sampleRecurringBill("bescom", "BESCOM Electricity", 185_000L, dueDateMillis)
        val pausedRecurring =
            sampleRecurringBill("pausedgym", "Paused Gym", 200_000L, dueDateMillis, PassbookCommitmentLifecycleState.PAUSED)
        val cardBill = sampleSbiCardBill(cardDueMillis)

        val merged =
            PassbookActivityCalendarCalculator.mergeUpcomingBills(
                openUpcomingMandates = listOf(openMandate),
                recurringBills = listOf(duplicateRecurring, uniqueRecurring, pausedRecurring),
                cardBillDueByAccountId = mapOf(cardBill.accountId to cardBill),
                zoneId = indiaZone,
            )

        val march20Bills = merged[LocalDate.of(2026, 3, 20)].orEmpty()
        assertEquals(2, march20Bills.size)
        assertEquals(PassbookCalendarBillSource.UPCOMING_MANDATE, march20Bills[0].source)
        assertEquals("Netflix", march20Bills[0].title)
        assertEquals(PassbookCalendarBillSource.RECURRING_COMMITMENT, march20Bills[1].source)
        assertEquals("BESCOM Electricity", march20Bills[1].title)

        val march22Bills = merged[LocalDate.of(2026, 3, 22)].orEmpty()
        assertEquals(1, march22Bills.size)
        assertEquals(PassbookCalendarBillSource.CARD_BILL_DUE, march22Bills[0].source)
        assertEquals("rem_sbi_9876", march22Bills[0].reminderId)

        val cardOnlyMerged =
            PassbookActivityCalendarCalculator.mergeUpcomingBills(
                openUpcomingMandates = listOf(openMandate),
                recurringBills = listOf(uniqueRecurring),
                cardBillDueByAccountId = mapOf(cardBill.accountId to cardBill),
                selectedAccount = sampleSbiCardAccount(cardDueMillis),
                zoneId = indiaZone,
            )
        assertTrue(cardOnlyMerged[LocalDate.of(2026, 3, 20)].isNullOrEmpty())
        assertEquals(1, cardOnlyMerged[LocalDate.of(2026, 3, 22)]?.size)
    }

    @Test
    fun recurringBillFilteringMatchesByAccountIdEvenWhenAccountsShareLast4Digits() {
        val dueDateMillis = istNoon(2026, 3, 25)
        val hdfcAccount = sampleAccountRef("acc_hdfc_1234", "HDFC Bank", "1234", dueDateMillis)
        val iciciAccount = sampleAccountRef("acc_icici_1234", "ICICI Bank", "1234", dueDateMillis)
        val hdfcRecurring =
            sampleRecurringBill("netflix", "Netflix", 64_900L, dueDateMillis)
                .copy(accountLast4 = "1234", accountId = hdfcAccount.accountId)
        val iciciRecurring =
            sampleRecurringBill("bescom", "BESCOM", 185_000L, dueDateMillis)
                .copy(accountLast4 = "1234", accountId = iciciAccount.accountId)

        val hdfcMerged =
            PassbookActivityCalendarCalculator.mergeUpcomingBills(
                openUpcomingMandates = emptyList(),
                recurringBills = listOf(hdfcRecurring, iciciRecurring),
                cardBillDueByAccountId = emptyMap(),
                selectedAccount = hdfcAccount,
                zoneId = indiaZone,
            )
        assertEquals(
            listOf("Netflix"),
            hdfcMerged[LocalDate.of(2026, 3, 25)].orEmpty().map { it.title },
        )

        val iciciMerged =
            PassbookActivityCalendarCalculator.mergeUpcomingBills(
                openUpcomingMandates = emptyList(),
                recurringBills = listOf(hdfcRecurring, iciciRecurring),
                cardBillDueByAccountId = emptyMap(),
                selectedAccount = iciciAccount,
                zoneId = indiaZone,
            )
        assertEquals(
            listOf("BESCOM"),
            iciciMerged[LocalDate.of(2026, 3, 25)].orEmpty().map { it.title },
        )
    }

    @Test
    fun recurringBillFilteringFallsBackToNonBlankLast4AndNeverLeaksBlankSuffixes() {
        val dueDateMillis = istNoon(2026, 3, 26)
        val unknownLast4Account =
            sampleAccountRef(
                accountId = "acc_wallet_unknown",
                institution = "Wallet",
                last4 = IndianFinancialSmsExtractor.UNKNOWN_LAST4,
                timestampMillis = dueDateMillis,
                accountKind = AccountKind.WALLET,
            )
        val hdfcAccount = sampleAccountRef("acc_hdfc_1234", "HDFC Bank", "1234", dueDateMillis)
        val legacyMatchingLast4 =
            sampleRecurringBill("spotify", "Spotify", 11_900L, dueDateMillis)
                .copy(accountLast4 = "1234", accountId = "")
        val legacyBlankLast4 =
            sampleRecurringBill("unknownbill", "Unknown Bill", 20_000L, dueDateMillis)
                .copy(accountLast4 = "", accountId = "")
        val bills = listOf(legacyMatchingLast4, legacyBlankLast4)

        val hdfcMerged =
            PassbookActivityCalendarCalculator.mergeUpcomingBills(
                openUpcomingMandates = emptyList(),
                recurringBills = bills,
                cardBillDueByAccountId = emptyMap(),
                selectedAccount = hdfcAccount,
                zoneId = indiaZone,
            )
        assertEquals(listOf("Spotify"), hdfcMerged[LocalDate.of(2026, 3, 26)].orEmpty().map { it.title })

        val unknownAccountMerged =
            PassbookActivityCalendarCalculator.mergeUpcomingBills(
                openUpcomingMandates = emptyList(),
                recurringBills = bills,
                cardBillDueByAccountId = emptyMap(),
                selectedAccount = unknownLast4Account,
                zoneId = indiaZone,
            )
        assertTrue(unknownAccountMerged[LocalDate.of(2026, 3, 26)].isNullOrEmpty())

        val unfilteredMerged =
            PassbookActivityCalendarCalculator.mergeUpcomingBills(
                openUpcomingMandates = emptyList(),
                recurringBills = bills,
                cardBillDueByAccountId = emptyMap(),
                selectedAccount = null,
                zoneId = indiaZone,
            )
        assertEquals(2, unfilteredMerged[LocalDate.of(2026, 3, 26)]?.size)
    }

    @Test
    fun recurringCommitmentsEnginePopulatesAccountIdFromAnchorTransaction() {
        val febDebit =
            sampleDebit(
                id = "t_feb",
                merchant = "Spotify",
                amountPaise = 11_900L,
                dateMillis = istNoon(2026, 2, 10),
            ).copy(accountId = "acc_icici_1234", institution = "ICICI Bank")
        val marDebit =
            sampleDebit(
                id = "t_mar",
                merchant = "Spotify",
                amountPaise = 11_900L,
                dateMillis = istNoon(2026, 3, 10),
            ).copy(accountId = "acc_icici_1234", institution = "ICICI Bank")
        val summary =
            MonthlyPassbookSummary(
                monthLabel = "Mar 2026",
                netSpendPaise = 23_800L,
                settledExpenseCount = 2,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                accounts = emptyList(),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = listOf(febDebit, marDebit),
                allTransactions = listOf(febDebit, marDebit),
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
            )
        val recurringSummary =
            PassbookRecurringCommitmentsEngine.computeSummary(
                summary = summary,
                periodBounds = null,
                selectedAccountId = null,
                categorizer = { PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.SUBSCRIPTIONS) },
            )
        assertEquals(1, recurringSummary.items.size)
        assertEquals("acc_icici_1234", recurringSummary.items.first().accountId)
    }

    @Test
    fun formatCalendarBillAccountSuffixGuardsBlankUnknownAndNonNumericValues() {
        assertNull(formatCalendarBillAccountSuffix(""))
        assertNull(formatCalendarBillAccountSuffix("   "))
        assertNull(formatCalendarBillAccountSuffix(IndianFinancialSmsExtractor.UNKNOWN_LAST4))
        assertNull(formatCalendarBillAccountSuffix(" ${IndianFinancialSmsExtractor.UNKNOWN_LAST4} "))
        assertEquals("••4321", formatCalendarBillAccountSuffix("4321"))
        assertEquals("••4321", formatCalendarBillAccountSuffix(" 4321 "))
        assertEquals("UPI Wallet", formatCalendarBillAccountSuffix("UPI Wallet"))
        assertEquals("123", formatCalendarBillAccountSuffix("123"))
    }

    @Test
    fun compactSpendDisplayMasksBothVisualAndSpokenTextWhenHideBalancesEnabled() {
        val visible =
            PassbookActivityCalendarCalculator.formatCompactSpendDisplay(
                amountMinorUnits = 125_000L,
                hideBalances = false,
                hiddenAmountLabel = "Amount hidden",
            )
        assertEquals("₹1.3k", visible.visualText)
        assertEquals("₹1,250", visible.spokenText)

        val masked =
            PassbookActivityCalendarCalculator.formatCompactSpendDisplay(
                amountMinorUnits = 125_000L,
                hideBalances = true,
                hiddenAmountLabel = "Amount hidden",
            )
        assertEquals("₹••", masked.visualText)
        assertEquals("Amount hidden", masked.spokenText)
        assertFalse(masked.visualText.contains("1"))
        assertFalse(masked.spokenText.contains("1,250"))
    }

    private fun sampleViewModelSms(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "s1",
                senderAddress = "VM-HDFCBK",
                body = "Rs.500.00 debited from A/c XX4321 to Swiggy via UPI. Ref 111122223333. Avl Bal Rs.10,000.00.",
                timestampEpochMillis = istNoon(2026, 3, 5),
            ),
            PassbookSmsRecord(
                smsId = "s2",
                senderAddress = "VM-HDFCBK",
                body = "Rs.800.00 debited from A/c XX4321 to BigBasket via UPI. Ref 111122223334. Avl Bal Rs.9,200.00.",
                timestampEpochMillis = istNoon(2026, 3, 18),
            ),
        )

    @Test
    fun viewModelTogglesCalendarModeDayFilterAndQuarterMonthNavigation() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(app)
            val viewModelTeardown = PassbookViewModelTeardownTracker()
            try {
                val vm =
                    PassbookViewModel(
                        repository = OfflinePassbookRepository(db.passbookDao()),
                        defaultDispatcher = Dispatchers.Unconfined,
                    ).also(viewModelTeardown::track)
                vm.ingestMessages(sampleViewModelSms(), referenceTimeMillis = istNoon(2026, 3, 20), monthLabelOverride = "Mar 2026")

                assertEquals(PassbookActivityViewMode.LIST, vm.uiState.value.activityViewMode)
                vm.setActivityViewMode(PassbookActivityViewMode.CALENDAR)
                assertEquals(PassbookActivityViewMode.CALENDAR, vm.uiState.value.activityViewMode)

                val day5 = LocalDate.of(2026, 3, 5)
                vm.toggleCalendarDateSelection(day5)
                assertEquals(day5, vm.uiState.value.selectedCalendarDate)
                assertEquals(1, vm.uiState.value.filteredSettledActivity.size)
                val day18Agg =
                    vm.uiState.value.activityCalendarMonth.days
                        .first { it.date == LocalDate.of(2026, 3, 18) }
                assertEquals(80_000L, day18Agg.netSpendPaise)

                vm.toggleCalendarDateSelection(day5)
                assertNull(vm.uiState.value.selectedCalendarDate)
                assertEquals(2, vm.uiState.value.filteredSettledActivity.size)

                vm.setPeriodScope(PassbookPeriodScope.Quarter(year = 2026, quarter = 1))
                val q1Calendar = vm.uiState.value.activityCalendarMonth
                assertTrue(q1Calendar.isMultiMonthScope)
                assertEquals(listOf(YearMonth.of(2026, 1), YearMonth.of(2026, 2), YearMonth.of(2026, 3)), q1Calendar.navigableYearMonths)
                assertEquals(YearMonth.of(2026, 3), q1Calendar.displayedYearMonth)

                vm.navigateCalendarMonth(-1)
                assertEquals(YearMonth.of(2026, 2), vm.uiState.value.activityCalendarMonth.displayedYearMonth)
                vm.navigateCalendarMonth(-1)
                assertEquals(YearMonth.of(2026, 1), vm.uiState.value.activityCalendarMonth.displayedYearMonth)
                assertNotNull(vm.uiState.value.calendarDisplayedYearMonth)

                vm.toggleCalendarDateSelection(LocalDate.of(2026, 1, 10))
                assertNotNull(vm.uiState.value.selectedCalendarDate)
                vm.setActivityViewMode(PassbookActivityViewMode.LIST)
                assertNull(vm.uiState.value.selectedCalendarDate)
            } finally {
                viewModelTeardown.cancelAndJoinAll()
                db.close()
            }
        }

    @Test
    fun weekdayHeaderTag_usesLocaleRootUnderTurkishLocale() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(
                "passbook_calendar_weekday_friday",
                PassbookActivityCalendarTestTags.weekdayHeaderTag(DayOfWeek.FRIDAY),
            )
            assertEquals(
                "passbook_calendar_weekday_sunday",
                PassbookActivityCalendarTestTags.weekdayHeaderTag(DayOfWeek.SUNDAY),
            )
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun projectCalendarMonth_computesLocaleAwareLeadingEmptyCells() {
        val baseIndex =
            PassbookActivityCalendarCalculator.buildCalendarBaseIndex(
                settledTransactions = emptyList(),
                openUpcomingMandates = emptyList(),
                recurringBills = emptyList(),
                cardBillDueByAccountId = emptyMap(),
                zoneId = indiaZone,
            )

        fun leadingEmptyCells(
            yearMonth: YearMonth,
            locale: Locale,
        ): Int =
            PassbookActivityCalendarCalculator
                .projectCalendarMonth(
                    baseIndex = baseIndex,
                    periodScope = PassbookPeriodScope.Month,
                    selectedYearMonth = yearMonth,
                    referenceTimeMillis = istNoon(yearMonth.year, yearMonth.monthValue, 14),
                    zoneId = indiaZone,
                    locale = locale,
                ).leadingEmptyCellCount

        // March 1, 2026 is Sunday -> 0 leading empty cells in en-US, 6 in en-GB / fr-FR.
        val march2026 = YearMonth.of(2026, 3)
        assertEquals(0, leadingEmptyCells(march2026, Locale.US))
        assertEquals(6, leadingEmptyCells(march2026, Locale.UK))
        assertEquals(6, leadingEmptyCells(march2026, Locale.FRANCE))

        // May 1, 2026 is Friday -> 5 leading empty cells in en-US, 4 in en-GB.
        val may2026 = YearMonth.of(2026, 5)
        assertEquals(5, leadingEmptyCells(may2026, Locale.US))
        assertEquals(4, leadingEmptyCells(may2026, Locale.UK))
    }
}
