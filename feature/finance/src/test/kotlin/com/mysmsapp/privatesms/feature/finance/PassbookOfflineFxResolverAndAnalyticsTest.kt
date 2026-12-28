package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

class PassbookOfflineFxResolverAndAnalyticsTest {
    private val engine = PassbookLedgerEngine()
    private val mar15Millis = Instant.parse("2026-03-15T10:00:00Z").toEpochMilli()
    private val feb15Millis = Instant.parse("2026-02-15T10:00:00Z").toEpochMilli()

    private fun foreignDebit(
        id: String,
        currencyCode: String,
        amountPaise: Long,
        merchant: String = "OPENAI",
        timestampMillis: Long = mar15Millis,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "hdfc_cc_1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.CREDIT_CARD,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = timestampMillis,
            paymentRail = PaymentRail.CARD,
            direction = TransactionDirection.DEBIT,
            currencyCode = currencyCode,
        )

    @Test
    fun `convertMinorUnitsToInrPaise handles 2-decimal and 0-decimal currencies with exact half-up rounding`() {
        assertEquals(
            167_000L,
            PassbookOfflineFxResolver.convertMinorUnitsToInrPaise(
                amountMinorUnits = 2_000L,
                currencyCode = "USD",
                rateMicroInrPerUnit = 83_500_000L,
            ),
        )
        assertEquals(
            84_375L,
            PassbookOfflineFxResolver.convertMinorUnitsToInrPaise(
                amountMinorUnits = 1_500L,
                currencyCode = "JPY",
                rateMicroInrPerUnit = 562_500L,
            ),
        )
        assertEquals(
            84L,
            PassbookOfflineFxResolver.convertMinorUnitsToInrPaise(
                amountMinorUnits = 1L,
                currencyCode = "USD",
                rateMicroInrPerUnit = 83_500_000L,
            ),
        )
        assertEquals(83_500_000L, PassbookOfflineFxResolver.parseRateToMicroInrPerUnit("83.50"))
        assertEquals("83.50", PassbookOfflineFxResolver.formatRateFromMicroInr(83_500_000L))
        assertEquals("0.5625", PassbookOfflineFxResolver.formatRateFromMicroInr(562_500L))
    }

