package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class PassbookLiquidPositionSummaryTest {
    private fun utcEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, 12, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    private fun account(
        id: String,
        kind: AccountKind,
        last4: String,
        reportedBalancePaise: Long?,
        lastSmsTimestampMillis: Long,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = id,
            institution = "Test Bank",
            displayName = "Test Bank ··$last4",
            accountKind = kind,
            last4 = last4,
            reportedBalancePaise = reportedBalancePaise,
            availableCreditLimitPaise = if (kind.isCreditCard) 10_000_000L else null,
            lastSmsTimestampMillis = lastSmsTimestampMillis,
            lastSmsId = "sms_$id",
        )

    private fun cardDue(
        accountId: String,
        totalDuePaise: Long?,
        last4: String,
    ): CardBillDueSummary =
        CardBillDueSummary(
            accountId = accountId,
            reminderId = "rem_$accountId",
            totalDuePaise = totalDuePaise,
            dueEpochMillis = utcEpoch(2026, 12, 10),
            providerName = "HDFC Card",
            maskedLast4 = last4,
        )

    private fun emptySummary(accounts: List<FinancialAccountRef>): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = accounts,
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = emptyList(),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    @Test
    fun aggregatesMixedBanksWalletsAndCardDuesWithOldestBalanceTimestamp() {
        val oldestTs = utcEpoch(2026, 11, 18)
        val accounts =
            listOf(
                account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 4_085_100L, utcEpoch(2026, 11, 28)),
                account("bank_sbi", AccountKind.BANK_ACCOUNT, "7788", 1_500_000L, oldestTs),
                account("wallet_paytm", AccountKind.WALLET, "1122", 250_000L, utcEpoch(2026, 11, 25)),
                account("card_hdfc", AccountKind.CREDIT_CARD, "9012", null, utcEpoch(2026, 11, 10)),
                account("card_rupay", AccountKind.RUPAY_CREDIT_CARD, "9876", null, utcEpoch(2026, 11, 12)),
            )
        val dues =
            mapOf(
                "card_hdfc" to cardDue("card_hdfc", 1_200_000L, "9012"),
                "card_rupay" to cardDue("card_rupay", 350_000L, "9876"),
            )

        val result = computeLiquidPositionSummary(accounts, emptySet(), dues)

        assertTrue(result.shouldDisplay)
        assertTrue(result.hasLiquidBalance)
        assertTrue(result.hasCardDues)
        assertEquals(5_835_100L, result.totalLiquidBalancePaise)
        assertEquals(1_550_000L, result.totalCardDuesPaise)
        assertEquals(4_285_100L, result.netLiquidPositionPaise)
        assertEquals(3, result.reportingLiquidAccountCount)
        assertEquals(3, result.totalLiquidAccountCount)
        assertEquals(2, result.reportingCardDueCount)
        assertEquals(oldestTs, result.oldestBalanceSmsTimestampMillis)
    }

    @Test
    fun skipsNullBalancesAndExcludesTheirTimestampsFromOldestDate() {
        val walletTs = utcEpoch(2026, 11, 22)
        val accounts =
            listOf(
                account("bank_null", AccountKind.BANK_ACCOUNT, "1111", null, utcEpoch(2026, 11, 1)),
                account("bank_ok", AccountKind.BANK_ACCOUNT, "2222", 3_000_000L, utcEpoch(2026, 11, 27)),
                account("wallet_ok", AccountKind.WALLET, "3333", 500_000L, walletTs),
            )

        val result = computeLiquidPositionSummary(accounts, emptySet(), emptyMap())

        assertTrue(result.shouldDisplay)
        assertEquals(3_500_000L, result.totalLiquidBalancePaise)
        assertEquals(0L, result.totalCardDuesPaise)
        assertEquals(3_500_000L, result.netLiquidPositionPaise)
        assertEquals(2, result.reportingLiquidAccountCount)
        assertEquals(3, result.totalLiquidAccountCount)
        assertEquals(walletTs, result.oldestBalanceSmsTimestampMillis)
    }

    @Test
    fun excludesHiddenAccountsFromBalancesCardDuesAndCoverageCounts() {
        val visibleTs = utcEpoch(2026, 11, 26)
        val accounts =
            listOf(
                account("bank_visible", AccountKind.BANK_ACCOUNT, "4321", 2_000_000L, visibleTs),
                account("bank_hidden", AccountKind.BANK_ACCOUNT, "5555", 9_000_000L, utcEpoch(2026, 11, 2)),
                account("card_visible", AccountKind.CREDIT_CARD, "6666", null, utcEpoch(2026, 11, 20)),
                account("card_hidden", AccountKind.RUPAY_CREDIT_CARD, "7777", null, utcEpoch(2026, 11, 19)),
            )
        val dues =
            mapOf(
                "card_visible" to cardDue("card_visible", 400_000L, "6666"),
                "card_hidden" to cardDue("card_hidden", 800_000L, "7777"),
            )

        val uiState =
            PassbookUiState(
                messages = emptyList(),
                summary = emptySummary(accounts),
                hiddenAccountIds = setOf("bank_hidden", "card_hidden"),
                cardBillDueByAccountId = dues,
            )
        val result = uiState.liquidPositionSummary

        assertTrue(result.shouldDisplay)
        assertEquals(2_000_000L, result.totalLiquidBalancePaise)
        assertEquals(400_000L, result.totalCardDuesPaise)
        assertEquals(1_600_000L, result.netLiquidPositionPaise)
        assertEquals(1, result.reportingLiquidAccountCount)
        assertEquals(1, result.totalLiquidAccountCount)
        assertEquals(1, result.reportingCardDueCount)
        assertEquals(visibleTs, result.oldestBalanceSmsTimestampMillis)
    }

    @Test
    fun computesNegativeNetLiquidPositionWhenCardDuesExceedLiquidBalance() {
        val accounts =
            listOf(
                account("bank_1", AccountKind.BANK_ACCOUNT, "1234", 500_000L, utcEpoch(2026, 11, 20)),
                account("card_1", AccountKind.CREDIT_CARD, "5678", null, utcEpoch(2026, 11, 21)),
            )
        val dues = mapOf("card_1" to cardDue("card_1", 1_200_000L, "5678"))

        val result = computeLiquidPositionSummary(accounts, emptySet(), dues)

        assertTrue(result.shouldDisplay)
        assertEquals(500_000L, result.totalLiquidBalancePaise)
        assertEquals(1_200_000L, result.totalCardDuesPaise)
        assertEquals(-700_000L, result.netLiquidPositionPaise)
    }

    @Test
    fun hidesSummaryWhenNoLiquidBalancesAndNoCardDuesExist() {
        val accounts =
            listOf(
                account("bank_null", AccountKind.BANK_ACCOUNT, "1234", null, utcEpoch(2026, 11, 20)),
                account("card_null_due", AccountKind.CREDIT_CARD, "5678", null, utcEpoch(2026, 11, 21)),
            )
        val dues = mapOf("card_null_due" to cardDue("card_null_due", null, "5678"))

        val result = computeLiquidPositionSummary(accounts, emptySet(), dues)

        assertFalse(result.shouldDisplay)
        assertNull(result.totalLiquidBalancePaise)
        assertEquals(0L, result.totalCardDuesPaise)
        assertNull(result.netLiquidPositionPaise)
        assertEquals(0, result.reportingLiquidAccountCount)
        assertEquals(1, result.totalLiquidAccountCount)
        assertNull(result.oldestBalanceSmsTimestampMillis)
    }

    @Test
    fun displaysCardDuesOnlyWhenNoLiquidAccountsReportBalance() {
        val accounts =
            listOf(
                account("bank_null", AccountKind.BANK_ACCOUNT, "1234", null, utcEpoch(2026, 11, 20)),
                account("card_due", AccountKind.CREDIT_CARD, "5678", null, utcEpoch(2026, 11, 21)),
            )
        val dues = mapOf("card_due" to cardDue("card_due", 950_000L, "5678"))

        val result = computeLiquidPositionSummary(accounts, emptySet(), dues)

        assertTrue(result.shouldDisplay)
        assertFalse(result.hasLiquidBalance)
        assertTrue(result.hasCardDues)
        assertNull(result.totalLiquidBalancePaise)
        assertEquals(950_000L, result.totalCardDuesPaise)
        assertNull(result.netLiquidPositionPaise)
        assertEquals(1, result.reportingCardDueCount)
        assertNull(result.oldestBalanceSmsTimestampMillis)
    }

    @Test
    fun treatsZeroReportedBalanceAsValidReportingAccount() {
        val ts = utcEpoch(2026, 11, 25)
        val accounts =
            listOf(
                account("wallet_zero", AccountKind.WALLET, "9999", 0L, ts),
            )

        val result = computeLiquidPositionSummary(accounts, emptySet(), emptyMap())

        assertTrue(result.shouldDisplay)
        assertEquals(0L, result.totalLiquidBalancePaise)
        assertEquals(0L, result.netLiquidPositionPaise)
        assertEquals(1, result.reportingLiquidAccountCount)
        assertEquals(ts, result.oldestBalanceSmsTimestampMillis)
    }

    @Test
    fun excludesNonInrSmsBalancesFromNetLiquidPosition() {
        val baseTs = utcEpoch(2026, 11, 25)
        val engine = PassbookLedgerEngine()
        val summary =
            engine.processCorpus(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "sms_inr_bank",
                            senderAddress = "AD-HDFCBK-T",
                            body = "Rs 1,000.00 debited from HDFC Bank A/c XX4321 at SWIGGY on 25-11-26. Avl Bal: INR 50,000.00.",
                            timestampEpochMillis = baseTs,
                        ),
                        PassbookSmsRecord(
                            smsId = "sms_usd_same_bank",
                            senderAddress = "AD-HDFCBK-T",
                            body = "USD 20.00 debited from HDFC Bank A/c XX4321 at OPENAI on 25-11-26. Avl Bal: USD 1,000.00.",
                            timestampEpochMillis = baseTs + 60_000L,
                        ),
                        PassbookSmsRecord(
                            smsId = "sms_eur_only_bank",
                            senderAddress = "AD-ICICIB-T",
                            body = "EUR 50.00 debited from ICICI Bank A/c XX7788 at BERLIN RAIL on 25-11-26. Avl Bal: EUR 4,200.00.",
                            timestampEpochMillis = baseTs + 120_000L,
                        ),
                    ),
                referenceTimeEpochMillis = baseTs + 180_000L,
            )

        val result = computeLiquidPositionSummary(summary.accounts, emptySet(), emptyMap())

        assertTrue(result.shouldDisplay)
        assertEquals(5_000_000L, result.totalLiquidBalancePaise)
        assertEquals(5_000_000L, result.netLiquidPositionPaise)
        assertEquals(1, result.reportingLiquidAccountCount)
        assertEquals(2, result.totalLiquidAccountCount)
        assertEquals(baseTs, result.oldestBalanceSmsTimestampMillis)
    }

    @Test
    fun uiStateLiquidPositionSummaryTracksOverdueCardBills() {
        val refTs = utcEpoch(2026, 12, 5)
        val accounts =
            listOf(
                account("bank_hdfc", AccountKind.BANK_ACCOUNT, "4321", 5_000_000L, utcEpoch(2026, 12, 4)),
                account("card_overdue", AccountKind.CREDIT_CARD, "9012", null, utcEpoch(2026, 12, 1)),
                account("card_hidden", AccountKind.CREDIT_CARD, "8888", null, utcEpoch(2026, 12, 1)),
            )
        val dues =
            mapOf(
                "card_overdue" to
                    CardBillDueSummary(
                        accountId = "card_overdue",
                        reminderId = "rem_overdue",
                        totalDuePaise = 2_000_000L,
                        dueEpochMillis = utcEpoch(2026, 12, 2),
                        providerName = "HDFC Card",
                        maskedLast4 = "9012",
                    ),
                "card_hidden" to
                    CardBillDueSummary(
                        accountId = "card_hidden",
                        reminderId = "rem_hidden",
                        totalDuePaise = 4_000_000L,
                        dueEpochMillis = utcEpoch(2026, 12, 1),
                        providerName = "Hidden Card",
                        maskedLast4 = "8888",
                    ),
            )

        val uiState =
            PassbookUiState(
                messages = emptyList(),
                summary = emptySummary(accounts),
                hiddenAccountIds = setOf("card_hidden"),
                cardBillDueByAccountId = dues,
                referenceTimeMillis = refTs,
            )
        val summary = uiState.liquidPositionSummary

        assertEquals(3_000_000L, summary.netLiquidPositionPaise)
        assertEquals(3_000_000L, summary.safeToSpend30dPaise)
        assertEquals(2_000_000L, summary.upcoming30dObligationsPaise)
        assertEquals(1, summary.upcoming30dObligationCount)
        assertEquals(2_000_000L, summary.overdueBillsPaise)
        assertEquals(1, summary.overdueBillCount)
        assertFalse(summary.hasSafeToSpendShortfall)
    }

    @Test
    fun computeLiquidPositionSummaryFlagsOverdueShortfall() {
        val shortfallSummary =
            computeLiquidPositionSummary(
                accounts = listOf(account("bank_low", AccountKind.BANK_ACCOUNT, "1111", 1_000_000L, utcEpoch(2026, 12, 4))),
                hiddenAccountIds = emptySet(),
                cardBillDueByAccountId = emptyMap(),
                upcoming30dObligationsPaise = 0L,
                upcoming30dObligationCount = 0,
                overdueBillsPaise = 1_500_000L,
                overdueBillCount = 1,
            )
        assertEquals(1_500_000L, shortfallSummary.upcoming30dObligationsPaise)
        assertEquals(1_500_000L, shortfallSummary.overdueBillsPaise)
        assertEquals(-500_000L, shortfallSummary.safeToSpend30dPaise)
        assertTrue(shortfallSummary.hasSafeToSpendShortfall)
    }
}
