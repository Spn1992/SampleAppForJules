package com.mysmsapp.privatesms.feature.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

@Suppress("LargeClass")
class PassbookDebtPayoffEngineTest {
    private val now = 1_796_500_000_000L

    @Suppress("LongParameterList")
    private fun liability(
        id: String,
        name: String,
        balancePaise: Long,
        aprBps: Int?,
        minPaymentPaise: Long?,
        currencyCode: String = "INR",
    ): PassbookManualAccount =
        PassbookManualAccount(
            accountId = id,
            name = name,
            side = PassbookManualAccountSide.LIABILITY,
            category = PassbookManualAccountCategory.PERSONAL_LOAN,
            currentBalancePaise = balancePaise,
            currencyCode = currencyCode,
            aprBps = aprBps,
            minimumMonthlyPaymentPaise = minPaymentPaise,
            isHidden = false,
            createdAtEpochMillis = now - 5_000L,
            updatedAtEpochMillis = now,
        )

    @Test
    fun `avalanche saves interest compared to snowball when high APR debt has larger balance`() {
        val smallLowApr =
            liability(
                id = "small",
                name = "Small Loan",
                balancePaise = 2_000_000L, // Rs 20,000
                aprBps = 800, // 8%
                minPaymentPaise = 100_000L, // Rs 1,000
            )
        val largeHighApr =
            liability(
                id = "large",
                name = "Credit Line",
                balancePaise = 5_000_000L, // Rs 50,000
                aprBps = 2_400, // 24%
                minPaymentPaise = 200_000L, // Rs 2,000
            )

        val comparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(smallLowApr, largeHighApr),
                extraMonthlyPaymentPaise = 200_000L, // Rs 2,000 extra
                referenceTimeMillis = now,
            )