    @Test
    fun `resolveInrDetail enforces priority native INR over override over currency rate over null`() {
        val usdTxn = foreignDebit(id = "usd-1", currencyCode = "USD", amountPaise = 2_000L)
        val rates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L))

        assertNull(PassbookOfflineFxResolver.resolveInrDetail(usdTxn))

        val fromTable = PassbookOfflineFxResolver.resolveInrDetail(usdTxn, offlineFxRates = rates)
        assertEquals(167_000L, fromTable?.amountPaise)
        assertEquals(OfflineInrResolutionSource.CURRENCY_TABLE_RATE, fromTable?.source)

        val overrideAnnotation = TransactionAnnotation(transactionId = usdTxn.id, billedInrOverridePaise = 171_250L)
        val fromOverride = PassbookOfflineFxResolver.resolveInrDetail(usdTxn, overrideAnnotation, rates)
        assertEquals(171_250L, fromOverride?.amountPaise)
        assertEquals(OfflineInrResolutionSource.TRANSACTION_OVERRIDE, fromOverride?.source)

        val inrTxn = usdTxn.copy(currencyCode = "INR", amountPaise = 50_000L)
        val fromNative = PassbookOfflineFxResolver.resolveInrDetail(inrTxn, overrideAnnotation, rates)
        assertEquals(50_000L, fromNative?.amountPaise)
        assertEquals(OfflineInrResolutionSource.NATIVE_INR, fromNative?.source)
    }

    @Test
    fun `foreign transaction splits, personal share, and linked refund conserve exact integer paise`() {
        val usdTxn = foreignDebit(id = "usd-split", currencyCode = "USD", amountPaise = 1_000L)
        val rates = mapOf("USD" to OfflineFxRate("USD", 83_333_333L))
        val grossInr = PassbookOfflineFxResolver.resolveInrPaise(usdTxn, offlineFxRates = rates)!!
        assertEquals(83_333L, grossInr)

        val splitAnnotation =
            TransactionAnnotation(
                transactionId = usdTxn.id,
                categorySplits =
                    listOf(
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING), 333L),
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING), 333L),
                        TransactionCategorySplit(PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL), 334L),
                    ),
            )
        val allocations =
            resolveCategoryAllocationsInrPaise(
                transaction = usdTxn,
                annotation = splitAnnotation,
                fallbackCategory = PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER),
                offlineFxRates = rates,
            )
        assertEquals(grossInr, allocations.sumOf { it.amountPaise })

        val refundedInr =
            effectiveSpendInrPaise(
                transaction = usdTxn,
                annotation = TransactionAnnotation(transactionId = usdTxn.id, personalSharePaise = 500L),
                linkedRefundPaise = 200L,
                offlineFxRates = rates,
            )
        assertEquals(25_000L, refundedInr)
    }

    @Test
    fun `converted foreign spend flows through overview, analytics, budget, and clearing rate reverts it`() {
        val records =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-inr-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Rs 500.00 spent on HDFC Bank Card XX1234 at SWIGGY on 15-03-26.",
                    timestampEpochMillis = mar15Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-usd-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-03-26.",
                    timestampEpochMillis = mar15Millis + 1_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-eur-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "EUR 10.00 spent on HDFC Bank Card XX1234 at SPOTIFY on 15-03-26.",
                    timestampEpochMillis = mar15Millis + 2_000L,
                ),
            )
        val summary = engine.processCorpus(records, referenceTimeEpochMillis = mar15Millis + 10_000L)
        val eurTxn = summary.settledActivity.first { it.currencyCode == "EUR" }
        val usdTxn = summary.settledActivity.first { it.currencyCode == "USD" }

        val configuredState =
            PassbookUiState(
                messages = records,
                summary = summary,
                referenceTimeMillis = mar15Millis + 10_000L,
                offlineFxRates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L)),
                transactionAnnotations =
                    mapOf(
                        usdTxn.id to TransactionAnnotation(transactionId = usdTxn.id, tags = listOf("ai")),
                        eurTxn.id to TransactionAnnotation(transactionId = eurTxn.id, billedInrOverridePaise = 92_500L),
                    ),
                budgetConfigs =
                    listOf(
                        PassbookBudgetConfig(
                            scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                            limitPaise = 300_000L,
                        ),
                    ),
            )

        val expectedTotal = 50_000L + 167_000L + 92_500L
        assertEquals(expectedTotal, configuredState.activePeriodNetSpendPaise)
        assertEquals(expectedTotal, configuredState.categorySpendBreakdown.sumOf { it.amountPaise })
        assertEquals(expectedTotal, configuredState.topMerchantSpends.sumOf { it.amountPaise })
        assertEquals(167_000L, configuredState.tagSpendBreakdown.first { it.tagKey == "ai" }.amountPaise)
        assertEquals(expectedTotal, configuredState.cashflowTrendSummary.totalSpendPaise)
        assertEquals(expectedTotal, configuredState.budgetSummary.overallProgress?.spentPaise)
        assertTrue(configuredState.activePeriodForeignCurrencySpendByCode.isEmpty())
        assertEquals("USD", usdTxn.currencyCode)
        assertEquals(2_000L, usdTxn.amountPaise)

        val clearedState = configuredState.copy(offlineFxRates = emptyMap())
        assertEquals(50_000L + 92_500L, clearedState.activePeriodNetSpendPaise)
        assertEquals(mapOf("USD" to 2_000L), clearedState.activePeriodForeignCurrencySpendByCode)
    }

    @Test
    fun `monthly budget rollover history includes converted prior-month foreign spend`() {
        val febUsd = foreignDebit(id = "feb-usd", currencyCode = "USD", amountPaise = 1_000L, timestampMillis = feb15Millis)
        val rates = mapOf("USD" to OfflineFxRate("USD", 80_000_000L))
        val result =
            BudgetRolloverHistoryResolver.resolveHistoricalSpend(
                RolloverHistoryResolutionInput(
                    lookbackMonths = listOf(YearMonth.of(2026, 2)),
                    transactions = listOf(febUsd),
                    offlineFxRates = rates,
                    zoneId = ZoneOffset.UTC,
                ),
            )

        assertEquals(80_000L, result.snapshotsByYearMonth["2026-02"]?.netSpendPaise)
    }

    @Test
    fun `InMemoryPassbookLocalMetadataStore persists offline FX rates and preserves billedInrOverridePaise`() {
        val store = InMemoryPassbookLocalMetadataStore(clockMillis = { mar15Millis })
        store.setOfflineFxRate("usd", 83_500_000L)
        assertEquals(83_500_000L, store.offlineFxRates.value["USD"]?.rateMicroInrPerUnit)

        store.setBilledInrOverride("txn-usd-1", 170_000L)
        store.setAnnotation(transactionId = "txn-usd-1", note = "Statement billed", tags = listOf("work"))
        assertEquals(170_000L, store.annotations.value["txn-usd-1"]?.billedInrOverridePaise)
        assertEquals("Statement billed", store.annotations.value["txn-usd-1"]?.note)

        store.setBilledInrOverride("txn-usd-1", null)
        assertNull(store.annotations.value["txn-usd-1"]?.billedInrOverridePaise)

        store.removeOfflineFxRate("USD")
        assertNull(store.offlineFxRates.value["USD"])
        assertNotNull(store.annotations.value["txn-usd-1"])
    }

    @Test
    fun `offlineFxPreviewSampleMinorUnits scales 1 major unit for zero-decimal and two-decimal currencies`() {
        assertEquals(1L, offlineFxPreviewSampleMinorUnits("JPY"))
        assertEquals(1L, offlineFxPreviewSampleMinorUnits("KRW"))
        assertEquals(1L, offlineFxPreviewSampleMinorUnits("VND"))
        assertEquals(100L, offlineFxPreviewSampleMinorUnits("USD"))
        assertEquals(100L, offlineFxPreviewSampleMinorUnits("EUR"))

        val jpySample = offlineFxPreviewSampleMinorUnits("JPY")
        assertEquals("¥1", InrCurrencyFormatter.formatAmount(jpySample, "JPY"))
        assertEquals(
            56L,
            PassbookOfflineFxResolver.convertMinorUnitsToInrPaise(
                amountMinorUnits = jpySample,
                currencyCode = "JPY",
                rateMicroInrPerUnit = 562_500L,
            ),
        )

        val usdSample = offlineFxPreviewSampleMinorUnits("USD")
        assertEquals("$1.00", InrCurrencyFormatter.formatAmount(usdSample, "USD"))
        assertEquals(
            8_350L,
            PassbookOfflineFxResolver.convertMinorUnitsToInrPaise(
                amountMinorUnits = usdSample,
                currencyCode = "USD",
                rateMicroInrPerUnit = 83_500_000L,
            ),
        )
    }
}
