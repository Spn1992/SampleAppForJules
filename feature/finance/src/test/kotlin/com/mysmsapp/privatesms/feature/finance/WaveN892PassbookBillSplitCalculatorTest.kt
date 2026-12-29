package com.mysmsapp.privatesms.feature.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN892PassbookBillSplitCalculatorTest {
    @Test
    fun `equal split divides evenly when divisible and conserves minor units when remainder exists`() {
        val even =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 120_000L, // ₹1,200.00 across 4 people
                mode = PassbookSplitMode.EQUAL,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You"),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav"),
                        PassbookSplitParticipantInput(id = "p2", name = "Diya"),
                        PassbookSplitParticipantInput(id = "p3", name = "Kabir"),
                    ),
            )
        assertTrue(even is PassbookSplitCalculationResult.Valid)
        even as PassbookSplitCalculationResult.Valid
        assertEquals(30_000L, even.selfSharePaise)
        assertEquals(listOf(30_000L, 30_000L, 30_000L, 30_000L), even.allocations.map { it.amountPaise })
        assertEquals(120_000L, even.allocations.sumOf { it.amountPaise })

        // ₹100.00 (10_000 paise) / 3 = 3334, 3333, 3333
        val uneven =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 10_000L,
                mode = PassbookSplitMode.EQUAL,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You"),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav"),
                        PassbookSplitParticipantInput(id = "p2", name = "Diya"),
                    ),
            )
        assertTrue(uneven is PassbookSplitCalculationResult.Valid)
        uneven as PassbookSplitCalculationResult.Valid
        assertEquals(listOf(3_334L, 3_333L, 3_333L), uneven.allocations.map { it.amountPaise })
        assertEquals(10_000L, uneven.allocations.sumOf { it.amountPaise })

        // ₹1,000.00 (100_000 paise) / 7 -> 14286 x 5, 14285 x 2
        val sevenWay =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 100_000L,
                mode = PassbookSplitMode.EQUAL,
                participants =
                    buildList {
                        add(PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You"))
                        repeat(6) { idx ->
                            add(PassbookSplitParticipantInput(id = "p$idx", name = "Friend $idx"))
                        }
                    },
            )
        assertTrue(sevenWay is PassbookSplitCalculationResult.Valid)
        sevenWay as PassbookSplitCalculationResult.Valid
        assertEquals(100_000L, sevenWay.allocations.sumOf { it.amountPaise })
        assertEquals(listOf(14_286L, 14_286L, 14_286L, 14_286L, 14_286L, 14_285L, 14_285L), sevenWay.allocations.map { it.amountPaise })
    }

    @Test
    fun `exact split validates sum, supports zero self share, and reports signed mismatch`() {
        val valid =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 150_000L,
                mode = PassbookSplitMode.EXACT,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You", exactAmountPaise = 0L),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav", exactAmountPaise = 90_000L),
                        PassbookSplitParticipantInput(id = "p2", name = "Diya", exactAmountPaise = 60_000L),
                    ),
            )
        assertTrue(valid is PassbookSplitCalculationResult.Valid)
        valid as PassbookSplitCalculationResult.Valid
        assertEquals(0L, valid.selfSharePaise)
        assertEquals(150_000L, valid.counterpartyTotalPaise)

        val underAllocated =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 150_000L,
                mode = PassbookSplitMode.EXACT,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You", exactAmountPaise = 40_000L),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav", exactAmountPaise = 50_000L),
                        PassbookSplitParticipantInput(id = "p2", name = "Diya", exactAmountPaise = 50_000L),
                    ),
            )
        assertTrue(underAllocated is PassbookSplitCalculationResult.Invalid)
        underAllocated as PassbookSplitCalculationResult.Invalid
        assertEquals(PassbookSplitValidationError.EXACT_SUM_MISMATCH, underAllocated.error)
        assertEquals(-10_000L, underAllocated.differencePaise)

        val overAllocated =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 150_000L,
                mode = PassbookSplitMode.EXACT,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You", exactAmountPaise = 60_000L),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav", exactAmountPaise = 100_000L),
                    ),
            )
        assertTrue(overAllocated is PassbookSplitCalculationResult.Invalid)
        overAllocated as PassbookSplitCalculationResult.Invalid
        assertEquals(PassbookSplitValidationError.EXACT_SUM_MISMATCH, overAllocated.error)
        assertEquals(10_000L, overAllocated.differencePaise)
    }

    @Test
    fun `percentage split enforces 100 percent total and conserves paise deterministically`() {
        val result =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 10_001L, // ₹100.01
                mode = PassbookSplitMode.PERCENTAGE,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You", percentageBasisPoints = 3_334L),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav", percentageBasisPoints = 3_333L),
                        PassbookSplitParticipantInput(id = "p2", name = "Diya", percentageBasisPoints = 3_333L),
                    ),
            )
        assertTrue(result is PassbookSplitCalculationResult.Valid)
        result as PassbookSplitCalculationResult.Valid
        assertEquals(10_001L, result.allocations.sumOf { it.amountPaise })
        assertEquals(listOf(3_335L, 3_333L, 3_333L), result.allocations.map { it.amountPaise })

        val mismatch =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 10_000L,
                mode = PassbookSplitMode.PERCENTAGE,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You", percentageBasisPoints = 5_000L),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav", percentageBasisPoints = 4_500L),
                    ),
            )
        assertTrue(mismatch is PassbookSplitCalculationResult.Invalid)
        mismatch as PassbookSplitCalculationResult.Invalid
        assertEquals(PassbookSplitValidationError.PERCENTAGE_SUM_MISMATCH, mismatch.error)
        assertEquals(-500L, mismatch.differenceBasisPoints)

        assertEquals(3_333L, PassbookBillSplitCalculator.parsePercentageToBasisPoints("33.33%"))
        assertEquals("33.33", PassbookBillSplitCalculator.formatBasisPointsAsPercentage(3_333L))
        assertEquals("50", PassbookBillSplitCalculator.formatBasisPointsAsPercentage(5_000L))
    }

    @Test
    fun `shares split supports integer and fractional weights with Hamilton largest remainder`() {
        val result =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 100_000L, // ₹1,000.00 in 1:2:3 ratio
                mode = PassbookSplitMode.SHARES,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You", shareWeightUnits = 100L),
                        PassbookSplitParticipantInput(id = "p1", name = "Aarav", shareWeightUnits = 200L),
                        PassbookSplitParticipantInput(id = "p2", name = "Diya", shareWeightUnits = 300L),
                    ),
            )
        assertTrue(result is PassbookSplitCalculationResult.Valid)
        result as PassbookSplitCalculationResult.Valid
        assertEquals(100_000L, result.allocations.sumOf { it.amountPaise })
        // 1/6 = 16666.666..., 2/6 = 33333.333..., 3/6 = 50000.0 -> largest remainder goes to index 0
        assertEquals(listOf(16_667L, 33_333L, 50_000L), result.allocations.map { it.amountPaise })

        // Decimal share weights 1.5 : 1 : 0.5 (sum = 3.0)
        val fractional =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 90_000L,
                mode = PassbookSplitMode.SHARES,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(
                            id = "self",
                            isSelf = true,
                            name = "You",
                            shareWeightUnits = PassbookBillSplitCalculator.parseShareWeightToUnits("1.5"),
                        ),
                        PassbookSplitParticipantInput(
                            id = "p1",
                            name = "Aarav",
                            shareWeightUnits = PassbookBillSplitCalculator.parseShareWeightToUnits("1"),
                        ),
                        PassbookSplitParticipantInput(
                            id = "p2",
                            name = "Diya",
                            shareWeightUnits = PassbookBillSplitCalculator.parseShareWeightToUnits("0.5"),
                        ),
                    ),
            )
        assertTrue(fractional is PassbookSplitCalculationResult.Valid)
        fractional as PassbookSplitCalculationResult.Valid
        assertEquals(listOf(45_000L, 30_000L, 15_000L), fractional.allocations.map { it.amountPaise })
        assertEquals("1.5", PassbookBillSplitCalculator.formatShareUnits(150L))
    }

    @Test
    fun `calculator rejects empty, duplicate, and missing counterparties`() {
        val noCounterparties =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 10_000L,
                mode = PassbookSplitMode.EQUAL,
                participants = listOf(PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You")),
            )
        assertEquals(
            PassbookSplitValidationError.NO_COUNTERPARTIES,
            (noCounterparties as PassbookSplitCalculationResult.Invalid).error,
        )

        val emptyName =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 10_000L,
                mode = PassbookSplitMode.EQUAL,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You"),
                        PassbookSplitParticipantInput(id = "p1", name = "   "),
                    ),
            )
        assertEquals(
            PassbookSplitValidationError.EMPTY_COUNTERPARTY_NAME,
            (emptyName as PassbookSplitCalculationResult.Invalid).error,
        )

        val duplicate =
            PassbookBillSplitCalculator.calculate(
                totalAmountPaise = 10_000L,
                mode = PassbookSplitMode.EQUAL,
                participants =
                    listOf(
                        PassbookSplitParticipantInput(id = "self", isSelf = true, name = "You"),
                        PassbookSplitParticipantInput(id = "p1", name = "Rahul  Sharma"),
                        PassbookSplitParticipantInput(id = "p2", name = "rahul sharma"),
                    ),
            )
        assertEquals(
            PassbookSplitValidationError.DUPLICATE_COUNTERPARTY,
            (duplicate as PassbookSplitCalculationResult.Invalid).error,
        )
    }

    @Test
    fun `derivePercentagesBasisPoints and deriveShareWeightsUnits restore saved splits cleanly`() {
        val bps =
            PassbookBillSplitCalculator.derivePercentagesBasisPoints(
                totalAmountPaise = 120_000L,
                amountsPaise = listOf(30_000L, 30_000L, 30_000L, 30_000L),
            )
        assertEquals(listOf(2_500L, 2_500L, 2_500L, 2_500L), bps)
        assertEquals(10_000L, bps.sum())

        val shares = PassbookBillSplitCalculator.deriveShareWeightsUnits(listOf(20_000L, 40_000L, 60_000L))
        assertEquals(listOf(100L, 200L, 300L), shares)
    }

    @Test
    fun `evaluateLedger groups multiple IOUs per sourceTransactionId without overwriting`() {
        val entries =
            listOf(
                PassbookIouEntry(
                    iouId = "iou-1",
                    counterpartyName = "Aarav",
                    normalizedCounterpartyKey = "aarav",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 30_000L,
                    sourceTransactionId = "TXN-DINNER-1",
                    splitGroupId = "split-dinner-1",
                    splitMode = PassbookSplitMode.EQUAL,
                    updatedAtEpochMillis = 1_000L,
                ),
                PassbookIouEntry(
                    iouId = "iou-2",
                    counterpartyName = "Diya",
                    normalizedCounterpartyKey = "diya",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 30_000L,
                    sourceTransactionId = "TXN-DINNER-1",
                    splitGroupId = "split-dinner-1",
                    splitMode = PassbookSplitMode.EQUAL,
                    updatedAtEpochMillis = 1_001L,
                ),
                PassbookIouEntry(
                    iouId = "iou-3",
                    counterpartyName = "Kabir",
                    normalizedCounterpartyKey = "kabir",
                    direction = PassbookIouDirection.LENT,
                    principalAmountPaise = 30_000L,
                    sourceTransactionId = "TXN-DINNER-1",
                    splitGroupId = "split-dinner-1",
                    splitMode = PassbookSplitMode.EQUAL,
                    updatedAtEpochMillis = 1_002L,
                ),
            )
        val settlements =
            listOf(
                PassbookIouSettlementLink(
                    settlementId = "s-1",
                    iouId = "iou-2",
                    amountPaise = 30_000L,
                    settledAtEpochMillis = 2_000L,
                ),
            )

        val summary = PassbookIouCalculator.evaluateLedger(entries, settlements)
        val linked = summary.entriesBySourceTransactionId["TXN-DINNER-1"].orEmpty()
        assertEquals(3, linked.size)
        assertEquals(setOf("Aarav", "Diya", "Kabir"), linked.map { it.entry.counterpartyName }.toSet())
        assertEquals(60_000L, summary.totalOwedToUserPaise)
        assertEquals(2, summary.openCounterpartyCount)
        assertEquals(1, summary.settledCounterpartyCount)
        assertEquals(PassbookIouStatus.SETTLED, linked.first { it.entry.iouId == "iou-2" }.effectiveStatus)
        assertEquals(30_000L, linked.first { it.entry.iouId == "iou-1" }.remainingPaise)
    }

    @Test
    fun `calculateAmountsIgnoringNames computes equal, exact, percentage, and shares allocations with blank names`() {
        val blankParticipants =
            listOf(
                PassbookSplitParticipantInput(
                    id = "self",
                    isSelf = true,
                    name = "You",
                    exactAmountPaise = 20_000L,
                    percentageBasisPoints = 2_000L,
                    shareWeightUnits = 100L,
                ),
                PassbookSplitParticipantInput(
                    id = "p1",
                    name = "",
                    exactAmountPaise = 40_000L,
                    percentageBasisPoints = 3_000L,
                    shareWeightUnits = 200L,
                ),
                PassbookSplitParticipantInput(
                    id = "p2",
                    name = "   ",
                    exactAmountPaise = 60_000L,
                    percentageBasisPoints = 5_000L,
                    shareWeightUnits = 300L,
                ),
            )

        assertEquals(
            listOf(40_000L, 40_000L, 40_000L),
            PassbookBillSplitCalculator.calculateAmountsIgnoringNames(120_000L, PassbookSplitMode.EQUAL, blankParticipants),
        )
        assertEquals(
            listOf(20_000L, 40_000L, 60_000L),
            PassbookBillSplitCalculator.calculateAmountsIgnoringNames(120_000L, PassbookSplitMode.EXACT, blankParticipants),
        )
        assertEquals(
            listOf(24_000L, 36_000L, 60_000L),
            PassbookBillSplitCalculator.calculateAmountsIgnoringNames(120_000L, PassbookSplitMode.PERCENTAGE, blankParticipants),
        )
        assertEquals(
            listOf(20_000L, 40_000L, 60_000L),
            PassbookBillSplitCalculator.calculateAmountsIgnoringNames(120_000L, PassbookSplitMode.SHARES, blankParticipants),
        )
    }

    @Test
    fun `reconcileCategorySplitsForEffectiveSpend rescales proportionally with refunds and clears invalid targets`() {
        val food = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING)
        val shopping = PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING)
        val travel = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL)

        val initial =
            listOf(
                TransactionCategorySplit(categoryKey = food, amountPaise = 70_000L, note = "Dinner"),
                TransactionCategorySplit(categoryKey = shopping, amountPaise = 30_000L, note = "Drinks"),
            )

        // Effective spend drops from ₹1,000 to ₹333.33 (33_333 paise) -> exact Hamilton rounding.
        val rescaled = reconcileCategorySplitsForEffectiveSpend(initial, 33_333L)
        assertEquals(PassbookCategorySplitReconciliationStatus.RESCALED, rescaled.status)
        assertEquals(33_333L, rescaled.categorySplits.sumOf { it.amountPaise })
        assertEquals(listOf(23_333L, 10_000L), rescaled.categorySplits.map { it.amountPaise })
        assertEquals(listOf("Dinner", "Drinks"), rescaled.categorySplits.map { it.note })

        // Refund-adjusted spend: ₹1,200 debit, ₹600 personal share, ₹200 refund -> ₹400 effective spend.
        val refundAdjustedTarget =
            computeTargetEffectiveSpendPaise(
                transactionAmountPaise = 120_000L,
                excludedFromSpend = false,
                personalSharePaise = 60_000L,
                linkedRefundPaise = 20_000L,
            )
        assertEquals(40_000L, refundAdjustedTarget)
        val refundRescaled = reconcileCategorySplitsForEffectiveSpend(initial, refundAdjustedTarget)
        assertEquals(PassbookCategorySplitReconciliationStatus.RESCALED, refundRescaled.status)
        assertEquals(listOf(28_000L, 12_000L), refundRescaled.categorySplits.map { it.amountPaise })

        // Small target (1 paise) or excluded (0 paise) cannot hold 2 positive legs -> cleared cleanly.
        val clearedSmall = reconcileCategorySplitsForEffectiveSpend(initial, 1L)
        assertEquals(PassbookCategorySplitReconciliationStatus.CLEARED, clearedSmall.status)
        assertTrue(clearedSmall.categorySplits.isEmpty())

        val clearedZero = reconcileCategorySplitsForEffectiveSpend(initial, 0L)
        assertEquals(PassbookCategorySplitReconciliationStatus.CLEARED, clearedZero.status)
        assertTrue(clearedZero.categorySplits.isEmpty())

        // Extreme ratio where only 1 leg remains positive -> cleared cleanly.
        val skewed =
            listOf(
                TransactionCategorySplit(categoryKey = food, amountPaise = 99_999L),
                TransactionCategorySplit(categoryKey = travel, amountPaise = 1L),
            )
        val clearedSkewed = reconcileCategorySplitsForEffectiveSpend(skewed, 2L)
        assertEquals(PassbookCategorySplitReconciliationStatus.CLEARED, clearedSkewed.status)
        assertTrue(clearedSkewed.categorySplits.isEmpty())
    }
}