        assertNotNull(comparison.avalanche.monthsToDebtFree)
        assertNotNull(comparison.snowball.monthsToDebtFree)
        assertEquals(
            "small",
            comparison.snowball.accountSchedules
                .first()
                .accountId,
        )
        assertEquals(
            "large",
            comparison.avalanche.accountSchedules
                .first()
                .accountId,
        )
        assertTrue(
            "Avalanche total interest (${comparison.avalanche.totalInterestPaidPaise}) should be < Snowball (${comparison.snowball.totalInterestPaidPaise})",
            comparison.avalanche.totalInterestPaidPaise < comparison.snowball.totalInterestPaidPaise,
        )
        assertTrue(comparison.avalancheInterestSavingsOverSnowballPaise > 0L)
        assertTrue(comparison.avalanche.interestSavedVsMinimumPaise > 0L)
    }

    @Test
    fun `detects negative amortization and caps ultra-long amortization at 600 months`() {
        // Rs 1,00,000 at 36% APR = Rs 3,000/month interest, but minimum payment is only Rs 1,000/month
        val growingDebt =
            liability(
                id = "neg",
                name = "Revolving Debt",
                balancePaise = 10_000_000L,
                aprBps = 3_600,
                minPaymentPaise = 100_000L,
            )

        val negComparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(growingDebt),
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
            )

        assertTrue(negComparison.avalanche.hasNegativeAmortization)
        assertNull(negComparison.avalanche.monthsToDebtFree)
        assertTrue("neg" in negComparison.avalanche.negativeAmortizationAccountIds)

        // 0% APR debt requiring 1,000 months -> cleanly capped at 600 months
        val ultraLongDebt =
            liability(
                id = "long",
                name = "Ultra Long Loan",
                balancePaise = 100_000_000L,
                aprBps = 0,
                minPaymentPaise = 100_000L,
            )
        val cappedComparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(ultraLongDebt),
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
            )
        assertTrue(cappedComparison.avalanche.hitMaxMonthsCap)
        assertNull(cappedComparison.avalanche.monthsToDebtFree)
    }

    @Test
    fun `partitions incomplete liabilities and optionally includes read-only card bill dues`() {
        val complete = liability("l-1", "Car Loan", 3_000_000L, aprBps = 1_000, minPaymentPaise = 300_000L)
        val missingApr = liability("l-2", "Friend Loan", 1_000_000L, aprBps = null, minPaymentPaise = 100_000L)
        val cardDue =
            CardBillDueSummary(
                accountId = "card-1",
                reminderId = "rem-1",
                totalDuePaise = 1_500_000L,
                minimumDuePaise = 150_000L,
                dueEpochMillis = now + 86_400_000L,
                providerName = "HDFC Card",
                maskedLast4 = "XX4321",
            )

        val withoutCards =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(complete, missingApr),
                extraMonthlyPaymentPaise = 50_000L,
                referenceTimeMillis = now,
                includeCardBills = false,
                cardBillDues = mapOf("card-1" to cardDue),
            )
        assertEquals(1, withoutCards.simulatedAccounts.size)
        assertEquals(1, withoutCards.incompleteLiabilities.size)
        assertEquals("l-2", withoutCards.incompleteLiabilities.first().accountId)

        val withCards =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(complete, missingApr),
                extraMonthlyPaymentPaise = 50_000L,
                referenceTimeMillis = now,
                includeCardBills = true,
                cardBillDues = mapOf("card-1" to cardDue),
                cardBillSimulationAprBps = 3_600,
            )
        assertEquals(2, withCards.simulatedAccounts.size)
        assertTrue(withCards.simulatedAccounts.any { it.source == DebtAccountSource.CREDIT_CARD_BILL })
    }

    @Test
    fun `parses and formats APR basis points and enforces bounds`() {
        assertEquals(OptionalAprParseResult.Valid(null), parseOptionalAprPercentToBps(""))
        assertEquals(OptionalAprParseResult.Valid(1_250), parseOptionalAprPercentToBps("12.5"))
        assertEquals(OptionalAprParseResult.Valid(1_250), parseOptionalAprPercentToBps("12.50%"))
        assertEquals(OptionalAprParseResult.Valid(0), parseOptionalAprPercentToBps("0"))
        assertEquals(OptionalAprParseResult.Valid(10_000), parseOptionalAprPercentToBps("100"))
        assertEquals(OptionalAprParseResult.Invalid, parseOptionalAprPercentToBps("-1"))
        assertEquals(OptionalAprParseResult.Invalid, parseOptionalAprPercentToBps("100.01"))
        assertEquals(OptionalAprParseResult.Invalid, parseOptionalAprPercentToBps("abc"))

        assertEquals("12.5", formatAprPercentFromBps(1_250))
        assertEquals("12", formatAprPercentFromBps(1_200))
        assertEquals("12.25", formatAprPercentFromBps(1_225))
    }

    @Test
    fun `manual account store persists liability terms and clears them when switched to ASSET`() {
        val store = InMemoryPassbookNetWorthStore(clockMillis = { now })
        val created =
            store.createManualAccount(
                name = "Home Loan",
                side = PassbookManualAccountSide.LIABILITY,
                category = PassbookManualAccountCategory.HOME_LOAN,
                currentBalancePaise = 50_000_000L,
                aprBps = 875,
                minimumMonthlyPaymentPaise = 450_000L,
            )
        assertNotNull(created)
        val createdAccount = created!!

        assertEquals(875, createdAccount.aprBps)
        assertEquals(450_000L, createdAccount.minimumMonthlyPaymentPaise)

        val updated =
            store.updateManualAccount(
                accountId = createdAccount.accountId,
                name = "Home Equity",
                side = PassbookManualAccountSide.ASSET,
                category = PassbookManualAccountCategory.PROPERTY,
                currentBalancePaise = 50_000_000L,
                aprBps = 875,
                minimumMonthlyPaymentPaise = 450_000L,
            )
        assertTrue(updated)
        val persisted = store.manualAccounts.value.first { it.accountId == createdAccount.accountId }
        assertNull(persisted.aprBps)
        assertNull(persisted.minimumMonthlyPaymentPaise)
    }

    @Test
    fun `availableCurrencyCodes orders INR first then alphabetically and includes INR for active card dues`() {
        val usd = liability("l-usd", "USD Card", 100_000L, aprBps = 2_000, minPaymentPaise = 10_000L, currencyCode = " usd ")
        val eur = liability("l-eur", "EUR Loan", 200_000L, aprBps = 900, minPaymentPaise = 15_000L, currencyCode = "eur")
        val inr = liability("l-inr", "INR Loan", 300_000L, aprBps = 1_200, minPaymentPaise = 20_000L, currencyCode = "INR")
        val cardDue =
            CardBillDueSummary(
                accountId = "card-1",
                reminderId = "rem-1",
                totalDuePaise = 150_000L,
                minimumDuePaise = 15_000L,
                dueEpochMillis = now + 86_400_000L,
                providerName = "HDFC Card",
                maskedLast4 = "4321",
            )

        assertEquals(
            listOf("INR", "EUR", "USD"),
            PassbookDebtPayoffEngine.availableCurrencyCodes(listOf(usd, eur, inr)),
        )
        assertEquals(
            listOf("EUR", "USD"),
            PassbookDebtPayoffEngine.availableCurrencyCodes(listOf(usd, eur)),
        )
        assertEquals(
            listOf("INR", "EUR", "USD"),
            PassbookDebtPayoffEngine.availableCurrencyCodes(listOf(usd, eur), mapOf("card-1" to cardDue)),
        )
    }

    @Test
    fun `defaultCurrencyCode picks first configured non-INR currency when INR has disabled card dues or incomplete debt`() {
        val usd = liability("l-usd", "USD Card", 100_000L, aprBps = 2_000, minPaymentPaise = 10_000L, currencyCode = " usd ")
        val eur = liability("l-eur", "EUR Loan", 200_000L, aprBps = 900, minPaymentPaise = 15_000L, currencyCode = "eur")
        val incompleteInr = liability("l-inr-inc", "INR Incomplete", 300_000L, aprBps = null, minPaymentPaise = null)
        val configuredInr = liability("l-inr", "INR Loan", 300_000L, aprBps = 1_200, minPaymentPaise = 20_000L)
        val cardDues =
            mapOf(
                "card-1" to
                    CardBillDueSummary(
                        accountId = "card-1",
                        reminderId = "rem-1",
                        totalDuePaise = 150_000L,
                        minimumDuePaise = 15_000L,
                        dueEpochMillis = now + 86_400_000L,
                        providerName = "HDFC Card",
                        maskedLast4 = "4321",
                    ),
            )

        assertEquals("EUR", PassbookDebtPayoffEngine.defaultCurrencyCode(listOf(usd, eur), includeCardBills = false, cardDues))
        assertEquals("INR", PassbookDebtPayoffEngine.defaultCurrencyCode(listOf(usd, eur), includeCardBills = true, cardDues))
        assertEquals("USD", PassbookDebtPayoffEngine.defaultCurrencyCode(listOf(incompleteInr, usd), includeCardBills = false, cardDues))
        assertEquals(listOf("INR", "USD"), PassbookDebtPayoffEngine.availableCurrencyCodes(listOf(incompleteInr, usd), cardDues))
        assertEquals("INR", PassbookDebtPayoffEngine.defaultCurrencyCode(listOf(usd, configuredInr), includeCardBills = false))
        assertEquals("INR", PassbookDebtPayoffEngine.defaultCurrencyCode(listOf(incompleteInr), includeCardBills = false, cardDues))
    }

    @Test
    fun `compareStrategies scopes mixed INR and USD liabilities to one currency and preserves all incomplete liabilities`() {
        val inrLoan = liability("l-inr", "INR Loan", 5_000_000L, aprBps = 1_200, minPaymentPaise = 250_000L, currencyCode = "INR")
        val usdLoan = liability("l-usd", "USD Loan", 100_000L, aprBps = 1_800, minPaymentPaise = 10_000L, currencyCode = "usd")
        val incompleteEur = liability("l-eur-inc", "EUR Incomplete", 50_000L, aprBps = null, minPaymentPaise = null, currencyCode = "EUR")

        val inrComparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(inrLoan, usdLoan, incompleteEur),
                extraMonthlyPaymentPaise = 50_000L,
                referenceTimeMillis = now,
                currencyCode = "INR",
            )
        assertEquals("INR", inrComparison.currencyCode)
        assertEquals("INR", inrComparison.avalanche.currencyCode)
        assertEquals("INR", inrComparison.snowball.currencyCode)
        assertEquals(listOf("l-inr"), inrComparison.simulatedAccounts.map { it.accountId })
        assertEquals(5_000_000L, inrComparison.avalanche.accountSchedules.sumOf { it.startingBalancePaise })
        assertEquals(listOf("INR"), inrComparison.avalanche.accountSchedules.map { it.currencyCode })
        assertEquals(listOf("l-eur-inc"), inrComparison.incompleteLiabilities.map { it.accountId })

        val usdComparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(inrLoan, usdLoan, incompleteEur),
                extraMonthlyPaymentPaise = 5_000L,
                referenceTimeMillis = now,
                currencyCode = "USD",
            )
        assertEquals("USD", usdComparison.currencyCode)
        assertEquals("USD", usdComparison.avalanche.currencyCode)
        assertEquals("USD", usdComparison.snowball.currencyCode)
        assertEquals(listOf("l-usd"), usdComparison.simulatedAccounts.map { it.accountId })
        assertEquals(100_000L, usdComparison.avalanche.accountSchedules.sumOf { it.startingBalancePaise })
        assertEquals(listOf("USD"), usdComparison.avalanche.accountSchedules.map { it.currencyCode })
        assertEquals(listOf("l-eur-inc"), usdComparison.incompleteLiabilities.map { it.accountId })
    }

    @Test
    fun `compareStrategies handles non-INR-only liabilities and zero-decimal JPY currency`() {
        val usdOnly = liability("l-usd", "USD Loan", 200_000L, aprBps = 1_200, minPaymentPaise = 20_000L, currencyCode = "USD")
        val usdComparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(usdOnly),
                extraMonthlyPaymentPaise = 10_000L,
                referenceTimeMillis = now,
            )
        assertEquals("USD", usdComparison.currencyCode)
        assertEquals("USD", usdComparison.avalanche.currencyCode)
        assertEquals(listOf("l-usd"), usdComparison.simulatedAccounts.map { it.accountId })
        assertEquals(listOf("USD"), usdComparison.avalanche.accountSchedules.map { it.currencyCode })

        val jpyLoan = liability("l-jpy", "Tokyo Loan", 100_000L, aprBps = 1_200, minPaymentPaise = 10_000L, currencyCode = "jpy")
        val jpyComparison =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(jpyLoan),
                extraMonthlyPaymentPaise = 5_000L,
                referenceTimeMillis = now,
                currencyCode = "JPY",
            )
        assertEquals("JPY", jpyComparison.currencyCode)
        assertEquals("JPY", jpyComparison.avalanche.currencyCode)
        assertEquals(100_000L, jpyComparison.avalanche.accountSchedules.sumOf { it.startingBalancePaise })
        assertNotNull(jpyComparison.avalanche.monthsToDebtFree)
        assertEquals(listOf("JPY"), jpyComparison.avalanche.accountSchedules.map { it.currencyCode })
        assertTrue(jpyComparison.avalanche.interestSavedVsMinimumPaise > 0L)
    }

    @Test
    fun `compareStrategies excludes INR card bill dues when simulating non-INR currency`() {
        val usdLoan = liability("l-usd", "USD Loan", 150_000L, aprBps = 1_500, minPaymentPaise = 15_000L, currencyCode = "USD")
        val cardDue =
            CardBillDueSummary(
                accountId = "card-1",
                reminderId = "rem-1",
                totalDuePaise = 500_000L,
                minimumDuePaise = 25_000L,
                dueEpochMillis = now + 86_400_000L,
                providerName = "HDFC Card",
                maskedLast4 = "4321",
            )

        val usdPlan =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(usdLoan),
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
                includeCardBills = true,
                cardBillDues = mapOf("card-1" to cardDue),
                currencyCode = "USD",
            )
        assertEquals("USD", usdPlan.currencyCode)
        assertEquals(listOf("l-usd"), usdPlan.simulatedAccounts.map { it.accountId })
        assertTrue(usdPlan.simulatedAccounts.none { it.source == DebtAccountSource.CREDIT_CARD_BILL })

        val inrCardPlan =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(usdLoan),
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
                includeCardBills = true,
                cardBillDues = mapOf("card-1" to cardDue),
                currencyCode = "INR",
            )
        assertEquals("INR", inrCardPlan.currencyCode)
        assertEquals(listOf("card_bill_card-1"), inrCardPlan.simulatedAccounts.map { it.accountId })
        assertEquals(listOf("INR"), inrCardPlan.avalanche.accountSchedules.map { it.currencyCode })
    }

    @Test
    fun `direct simulate filters mixed-currency inputs to one normalized currency`() {
        val usdInput =
            DebtPayoffAccountInput(
                accountId = "usd-1",
                name = "USD Debt",
                balancePaise = 100_000L,
                aprBps = 1_800,
                minimumMonthlyPaymentPaise = 10_000L,
                currencyCode = " usd ",
            )
        val inrInput =
            DebtPayoffAccountInput(
                accountId = "inr-1",
                name = "INR Debt",
                balancePaise = 5_000_000L,
                aprBps = 1_200,
                minimumMonthlyPaymentPaise = 250_000L,
                currencyCode = "inr",
            )

        val defaultResult =
            PassbookDebtPayoffEngine.simulate(
                accounts = listOf(usdInput, inrInput),
                strategy = DebtPayoffStrategy.AVALANCHE,
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
            )
        assertEquals("INR", defaultResult.currencyCode)
        assertEquals(5_000_000L, defaultResult.accountSchedules.sumOf { it.startingBalancePaise })
        assertEquals(listOf("inr-1"), defaultResult.accountSchedules.map { it.accountId })
        assertEquals(listOf("INR"), defaultResult.accountSchedules.map { it.currencyCode })

        val usdResult =
            PassbookDebtPayoffEngine.simulate(
                accounts = listOf(usdInput, inrInput),
                strategy = DebtPayoffStrategy.AVALANCHE,
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
                currencyCode = "usd",
            )
        assertEquals("USD", usdResult.currencyCode)
        assertEquals(100_000L, usdResult.accountSchedules.sumOf { it.startingBalancePaise })
        assertEquals(listOf("usd-1"), usdResult.accountSchedules.map { it.accountId })
        assertEquals(listOf("USD"), usdResult.accountSchedules.map { it.currencyCode })
    }

    @Test
    fun `negative amortization leaves hitMaxMonthsCap false while 600-month cap leaves hasNegativeAmortization false`() {
        val negativeAmortDebt =
            liability(
                id = "neg-only",
                name = "High APR Loan",
                balancePaise = 10_000_000L, // Rs 1,00,000
                aprBps = 3_600, // 36% APR -> Rs 3,000/month interest
                minPaymentPaise = 100_000L, // Rs 1,000/month (< interest)
            )
        val negResult =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(negativeAmortDebt),
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
            )
        assertTrue(negResult.avalanche.hasNegativeAmortization)
        assertFalse(negResult.avalanche.hitMaxMonthsCap)
        assertNull(negResult.avalanche.monthsToDebtFree)
        assertTrue("neg-only" in negResult.avalanche.negativeAmortizationAccountIds)

        val slowAmortDebt =
            liability(
                id = "cap-only",
                name = "Slow Payoff Loan",
                balancePaise = 100_000_000L, // Rs 10,00,000
                aprBps = 0,
                minPaymentPaise = 100_000L, // Rs 1,000/month -> 1,000 months
            )
        val capResult =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = listOf(slowAmortDebt),
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
            )
        assertFalse(capResult.avalanche.hasNegativeAmortization)
        assertTrue(capResult.avalanche.hitMaxMonthsCap)
        assertNull(capResult.avalanche.monthsToDebtFree)
        assertTrue(capResult.avalanche.negativeAmortizationAccountIds.isEmpty())
    }

    @Test
    fun `compareStrategies with precomputed zero-extra baselines matches fresh computation exactly`() {
        val accounts =
            listOf(
                liability("d-1", "Small Low APR", balancePaise = 2_000_000L, aprBps = 850, minPaymentPaise = 100_000L),
                liability("d-2", "Medium Mid APR", balancePaise = 4_500_000L, aprBps = 1_650, minPaymentPaise = 180_000L),
                liability("d-3", "Large High APR", balancePaise = 7_500_000L, aprBps = 2_800, minPaymentPaise = 260_000L),
            )
        val cardDues =
            mapOf(
                "card-1" to
                    CardBillDueSummary(
                        accountId = "card-1",
                        reminderId = "rem-1",
                        totalDuePaise = 1_200_000L,
                        minimumDuePaise = 80_000L,
                        dueEpochMillis = now + 86_400_000L,
                        providerName = "HDFC Card",
                        maskedLast4 = "4321",
                    ),
            )

        val zeroExtra =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = accounts,
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
                includeCardBills = true,
                cardBillDues = cardDues,
                cardBillSimulationAprBps = 3_600,
            )
        val baselines = DebtPayoffZeroExtraBaselines(snowball = zeroExtra.snowball, avalanche = zeroExtra.avalanche)

        for (extraPaise in listOf(0L, 150_000L, 500_000L, 1_200_000L)) {
            val fresh =
                PassbookDebtPayoffEngine.compareStrategies(
                    manualAccounts = accounts,
                    extraMonthlyPaymentPaise = extraPaise,
                    referenceTimeMillis = now,
                    includeCardBills = true,
                    cardBillDues = cardDues,
                    cardBillSimulationAprBps = 3_600,
                )
            val reused =
                PassbookDebtPayoffEngine.compareStrategies(
                    manualAccounts = accounts,
                    extraMonthlyPaymentPaise = extraPaise,
                    referenceTimeMillis = now,
                    includeCardBills = true,
                    cardBillDues = cardDues,
                    cardBillSimulationAprBps = 3_600,
                    zeroExtraBaselines = baselines,
                )
            assertEquals("Mismatch for extraPaise=$extraPaise", fresh, reused)
        }
    }

    @Test
    fun `applyPriorityExtraPayments returns early when startingBudget is zero or negative`() {
        val stateA =
            MutableDebtState(
                DebtPayoffAccountInput(
                    accountId = "a",
                    name = "Loan A",
                    balancePaise = 500_000L,
                    aprBps = 1_200,
                    minimumMonthlyPaymentPaise = 50_000L,
                ),
            )
        val stateB =
            MutableDebtState(
                DebtPayoffAccountInput(
                    accountId = "b",
                    name = "Loan B",
                    balancePaise = 300_000L,
                    aprBps = 2_400,
                    minimumMonthlyPaymentPaise = 30_000L,
                ),
            )

        val zeroResult =
            applyPriorityExtraPayments(
                active = listOf(stateA, stateB),
                strategy = DebtPayoffStrategy.AVALANCHE,
                startingBudget = 0L,
                month = 2,
                nextPayoffOrder = 3,
            )
        assertEquals(PaymentStepResult(remainingBudget = 0L, nextPayoffOrder = 3), zeroResult)
        assertEquals(500_000L, stateA.remainingBalancePaise)
        assertEquals(300_000L, stateB.remainingBalancePaise)
        assertEquals(0L, stateA.totalPaidPaise)
        assertEquals(0L, stateB.totalPaidPaise)
        assertNull(stateA.payoffOrder)
        assertNull(stateB.payoffOrder)

        val negativeResult =
            applyPriorityExtraPayments(
                active = listOf(stateA, stateB),
                strategy = DebtPayoffStrategy.SNOWBALL,
                startingBudget = -100L,
                month = 2,
                nextPayoffOrder = 3,
            )
        assertEquals(PaymentStepResult(remainingBudget = -100L, nextPayoffOrder = 3), negativeResult)
        assertEquals(500_000L, stateA.remainingBalancePaise)
        assertEquals(300_000L, stateB.remainingBalancePaise)
    }

    @Test
    fun `accrueMonthlyInterest allocates interest map only when recordInterestById is true`() {
        val inputA =
            DebtPayoffAccountInput(
                accountId = "a",
                name = "Loan A",
                balancePaise = 1_000_000L,
                aprBps = 1_200,
                minimumMonthlyPaymentPaise = 50_000L,
            )
        val inputB =
            DebtPayoffAccountInput(
                accountId = "b",
                name = "Loan B",
                balancePaise = 2_500_000L,
                aprBps = 2_400,
                minimumMonthlyPaymentPaise = 100_000L,
            )
        val month1States = listOf(MutableDebtState(inputA), MutableDebtState(inputB))
        val laterMonthStates = listOf(MutableDebtState(inputA), MutableDebtState(inputB))

        val recordedMap = accrueMonthlyInterest(month1States, recordInterestById = true)
        val skippedMap = accrueMonthlyInterest(laterMonthStates, recordInterestById = false)

        assertNotNull(recordedMap)
        assertEquals(
            mapOf(
                "a" to PassbookDebtPayoffEngine.computeMonthlyInterestPaise(1_000_000L, 1_200),
                "b" to PassbookDebtPayoffEngine.computeMonthlyInterestPaise(2_500_000L, 2_400),
            ),
            recordedMap,
        )
        assertNull(skippedMap)
        assertEquals(month1States[0].remainingBalancePaise, laterMonthStates[0].remainingBalancePaise)
        assertEquals(month1States[1].remainingBalancePaise, laterMonthStates[1].remainingBalancePaise)
        assertEquals(month1States[0].totalInterestPaidPaise, laterMonthStates[0].totalInterestPaidPaise)
        assertEquals(month1States[1].totalInterestPaidPaise, laterMonthStates[1].totalInterestPaidPaise)
    }

    @Test
    fun `computeMonthlyInterestPaise checked Long fast path matches BigInteger across normal and overflow boundaries`() {
        fun referenceBigInteger(
            balancePaise: Long,
            aprBps: Int,
        ): Long {
            if (balancePaise <= 0L || aprBps <= 0) return 0L
            return BigInteger
                .valueOf(balancePaise)
                .multiply(BigInteger.valueOf(aprBps.toLong()))
                .add(BigInteger.valueOf(60_000L))
                .divide(BigInteger.valueOf(120_000L))
                .toLong()
        }

        val balances =
            listOf(
                -100L,
                0L,
                1L,
                59L,
                60L,
                100L,
                12_345_678L,
                1_000_000_000_000L,
                PassbookDebtPayoffEngine.FAST_PATH_MAX_BALANCE_PAISE,
                PassbookDebtPayoffEngine.FAST_PATH_MAX_BALANCE_PAISE + 1L,
                Long.MAX_VALUE / 10_000L,
                Long.MAX_VALUE / 2L,
                Long.MAX_VALUE,
            )
        val aprs = listOf(-10, 0, 1, 750, 1_250, 3_600, 9_999, 10_000, 12_000)

        for (balance in balances) {
            for (apr in aprs) {
                assertEquals(
                    "Parity mismatch for balance=$balance aprBps=$apr",
                    referenceBigInteger(balance, apr),
                    PassbookDebtPayoffEngine.computeMonthlyInterestPaise(balance, apr),
                )
            }
        }
    }

    @Test
    fun `baseline reuse matches fresh comparison across 100 multi-debt 600-month extra-payment updates`() {
        val longHorizonDebts =
            listOf(
                liability("d-1", "Home Loan", balancePaise = 80_000_000L, aprBps = 850, minPaymentPaise = 600_000L),
                liability("d-2", "Car Loan", balancePaise = 30_000_000L, aprBps = 1_100, minPaymentPaise = 300_000L),
                liability("d-3", "Personal Loan", balancePaise = 25_000_000L, aprBps = 1_800, minPaymentPaise = 400_000L),
                liability("d-4", "Credit Line", balancePaise = 15_000_000L, aprBps = 2_400, minPaymentPaise = 320_000L),
            )
        val zeroExtra =
            PassbookDebtPayoffEngine.compareStrategies(
                manualAccounts = longHorizonDebts,
                extraMonthlyPaymentPaise = 0L,
                referenceTimeMillis = now,
            )
        val baselines = DebtPayoffZeroExtraBaselines(snowball = zeroExtra.snowball, avalanche = zeroExtra.avalanche)

        val freshStartNanos = System.nanoTime()
        val freshResults =
            (1..100).map { step ->
                PassbookDebtPayoffEngine.compareStrategies(
                    manualAccounts = longHorizonDebts,
                    extraMonthlyPaymentPaise = step * 10_000L,
                    referenceTimeMillis = now,
                )
            }
        val freshElapsedNanos = System.nanoTime() - freshStartNanos

        val reusedStartNanos = System.nanoTime()
        val reusedResults =
            (1..100).map { step ->
                PassbookDebtPayoffEngine.compareStrategies(
                    manualAccounts = longHorizonDebts,
                    extraMonthlyPaymentPaise = step * 10_000L,
                    referenceTimeMillis = now,
                    zeroExtraBaselines = baselines,
                )
            }
        val reusedElapsedNanos = System.nanoTime() - reusedStartNanos

        assertEquals(freshResults, reusedResults)
        assertTrue(
            "Expected positive benchmark timings (fresh=${freshElapsedNanos}ns, reused=${reusedElapsedNanos}ns)",
            freshElapsedNanos > 0L && reusedElapsedNanos > 0L,
        )
    }
}
