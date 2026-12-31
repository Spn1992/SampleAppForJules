package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class PassbookRunningBalanceHistoryUnitTest {
    private val referenceTimeMillis = 1_770_000_000_000L

    @Test
    fun resolvePostTransactionBalance_prefersReportedBalanceForBankAndAvailableLimitForCards() {
        val bankTxn =
            sampleTransaction(
                id = "bank-1",
                accountId = "hdfc-1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                reportedBalanceAfterPaise = 4_500_000L,
            )
        val cardTxn =
            sampleTransaction(
                id = "card-1",
                accountId = "icici-9876",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                reportedBalanceAfterPaise = null,
            ).copy(availableLimitAfterPaise = 8_250_000L)
        val missingTxn =
            sampleTransaction(
                id = "bank-missing",
                accountId = "hdfc-1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                reportedBalanceAfterPaise = null,
            )

        val bankResolved = resolvePostTransactionBalance(bankTxn)
        assertEquals(PostTransactionBalanceKind.REPORTED_BALANCE, bankResolved?.kind)
        assertEquals(4_500_000L, bankResolved?.amountPaise)

        val cardResolved = resolvePostTransactionBalance(cardTxn)
        assertEquals(PostTransactionBalanceKind.AVAILABLE_CREDIT_LIMIT, cardResolved?.kind)
        assertEquals(8_250_000L, cardResolved?.amountPaise)

        assertNull(resolvePostTransactionBalance(missingTxn))
    }

    @Test
    fun buildHistory_sortsChronologicallyComputesDeltasAndSkipsMissingOrNonSettledRows() {
        val account = sampleBankAccount("hdfc-1234")
        val transactions = buildMixedHistoryFixtures(account.accountId)

        val history =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = transactions,
                range = AccountBalanceHistoryRange.DAYS_30,
                referenceTimeMillis = referenceTimeMillis,
            )

        assertFalse(history.isEmpty)
        assertEquals(listOf("txn-oldest", "txn-middle", "txn-newest"), history.checkpoints.map { it.transactionId })
        assertNull(history.checkpoints[0].deltaFromPreviousPaise)
        assertEquals(-400_000L, history.checkpoints[1].deltaFromPreviousPaise)
        assertEquals(-400_000L, history.checkpoints[2].deltaFromPreviousPaise)
        assertEquals(4_200_000L, history.latestBalancePaise)
        assertEquals(-800_000L, history.periodDeltaPaise)
        assertEquals(4_200_000L, history.minBalancePaise)
        assertEquals(5_000_000L, history.maxBalancePaise)
        assertEquals(3, history.totalAccountCheckpointCount)
    }

    private fun buildMixedHistoryFixtures(accountId: String): List<FinancialTransaction> =
        listOf(
            sampleTransaction(
                id = "txn-newest",
                accountId = accountId,
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(2),
                reportedBalanceAfterPaise = 4_200_000L,
            ),
            sampleTransaction(
                id = "txn-missing-balance",
                accountId = accountId,
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(5),
                reportedBalanceAfterPaise = null,
            ),
            sampleTransaction(
                id = "txn-upcoming-mandate",
                accountId = accountId,
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(3),
                reportedBalanceAfterPaise = 9_999_999L,
            ).copy(state = FinancialTransactionState.UPCOMING_MANDATE),
            sampleTransaction(
                id = "txn-other-account",
                accountId = "sbi-5555",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(1),
                reportedBalanceAfterPaise = 1_111_111L,
            ),
            sampleTransaction(
                id = "txn-oldest",
                accountId = accountId,
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(10),
                reportedBalanceAfterPaise = 5_000_000L,
            ),
            sampleTransaction(
                id = "txn-middle",
                accountId = accountId,
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(6),
                reportedBalanceAfterPaise = 4_600_000L,
            ),
            // Duplicate row should be deduplicated by id
            sampleTransaction(
                id = "txn-middle",
                accountId = accountId,
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(6),
                reportedBalanceAfterPaise = 4_600_000L,
            ),
        )

    @Test
    fun buildHistory_applies30d90dAndAllTimeRangeWindowsAccurately() {
        val account = sampleBankAccount("hdfc-1234")
        val transactions =
            listOf(
                sampleTransaction(
                    id = "txn-10d",
                    accountId = account.accountId,
                    occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(10),
                    reportedBalanceAfterPaise = 3_000_000L,
                ),
                sampleTransaction(
                    id = "txn-55d",
                    accountId = account.accountId,
                    occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(55),
                    reportedBalanceAfterPaise = 4_000_000L,
                ),
                sampleTransaction(
                    id = "txn-150d",
                    accountId = account.accountId,
                    occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(150),
                    reportedBalanceAfterPaise = 5_000_000L,
                ),
            )

        val history30 =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = transactions,
                range = AccountBalanceHistoryRange.DAYS_30,
                referenceTimeMillis = referenceTimeMillis,
            )
        assertEquals(listOf("txn-10d"), history30.checkpoints.map { it.transactionId })
        assertNull(history30.periodDeltaPaise)
        assertEquals(3, history30.totalAccountCheckpointCount)

        val history90 =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = transactions,
                range = AccountBalanceHistoryRange.DAYS_90,
                referenceTimeMillis = referenceTimeMillis,
            )
        assertEquals(listOf("txn-55d", "txn-10d"), history90.checkpoints.map { it.transactionId })
        assertEquals(-1_000_000L, history90.periodDeltaPaise)

        val historyAll =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = transactions,
                range = AccountBalanceHistoryRange.ALL_TIME,
                referenceTimeMillis = referenceTimeMillis,
            )
        assertEquals(listOf("txn-150d", "txn-55d", "txn-10d"), historyAll.checkpoints.map { it.transactionId })
        assertEquals(-2_000_000L, historyAll.periodDeltaPaise)
    }

    @Test
    fun buildHistory_returnsEmptySummaryWithoutFabricatingWhenNoReportedBalancesExist() {
        val account = sampleBankAccount("hdfc-1234")
        val transactions =
            listOf(
                sampleTransaction(
                    id = "txn-no-bal-1",
                    accountId = account.accountId,
                    occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(2),
                    reportedBalanceAfterPaise = null,
                ),
                sampleTransaction(
                    id = "txn-no-bal-2",
                    accountId = account.accountId,
                    occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(4),
                    reportedBalanceAfterPaise = null,
                ),
            )

        val history =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = transactions,
                range = AccountBalanceHistoryRange.ALL_TIME,
                referenceTimeMillis = referenceTimeMillis,
            )

        assertTrue(history.isEmpty)
        assertEquals(0, history.totalAccountCheckpointCount)
        assertNull(history.latestBalancePaise)
        assertNull(history.periodDeltaPaise)
        assertNull(history.minBalancePaise)
        assertNull(history.maxBalancePaise)
    }

    @Test
    fun resolveChartTapCheckpointIndex_mapsTapCoordinatesToNearestPoint() {
        assertEquals(0, resolveChartTapCheckpointIndex(tapX = 0f, canvasWidth = 300f, checkpointCount = 3))
        assertEquals(1, resolveChartTapCheckpointIndex(tapX = 148f, canvasWidth = 300f, checkpointCount = 3))
        assertEquals(2, resolveChartTapCheckpointIndex(tapX = 295f, canvasWidth = 300f, checkpointCount = 3))
        assertEquals(0, resolveChartTapCheckpointIndex(tapX = 120f, canvasWidth = 300f, checkpointCount = 1))
    }

    @Test
    fun resolveChartTapCheckpointIndex_respectsHorizontalPaddingAndInsetBoundaries() {
        val canvasWidth = 300f
        val paddingPx = 36f
        val checkpointCount = 5
        val plotWidth = (canvasWidth - paddingPx * 2f).coerceAtLeast(1f)
        val expectedPointsX =
            (0 until checkpointCount).map { index ->
                paddingPx + (plotWidth * index.toFloat() / (checkpointCount - 1).toFloat())
            }

        // Taps inside the left and right 12 dp insets resolve to the first and last checkpoints.
        assertEquals(0, resolveChartTapCheckpointIndex(0f, canvasWidth, checkpointCount, paddingPx))
        assertEquals(0, resolveChartTapCheckpointIndex(18f, canvasWidth, checkpointCount, paddingPx))
        assertEquals(0, resolveChartTapCheckpointIndex(35f, canvasWidth, checkpointCount, paddingPx))
        assertEquals(4, resolveChartTapCheckpointIndex(265f, canvasWidth, checkpointCount, paddingPx))
        assertEquals(4, resolveChartTapCheckpointIndex(300f, canvasWidth, checkpointCount, paddingPx))

        // Taps at each plotted point x-coordinate and near the inset-shifted midpoint match geometry.
        expectedPointsX.forEachIndexed { index, pointX ->
            assertEquals(index, resolveChartTapCheckpointIndex(pointX, canvasWidth, checkpointCount, paddingPx))
        }
        assertEquals(0, resolveChartTapCheckpointIndex(64f, canvasWidth, checkpointCount, paddingPx))
        assertEquals(1, resolveChartTapCheckpointIndex(65f, canvasWidth, checkpointCount, paddingPx))
    }

    @Test
    fun buildHistory_resolvesNormalizedCurrencyCodeFromCheckpointsAndDefaultsToInr() {
        val account = sampleBankAccount("chase-4444")
        val oldUsdTxn =
            sampleTransaction(
                id = "txn-usd-old",
                accountId = account.accountId,
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(60),
                reportedBalanceAfterPaise = 120_000L,
            ).copy(currencyCode = " usd ")

        val emptyWindowHistory =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = listOf(oldUsdTxn),
                range = AccountBalanceHistoryRange.DAYS_30,
                referenceTimeMillis = referenceTimeMillis,
            )
        assertTrue(emptyWindowHistory.isEmpty)
        assertEquals("USD", emptyWindowHistory.currencyCode)

        val allTimeHistory =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = listOf(oldUsdTxn),
                range = AccountBalanceHistoryRange.ALL_TIME,
                referenceTimeMillis = referenceTimeMillis,
            )
        assertEquals("USD", allTimeHistory.currencyCode)

        val noCheckpointsHistory =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = emptyList(),
                range = AccountBalanceHistoryRange.ALL_TIME,
                referenceTimeMillis = referenceTimeMillis,
            )
        assertEquals("INR", noCheckpointsHistory.currencyCode)
    }

    private fun sampleBankAccount(accountId: String): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC Bank",
            displayName = "HDFC Savings",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 4_200_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = referenceTimeMillis,
            lastSmsId = "sms-last",
        )

    private fun sampleTransaction(
        id: String,
        accountId: String,
        accountKind: AccountKind = AccountKind.BANK_ACCOUNT,
        occurredAtEpochMillis: Long = referenceTimeMillis,
        reportedBalanceAfterPaise: Long? = null,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = if (accountKind.isCreditCard) "ICICI Bank" else "HDFC Bank",
            accountKind = accountKind,
            last4 = if (accountKind.isCreditCard) "9876" else "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "MERCHANT $id",
            merchantNormalized = "merchant-$id",
            merchantDisplayName = "Merchant $id",
            amountPaise = 50_000L,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = if (accountKind.isCreditCard) PaymentRail.RUPAY_CREDIT_UPI else PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = reportedBalanceAfterPaise,
            availableLimitAfterPaise = null,
        )
}
