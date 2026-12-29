package com.mysmsapp.privatesms.feature.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookDebtPayoffEngineTest {
    private val now = 1_796_500_000_000L

    private fun liability(
        id: String,
        name: String,
        balancePaise: Long,
        aprBps: Int?,
        minPaymentPaise: Long?,
    ): PassbookManualAccount =
        PassbookManualAccount(
            accountId = id,
            name = name,
            side = PassbookManualAccountSide.LIABILITY,
            category = PassbookManualAccountCategory.PERSONAL_LOAN,
            currentBalancePaise = balancePaise,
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
}
