package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class CashWalletCycleSpendCalculatorTest {
    private val zoneId: ZoneId = ZoneId.of("Asia/Kolkata")
    private val nowEpochMs: Long =
        ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()

    private fun expense(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtEpochMillis: Long = nowEpochMs - 600_000L,
        currencyCode: String = "INR",
    ): ManualCashExpense =
        ManualCashExpense(
            id = id,
            merchantName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            currencyCode = currencyCode,
        )

    @Test
    fun excludesManualExcludedExpensesAndMerchantRulesHonoringOverrideAndPrecedence() {
        val expenses =
            listOf(
                expense("cash_normal", "Local Bakery", 30_000L, nowEpochMs - 3_600_000L),
                expense("cash_manual_excluded", "Reimbursable Lunch", 50_000L, nowEpochMs - 3_000_000L),
                expense("cash_exact_rule_excluded", "Office Petty Cash", 40_000L, nowEpochMs - 2_400_000L),
                expense("cash_pattern_rule_excluded", "Work Travel Cab", 25_000L, nowEpochMs - 1_800_000L),
                expense("cash_rule_opt_out", "Work Travel Coffee", 12_000L, nowEpochMs - 1_200_000L),
                expense("cash_exact_shadows_contains", "Work Travel Personal", 18_000L, nowEpochMs - 600_000L),
            )
        val annotations =
            mapOf(
                "cash_manual_excluded" to TransactionAnnotation("cash_manual_excluded", excludedFromSpend = true),
                "cash_rule_opt_out" to TransactionAnnotation("cash_rule_opt_out", excludeFromSpendOverride = false),
            )
        val summary =
            CashWalletCycleSpendCalculator.calculate(
                manualCashExpenses = expenses,
                targetEpochMillis = nowEpochMs,
                zoneId = zoneId,
                annotations = annotations,
                merchantCategoryRules =
                    mapOf("work travel personal" to PassbookCategoryKey(PassbookExpenseCategory.TRAVEL.name)),
                merchantPatternRules =
                    listOf(
                        PassbookMerchantPatternRule(
                            pattern = "work travel",
                            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
                            excludeFromSpend = true,
                        ),
                    ),
                exactMerchantRuleActions =
                    mapOf("office petty cash" to PassbookMerchantRuleActions(excludeFromSpend = true)),
            )

        // Included: cash_normal (30_000) + cash_rule_opt_out (12_000) + cash_exact_shadows_contains (18_000)
        assertEquals(60_000L, summary.totalSpendInrPaise)
        assertEquals(3, summary.qualifyingEntryCount)
        assertEquals(0, summary.unconvertedForeignEntryCount)
    }

    @Test
    fun appliesPersonalSplitsLinkedRefundsAndMergedDuplicatesAndOmitsFullyRefundedEntriesFromCounts() {
        val expenses =
            listOf(
                expense("cash_split_partial_refund", "Dinner Group", 100_000L, nowEpochMs - 3_600_000L),
                expense("cash_full_refund", "Returned Shoes", 50_000L, nowEpochMs - 2_400_000L),
                expense("cash_dup_kept", "Metro Card", 20_000L, nowEpochMs - 1_800_000L),
                expense("cash_dup_dropped", "Metro Card", 20_000L, nowEpochMs - 1_790_000L),
                ManualCashExpense(
                    id = "cash_non_wallet",
                    merchantName = "Bank Adjustment",
                    amountPaise = 90_000L,
                    occurredAtEpochMillis = nowEpochMs - 1_000_000L,
                    accountId = "bank_hdfc_1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                ),
            )
        val summary =
            CashWalletCycleSpendCalculator.calculate(
                manualCashExpenses = expenses,
                targetEpochMillis = nowEpochMs,
                zoneId = zoneId,
                annotations =
                    mapOf(
                        "cash_split_partial_refund" to
                            TransactionAnnotation("cash_split_partial_refund", personalSharePaise = 40_000L),
                    ),
                mergedDuplicateLinks =
                    listOf(PassbookDuplicateMergeLink("cash_dup_kept", "cash_dup_dropped", nowEpochMs)),
                refundLinks =
                    listOf(
                        RefundLink("refund_1", "cash_split_partial_refund", 15_000L),
                        RefundLink("refund_2", "cash_full_refund", 50_000L),
                    ),
            )

        // 25_000 + 20_000 = 45_000 across 2 qualifying entries
        assertEquals(45_000L, summary.totalSpendInrPaise)
        assertEquals(2, summary.qualifyingEntryCount)
        assertEquals(0, summary.unconvertedForeignEntryCount)
    }

    @Test
    fun scalesForeignCurrencyProportionallyAndExcludesExcludedOrRefundedUnconvertedEntries() {
        val expenses =
            listOf(
                expense("cash_usd_scaled", "Hotel Stay", 10_000L, nowEpochMs - 3_600_000L, "USD"),
                expense("cash_eur_override", "Train Pass", 2_000L, nowEpochMs - 2_400_000L, "EUR"),
                expense("cash_gbp_active", "London Tube", 3_000L, nowEpochMs - 1_800_000L, "GBP"),
                expense("cash_gbp_excluded", "Work Taxi", 4_000L, nowEpochMs - 1_200_000L, "GBP"),
                expense("cash_gbp_refunded", "Cancelled Ticket", 2_500L, nowEpochMs - 600_000L, "GBP"),
            )
        val annotations =
            mapOf(
                "cash_usd_scaled" to TransactionAnnotation("cash_usd_scaled", personalSharePaise = 5_000L),
                "cash_eur_override" to TransactionAnnotation("cash_eur_override", billedInrOverridePaise = 180_000L),
                "cash_gbp_excluded" to TransactionAnnotation("cash_gbp_excluded", excludedFromSpend = true),
            )
        val summary =
            CashWalletCycleSpendCalculator.calculate(
                manualCashExpenses = expenses,
                targetEpochMillis = nowEpochMs,
                zoneId = zoneId,
                annotations = annotations,
                offlineFxRates = mapOf("USD" to OfflineFxRate("USD", 80_000_000L)),
                refundLinks =
                    listOf(
                        RefundLink("refund_usd", "cash_usd_scaled", 1_000L),
                        RefundLink("refund_eur", "cash_eur_override", 500L),
                        RefundLink("refund_gbp", "cash_gbp_refunded", 2_500L),
                    ),
            )

        // 320_000 + 135_000 = 455_000 paise, 2 converted entries, 1 active unconverted entry
        assertEquals(455_000L, summary.totalSpendInrPaise)
        assertEquals(2, summary.qualifyingEntryCount)
        assertEquals(1, summary.unconvertedForeignEntryCount)
    }

    @Test
    fun respectsCustomFinancialMonthStartDayCycleBoundaries() {
        val targetNov10 = ZonedDateTime.parse("2026-11-10T09:00:00+05:30").toInstant().toEpochMilli()
        val beforeCycleOct14 = ZonedDateTime.parse("2026-10-14T23:59:59+05:30").toInstant().toEpochMilli()
        val cycleStartOct15 = ZonedDateTime.parse("2026-10-15T00:00:00+05:30").toInstant().toEpochMilli()
        val midCycleNov05 = ZonedDateTime.parse("2026-11-05T15:00:00+05:30").toInstant().toEpochMilli()
        val nextCycleStartNov15 = ZonedDateTime.parse("2026-11-15T00:00:00+05:30").toInstant().toEpochMilli()

        val summary =
            CashWalletCycleSpendCalculator.calculate(
                manualCashExpenses =
                    listOf(
                        expense("cash_before", "Oct 14", 10_000L, beforeCycleOct14),
                        expense("cash_start", "Oct 15", 20_000L, cycleStartOct15),
                        expense("cash_mid", "Nov 5", 35_000L, midCycleNov05),
                        expense("cash_next", "Nov 15", 40_000L, nextCycleStartNov15),
                    ),
                targetEpochMillis = targetNov10,
                zoneId = zoneId,
                financialMonthStartDay = 15,
            )

        assertEquals(55_000L, summary.totalSpendInrPaise)
        assertEquals(2, summary.qualifyingEntryCount)
        assertEquals(cycleStartOct15, summary.cycleStartInclusiveEpochMillis)
        assertEquals(nextCycleStartNov15, summary.cycleEndExclusiveEpochMillis)
    }

    @Test
    fun refreshSignatureTracksAllSpendRelevantInputsAndIgnoresUnrelatedEdits() {
        val sample = expense("cash_1", "Coffee Shop", 25_000L, nowEpochMs)
        val base = projectCashWalletCycleRefreshSignature(expenses = listOf(sample))

        val noteOnly =
            projectCashWalletCycleRefreshSignature(
                expenses = listOf(sample),
                annotations = mapOf("cash_1" to TransactionAnnotation("cash_1", note = "Latte", tags = listOf("am"))),
            )
        assertEquals(base, noteOnly)

        val mutatedSignatures =
            listOf(
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    annotations = mapOf("cash_1" to TransactionAnnotation("cash_1", excludedFromSpend = true)),
                ),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    annotations = mapOf("cash_1" to TransactionAnnotation("cash_1", excludeFromSpendOverride = false)),
                ),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    annotations = mapOf("cash_1" to TransactionAnnotation("cash_1", personalSharePaise = 12_500L)),
                ),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    annotations = mapOf("cash_1" to TransactionAnnotation("cash_1", billedInrOverridePaise = 26_000L)),
                ),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    offlineFxRates = mapOf("USD" to OfflineFxRate("USD", 84_000_000L)),
                ),
                projectCashWalletCycleRefreshSignature(expenses = listOf(sample), financialMonthStartDay = 15),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    mergedDuplicateLinks = listOf(PassbookDuplicateMergeLink("sms_1", "cash_1", nowEpochMs)),
                ),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    refundLinks = listOf(RefundLink("ref_1", "cash_1", 5_000L)),
                ),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    exactMerchantRuleActions =
                        mapOf("coffee shop" to PassbookMerchantRuleActions(excludeFromSpend = true)),
                ),
                projectCashWalletCycleRefreshSignature(
                    expenses = listOf(sample),
                    merchantPatternRules = listOf(PassbookMerchantPatternRule("coffee", excludeFromSpend = true)),
                ),
                projectCashWalletCycleRefreshSignature(expenses = listOf(sample.copy(merchantName = "Tea Stall"))),
            )
        mutatedSignatures.forEach { mutated -> assertNotEquals(base, mutated) }
    }

    @Test
    fun refreshSignatureTracksCashWalletHiddenStateAndIgnoresUnrelatedHiddenAccounts() {
        val sample = expense("cash_1", "Coffee Shop", 25_000L, nowEpochMs)
        val base = projectCashWalletCycleRefreshSignature(expenses = listOf(sample))
        assertEquals(false, base.isCashWalletHidden)

        val unrelatedHidden =
            projectCashWalletCycleRefreshSignature(
                expenses = listOf(sample),
                hiddenAccountIds = setOf("bank_hdfc_1234", "card_icici_5678"),
            )
        assertEquals(base, unrelatedHidden)
        assertEquals(false, unrelatedHidden.isCashWalletHidden)

        val cashWalletHidden =
            projectCashWalletCycleRefreshSignature(
                expenses = listOf(sample),
                hiddenAccountIds = setOf("bank_hdfc_1234", MANUAL_CASH_ACCOUNT_ID),
            )
        assertNotEquals(base, cashWalletHidden)
        assertEquals(true, cashWalletHidden.isCashWalletHidden)
    }

    @Test
    fun calculatorMatchesPassbookViewModelPeriodTotalsAcrossAllSpendModifiers() {
        val inCycleNov18 = ZonedDateTime.parse("2026-11-18T11:00:00+05:30").toInstant().toEpochMilli()
        val (localStore, customCategoryStore) = seedParityStores(inCycleNov18)
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = nowEpochMs,
                engine = PassbookLedgerEngine(),
                financeAuthSessionManager =
                    FinanceAuthSessionManager(
                        pinStore = InMemoryFinancePinStore(),
                        ioDispatcher = Dispatchers.Unconfined,
                    ),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
                localMetadataStore = localStore,
                customCategoryStore = customCategoryStore,
            )
        runBlocking {
            vm.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "SMS-PARITY-1",
                        senderAddress = "AD-HDFCBK",
                        body =
                            "Amt Sent Rs.500.00 From HDFC Bank A/C *1234 To SWIGGY On 18-11-26 Ref 631812345678. Avl Bal Rs.25,000.00",
                        timestampEpochMillis = inCycleNov18,
                    ),
                ),
            )
        }

        val vmManualCashBucketPaise =
            vm.uiState.value.activePeriodSpendChartBuckets
                .firstOrNull { it.key == "manual_cash" }
                ?.amountPaise ?: 0L
        val calculated =
            CashWalletCycleSpendCalculator.calculate(
                manualCashExpenses = localStore.manualCashExpenses.value,
                targetEpochMillis = nowEpochMs,
                zoneId = zoneId,
                annotations = localStore.annotations.value,
                offlineFxRates = localStore.offlineFxRates.value,
                financialMonthStartDay = localStore.financialMonthStartDay.value,
                mergedDuplicateLinks = localStore.mergedDuplicateLinks.value,
                refundLinks = localStore.refundLinks.value,
                merchantCategoryRules = customCategoryStore.merchantRules.value,
                merchantPatternRules = customCategoryStore.merchantPatternRules.value,
                exactMerchantRuleActions = customCategoryStore.exactMerchantRuleActions.value,
            )

        assertEquals(145_000L, calculated.totalSpendInrPaise)
        assertEquals(4, calculated.qualifyingEntryCount)
        assertEquals(vmManualCashBucketPaise, calculated.totalSpendInrPaise)
    }

    private fun seedParityStores(inCycleNov18: Long): Pair<InMemoryPassbookLocalMetadataStore, InMemoryPassbookCustomCategoryStore> {
        val priorCycleNov10 = ZonedDateTime.parse("2026-11-10T11:00:00+05:30").toInstant().toEpochMilli()
        val localStore =
            InMemoryPassbookLocalMetadataStore(
                initialFinancialMonthStartDay = 15,
                initialOfflineFxRates = mapOf("USD" to OfflineFxRate("USD", 85_000_000L)),
            )
        val customCategoryStore = InMemoryPassbookCustomCategoryStore()
        customCategoryStore.saveMerchantRule(
            pattern = "office shuttle",
            matchMode = PassbookMerchantRuleMatchMode.CONTAINS,
            actions = PassbookMerchantRuleActions(excludeFromSpend = true),
        )
        localStore.upsertManualCashExpenses(
            listOf(
                expense("cash_inr_split", "Team Dinner", 100_000L, inCycleNov18),
                expense("cash_excluded", "Reimburse Cab", 30_000L, inCycleNov18 - 1_000L),
                expense("cash_rule_excl", "Office Shuttle Morning", 20_000L, inCycleNov18 - 2_000L),
                expense("cash_rule_optout", "Office Shuttle Personal", 15_000L, inCycleNov18 - 3_000L),
                expense("cash_dup_kept", "Snacks", 12_000L, inCycleNov18 - 4_000L),
                expense("cash_dup_drop", "Snacks", 12_000L, inCycleNov18 - 5_000L),
                expense("cash_usd_fx", "Duty Free", 1_000L, inCycleNov18 - 6_000L, "USD"),
                expense("cash_prior_cycle", "Old Cycle", 99_000L, priorCycleNov10),
                ManualCashExpense(
                    id = "cash_transfer",
                    merchantName = "ATM",
                    amountPaise = 50_000L,
                    occurredAtEpochMillis = inCycleNov18 - 7_000L,
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    direction = TransactionDirection.NEUTRAL,
                ),
            ),
        )
        localStore.setAnnotation("cash_inr_split", note = "", tags = emptyList(), personalSharePaise = 60_000L)
        localStore.setAnnotation("cash_excluded", note = "", tags = emptyList(), excludedFromSpend = true)
        localStore.setExcludeFromSpendOverride("cash_rule_optout", false)
        localStore.linkRefund("refund_cash_1", "cash_inr_split", 10_000L)
        localStore.linkRefund("refund_usd_1", "cash_usd_fx", 200L)
        localStore.recordMergedDuplicateLink("cash_dup_kept", "cash_dup_drop")
        return localStore to customCategoryStore
    }
}
