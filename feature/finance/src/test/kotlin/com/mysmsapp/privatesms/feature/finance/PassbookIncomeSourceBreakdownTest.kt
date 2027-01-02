package com.mysmsapp.privatesms.feature.finance

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookIncomeSourceBreakdownTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun computeCashflowTrend_monthlyScope_ranksQualifyingIncomeSourcesAndExcludesRefunds() {
        val march2026 = YearMonth.of(2026, 3)
        val transactions =
            listOf(
                Fixtures.credit(id = "c1", merchant = "Acme Corp", amountPaise = 400_000L, date = LocalDate.of(2026, 3, 5)),
                Fixtures.credit(id = "c2", merchant = "ACME CORP", amountPaise = 200_000L, date = LocalDate.of(2026, 3, 18)),
                Fixtures
                    .credit(
                        id = "c3-fx",
                        merchant = "Global Client",
                        amountPaise = 10_000L,
                        date = LocalDate.of(2026, 3, 12),
                    ).copy(currencyCode = "USD"),
                Fixtures.credit(id = "c-refund-sms", merchant = "Amazon Refund", amountPaise = 90_000L, date = LocalDate.of(2026, 3, 14)),
                Fixtures.credit(id = "c-linked-refund", merchant = "Flipkart", amountPaise = 50_000L, date = LocalDate.of(2026, 3, 15)),
                Fixtures.credit(
                    id = "c-other-acct",
                    merchant = "Side Gig",
                    amountPaise = 300_000L,
                    accountId = "acct-2",
                    date = LocalDate.of(2026, 3, 16),
                ),
                Fixtures.credit(id = "c-feb", merchant = "Old Payer", amountPaise = 500_000L, date = LocalDate.of(2026, 2, 10)),
                Fixtures.debit(id = "d1", merchant = "Groceries", amountPaise = 120_000L, date = LocalDate.of(2026, 3, 20)),
            )

        val trend =
            PassbookAnalyticsCalculator.computeCashflowTrend(
                settledActivity = transactions,
                selectedYearMonth = march2026,
                selectedAccountId = "acct-1",
                excludedIncomeSmsIds = setOf("sms-c-refund-sms"),
                linkedRefundTransactionIds = setOf("c-linked-refund"),
                offlineFxRates = mapOf("USD" to OfflineFxRate(currencyCode = "USD", rateMicroInrPerUnit = 85_000_000L)),
            )

        assertEquals(2, trend.points.size)
        assertEquals(2, trend.incomeSources.size)
        assertEquals("globalclient", trend.incomeSources[0].merchantKey)
        assertEquals("Global Client", trend.incomeSources[0].merchantDisplayName)
        assertEquals(850_000L, trend.incomeSources[0].amountPaise)
        assertEquals(1, trend.incomeSources[0].transactionCount)
        assertEquals(59, trend.incomeSources[0].sharePercent)

        assertEquals("acmecorp", trend.incomeSources[1].merchantKey)
        assertEquals("Acme Corp", trend.incomeSources[1].merchantDisplayName)
        assertEquals(600_000L, trend.incomeSources[1].amountPaise)
        assertEquals(2, trend.incomeSources[1].transactionCount)
        assertEquals(41, trend.incomeSources[1].sharePercent)
    }

    @Test
    fun computeCashflowTrend_multiMonthPeriodBounds_aggregatesAcrossBounds() {
        val zone = ZoneId.systemDefault()
        val q1Start =
            LocalDate
                .of(2026, 1, 1)
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()
        val q1End =
            LocalDate
                .of(2026, 4, 1)
                .atStartOfDay(zone)
                .toInstant()
                .toEpochMilli()
        val transactions =
            listOf(
                Fixtures.credit(id = "q1-jan", merchant = "Employer Co", amountPaise = 500_000L, date = LocalDate.of(2026, 1, 28)),
                Fixtures.credit(id = "q1-feb", merchant = "Employer Co", amountPaise = 500_000L, date = LocalDate.of(2026, 2, 28)),
                Fixtures.credit(id = "q1-mar", merchant = "Dividends", amountPaise = 250_000L, date = LocalDate.of(2026, 3, 15)),
                Fixtures.credit(id = "q2-apr", merchant = "April Bonus", amountPaise = 900_000L, date = LocalDate.of(2026, 4, 5)),
            )

        val trend =
            PassbookAnalyticsCalculator.computeCashflowTrend(
                settledActivity = transactions,
                selectedYearMonth = null,
                selectedAccountId = null,
                periodBounds = q1Start to q1End,
            )

        assertEquals(2, trend.incomeSources.size)
        assertEquals("employerco", trend.incomeSources[0].merchantKey)
        assertEquals(1_000_000L, trend.incomeSources[0].amountPaise)
        assertEquals(2, trend.incomeSources[0].transactionCount)
        assertEquals(80, trend.incomeSources[0].sharePercent)
        assertEquals("dividends", trend.incomeSources[1].merchantKey)
        assertEquals(250_000L, trend.incomeSources[1].amountPaise)
        assertEquals(20, trend.incomeSources[1].sharePercent)
    }

    @Test
    fun computeCashflowTrend_spendOnlyPeriod_returnsEmptyIncomeSources() {
        val march2026 = YearMonth.of(2026, 3)
        val transactions =
            listOf(
                Fixtures.debit(id = "d1", merchant = "Rent", amountPaise = 250_000L, date = LocalDate.of(2026, 3, 2)),
            )

        val trend =
            PassbookAnalyticsCalculator.computeCashflowTrend(
                settledActivity = transactions,
                selectedYearMonth = march2026,
                selectedAccountId = null,
            )

        assertEquals(1, trend.points.size)
        assertTrue(trend.incomeSources.isEmpty())
    }

    @Test
    fun cashflowCard_switchesModesInvokesCallbackAndMeetsTouchTargets() {
        var clickedMerchantKey: String? = null
        val trend = Fixtures.sampleTrendWithSources()

        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = trend,
                    hideBalances = false,
                    forecast = PassbookForwardCashflowSummary.EMPTY,
                    initialMode = PassbookCashflowDisplayMode.HISTORY,
                    onIncomeSourceClick = { clickedMerchantKey = it },
                )
            }
        }

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_HISTORY).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_FORECAST).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookCashflowIncomeSourceTestTags.CASHFLOW_MODE_SOURCES)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookCashflowIncomeSourceTestTags.CASHFLOW_INCOME_SOURCES_LIST).assertIsDisplayed()
        composeRule.onNodeWithText("Acme Corp", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("2 credits", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Dividends", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("1 credit", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()

        composeRule
            .onNodeWithTag(PassbookCashflowIncomeSourceTestTags.incomeSourceRow("acme corp"))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals("acme corp", clickedMerchantKey)

        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_MODE_HISTORY).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowMonthRow("2026-03")).assertIsDisplayed()
    }

    @Test
    fun cashflowCard_sourcesMode_rendersEmptyStateWhenNoIncomeSources() {
        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = PassbookCashflowTrendSummary(),
                    hideBalances = false,
                    initialMode = PassbookCashflowDisplayMode.SOURCES,
                )
            }
        }

        composeRule.onNodeWithTag(PassbookCashflowIncomeSourceTestTags.CASHFLOW_INCOME_SOURCES_EMPTY).assertIsDisplayed()
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun cashflowCard_sourcesMode_masksAmountsAndHidesShareWhenHideBalancesEnabled() {
        val trend = Fixtures.sampleTrendWithSources()

        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(
                    trend = trend,
                    hideBalances = true,
                    initialMode = PassbookCashflowDisplayMode.SOURCES,
                    onIncomeSourceClick = {},
                )
            }
        }

        val acmeNode =
            composeRule
                .onNodeWithTag(PassbookCashflowIncomeSourceTestTags.incomeSourceRow("acme corp"))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        val descriptions =
            acmeNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        val texts =
            acmeNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .joinToString(" ") { it.text }

        assertTrue("Expected payer name in TalkBack description: $descriptions", descriptions.contains("Acme Corp"))
        assertTrue(
            "Expected hidden amount label in TalkBack description: $descriptions",
            descriptions.contains("hidden", ignoreCase = true),
        )
        assertFalse("Masked description must not expose raw amount: $descriptions", descriptions.contains("6,000"))
        assertFalse("Masked description must not expose share percent: $descriptions", descriptions.contains("75%"))
        assertFalse("Masked semantics must not leak bullet characters: $texts", texts.contains("•"))
        composeRule.onRoot().fetchSemanticsNode().assertSubtreeVoiceLabelAndToggleSemantics()
    }

    private object Fixtures {
        fun credit(
            id: String,
            merchant: String,
            amountPaise: Long,
            date: LocalDate,
            accountId: String = "acct-1",
        ): FinancialTransaction =
            FinancialTransaction(
                id = id,
                sourceSmsId = "sms-$id",
                merchantRaw = merchant,
                merchantDisplayName = merchant,
                merchantNormalized = merchant.lowercase(),
                amountPaise = amountPaise,
                currencyCode = "INR",
                direction = TransactionDirection.CREDIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = accountId,
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                paymentRail = PaymentRail.NEFT,
                occurredAtEpochMillis = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            )

        fun debit(
            id: String,
            merchant: String,
            amountPaise: Long,
            date: LocalDate,
            accountId: String = "acct-1",
        ): FinancialTransaction =
            FinancialTransaction(
                id = id,
                sourceSmsId = "sms-$id",
                merchantRaw = merchant,
                merchantDisplayName = merchant,
                merchantNormalized = merchant.lowercase(),
                amountPaise = amountPaise,
                currencyCode = "INR",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = accountId,
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                paymentRail = PaymentRail.UPI,
                occurredAtEpochMillis = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            )

        fun sampleTrendWithSources(): PassbookCashflowTrendSummary =
            PassbookCashflowTrendSummary(
                points =
                    listOf(
                        PassbookMonthlyCashflowPoint(
                            yearMonth = YearMonth.of(2026, 3),
                            monthLabel = "Mar 2026",
                            incomePaise = 800_000L,
                            spendPaise = 200_000L,
                            netCashflowPaise = 600_000L,
                            incomeCount = 3,
                            spendCount = 2,
                            isSelectedMonth = true,
                        ),
                    ),
                totalIncomePaise = 800_000L,
                totalSpendPaise = 200_000L,
                netCashflowPaise = 600_000L,
                incomeSources =
                    listOf(
                        PassbookIncomeSourceBreakdownItem(
                            merchantKey = "acme corp",
                            merchantDisplayName = "Acme Corp",
                            amountPaise = 600_000L,
                            shareFraction = 0.75f,
                            sharePercent = 75,
                            transactionCount = 2,
                        ),
                        PassbookIncomeSourceBreakdownItem(
                            merchantKey = "dividends",
                            merchantDisplayName = "Dividends",
                            amountPaise = 200_000L,
                            shareFraction = 0.25f,
                            sharePercent = 25,
                            transactionCount = 1,
                        ),
                    ),
            )
    }
}
