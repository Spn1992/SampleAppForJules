@file:Suppress("LongMethod", "LongParameterList", "LargeClass")

package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookRefundLinkingTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private val mar12Millis = ZonedDateTime.parse("2026-03-12T13:00:00+05:30").toInstant().toEpochMilli()
    private val mar14Millis = ZonedDateTime.parse("2026-03-14T19:30:00+05:30").toInstant().toEpochMilli()
    private val mar15Millis = ZonedDateTime.parse("2026-03-15T11:15:00+05:30").toInstant().toEpochMilli()
    private val mar16Millis = ZonedDateTime.parse("2026-03-16T10:00:00+05:30").toInstant().toEpochMilli()
    private val jan10Millis = ZonedDateTime.parse("2026-01-10T10:00:00+05:30").toInstant().toEpochMilli()

    @Test
    fun matchRanker_prioritizesExactRrnThenLast4MerchantWindowAndAmount() {
        val refund =
            sampleCredit(
                id = "refund-1",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar15Millis,
            )
        val exactRrnDebit =
            sampleDebit(
                id = "debit-rrn",
                merchant = "SWIGGY INSTAMART",
                amountPaise = 45_000L,
                last4 = "9999",
                rrn = "607401122334",
                occurredAt = mar14Millis,
            )
        val sameCardMerchantDebit =
            sampleDebit(
                id = "debit-merchant",
                merchant = "Swiggy",
                amountPaise = 80_000L,
                last4 = "1234",
                rrn = "607400000001",
                occurredAt = mar14Millis,
            )
        val olderSameCardDebit =
            sampleDebit(
                id = "debit-old",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                last4 = "1234",
                rrn = "607400000002",
                occurredAt = jan10Millis,
            )
        val unrelatedDebit =
            sampleDebit(
                id = "debit-other",
                merchant = "Uber India",
                amountPaise = 12_000L,
                last4 = "5678",
                rrn = "607400000003",
                occurredAt = mar14Millis,
            )

        val ranked =
            PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                refund = refund,
                allTransactions = listOf(unrelatedDebit, olderSameCardDebit, sameCardMerchantDebit, exactRrnDebit, refund),
                existingLinks = emptyList(),
            )

        assertTrue(ranked.size >= 2)
        assertEquals("debit-rrn", ranked[0].transaction.id)
        assertTrue(RefundMatchReason.EXACT_RRN in ranked[0].reasons)
        assertEquals("debit-merchant", ranked[1].transaction.id)
        assertTrue(RefundMatchReason.SAME_ACCOUNT_LAST4 in ranked[1].reasons)
        assertTrue(RefundMatchReason.MERCHANT_MATCH in ranked[1].reasons)
        assertFalse(ranked.any { it.transaction.id == "debit-old" })
        assertFalse(ranked.any { it.transaction.id == "debit-other" })
    }

    @Test
    fun goldenFixtureG34SwiggyRefund_ranksMatchingSwiggyDebitFirst() {
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-swiggy-debit",
                    senderAddress = "AD-HDFCBK",
                    body = "Rs 450.00 spent on HDFC Bank Card XX1234 at SWIGGY on 14-03-26. Ref 607401122334.",
                    timestampEpochMillis = mar14Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-g34-refund",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Your HDFC Bank Card XX1234 has been credited with INR 450.00 towards refund from SWIGGY on 15-03-26. " +
                            "Ref 607401122334.",
                    timestampEpochMillis = mar15Millis,
                ),
            )
        val summary = createSeededViewModel(smsRecords = smsRecords).uiState.value.summary
        val refund = summary.allTransactions.first { it.sourceSmsId == "sms-g34-refund" }
        val debit = summary.allTransactions.first { it.sourceSmsId == "sms-swiggy-debit" }

        assertEquals(TransactionDirection.CREDIT, refund.direction)
        assertEquals(TransactionDirection.DEBIT, debit.direction)

        val candidates =
            PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                refund = refund,
                allTransactions = summary.allTransactions,
                existingLinks = emptyList(),
            )
        assertEquals(debit.id, candidates.first().transaction.id)
        assertTrue(RefundMatchReason.EXACT_RRN in candidates.first().reasons)
        assertTrue(RefundMatchReason.SAME_ACCOUNT_LAST4 in candidates.first().reasons)
    }

    @Test
    fun creditCardRefundSms_linksToOriginalCardDebitAndOffsetsSpend() {
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-cc-amazon-debit",
                    senderAddress = "AX-HDFCBK-T",
                    body = "INR 2,500.00 spent on HDFC Credit Card XX1234 at Amazon on 14-03-26.",
                    timestampEpochMillis = mar14Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-cc-amazon-refund",
                    senderAddress = "AX-HDFCBK-T",
                    body = "Refund of Rs. 2,500.00 has been credited to your Credit Card XX1234 from Amazon.",
                    timestampEpochMillis = mar15Millis,
                ),
            )
        val viewModel = createSeededViewModel(smsRecords = smsRecords)
        val initial = viewModel.uiState.value
        val debit = initial.summary.allTransactions.first { it.sourceSmsId == "sms-cc-amazon-debit" }
        val refund = initial.summary.allTransactions.first { it.sourceSmsId == "sms-cc-amazon-refund" }

        assertEquals(FinancialTransactionState.POSTED_EXPENSE, refund.state)
        assertEquals(TransactionDirection.CREDIT, refund.direction)
        assertEquals(PaymentRail.CARD, refund.paymentRail)
        assertEquals("Amazon Refund", refund.merchantDisplayName)
        assertTrue(PassbookRefundMatchRanker.isEligibleRefundCredit(refund))
        assertEquals(250_000L, initial.activePeriodNetSpendPaise)

        val candidates =
            PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                refund = refund,
                allTransactions = initial.summary.allTransactions,
                existingLinks = emptyList(),
            )
        assertEquals(debit.id, candidates.first().transaction.id)
        assertTrue(RefundMatchReason.MERCHANT_MATCH in candidates.first().reasons)
        assertTrue(RefundMatchReason.SAME_ACCOUNT_LAST4 in candidates.first().reasons)
        assertTrue(RefundMatchReason.AMOUNT_MATCH in candidates.first().reasons)

        viewModel.linkRefund(refund.id, debit.id, 250_000L)
        ShadowLooper.idleMainLooper()
        assertEquals(0L, viewModel.uiState.value.activePeriodNetSpendPaise)
    }

    @Test
    fun refundLinking_fullPartialMultiTrancheOverRefundAndUnlink_updatesTotalsAnalyticsBudgetsAndIncome() {
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-swiggy-1200",
                    senderAddress = "AD-HDFCBK",
                    body = "Rs 1200.00 spent on HDFC Bank Card XX1234 at SWIGGY on 12-03-26. Ref 607401000101.",
                    timestampEpochMillis = mar12Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-refund-450",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Your HDFC Bank Card XX1234 has been credited with INR 450.00 towards refund from SWIGGY on 15-03-26. " +
                            "Ref 607401000101.",
                    timestampEpochMillis = mar15Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-credit-300",
                    senderAddress = "AD-HDFCBK",
                    body = "Rs 300.00 credited to HDFC Bank A/C XX1234 from SWIGGY on 16-03-26. Ref 607401000102.",
                    timestampEpochMillis = mar16Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-refund-900",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Your HDFC Bank Card XX1234 has been credited with INR 900.00 towards refund from SWIGGY on 16-03-26. " +
                            "Ref 607401000103.",
                    timestampEpochMillis = mar16Millis + 1_000L,
                ),
            )
        val localStore = InMemoryPassbookLocalMetadataStore()
        val budgetStore = InMemoryPassbookBudgetStore()
        budgetStore.setBudget(
            scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
            yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
            limitPaise = 100_000L,
        )
        val viewModel =
            createSeededViewModel(
                smsRecords = smsRecords,
                localStore = localStore,
                budgetStore = budgetStore,
            )

        val initial = viewModel.uiState.value
        val debit = initial.summary.allTransactions.first { it.sourceSmsId == "sms-swiggy-1200" }
        val refund450 = initial.summary.allTransactions.first { it.sourceSmsId == "sms-refund-450" }
        val credit300 = initial.summary.allTransactions.first { it.sourceSmsId == "sms-credit-300" }
        val refund900 = initial.summary.allTransactions.first { it.sourceSmsId == "sms-refund-900" }

        assertEquals(120_000L, initial.activePeriodNetSpendPaise)
        assertEquals(30_000L, initial.activePeriodTotalIncomePaise)
        assertTrue(initial.budgetSummary.activeAlerts.any { it.alertLevel == BudgetAlertLevel.EXCEEDED_100 })

        // 1) Partial refund: ₹450 against ₹1,200 -> ₹750 net spend, below ₹1,000 budget (alert cleared)
        viewModel.linkRefund(refund450.id, debit.id, 45_000L)
        ShadowLooper.idleMainLooper()
        val afterPartial = viewModel.uiState.value
        assertEquals(75_000L, afterPartial.activePeriodNetSpendPaise)
        assertEquals(30_000L, afterPartial.activePeriodTotalIncomePaise)
        assertEquals(75_000L, afterPartial.categorySpendBreakdown.first().amountPaise)
        assertEquals(75_000L, afterPartial.topMerchantSpends.first().amountPaise)
        assertEquals(75_000L, afterPartial.budgetSummary.overallProgress?.spentPaise)
        assertTrue(afterPartial.budgetSummary.activeAlerts.isEmpty())

        // 2) Multi-tranche refund: +₹300 generic credit -> ₹450 net spend and ₹0 income
        viewModel.linkRefund(credit300.id, debit.id, 30_000L)
        ShadowLooper.idleMainLooper()
        val afterMulti = viewModel.uiState.value
        assertEquals(45_000L, afterMulti.activePeriodNetSpendPaise)
        assertEquals(0L, afterMulti.activePeriodTotalIncomePaise)

        // 3) Over-refund clamping: +₹900 -> floors at ₹0 net spend (never negative)
        viewModel.linkRefund(refund900.id, debit.id, 90_000L)
        ShadowLooper.idleMainLooper()
        val afterOver = viewModel.uiState.value
        assertEquals(0L, afterOver.activePeriodNetSpendPaise)
        assertEquals(0L, afterOver.activePeriodTotalIncomePaise)
        assertEquals(0L, afterOver.budgetSummary.overallProgress?.spentPaise)

        // 4) Unlink all refunds -> full ₹1,200 spend, ₹300 income, and 100% budget alert restored
        viewModel.unlinkRefund(refund450.id, debit.id)
        viewModel.unlinkRefund(credit300.id, debit.id)
        viewModel.unlinkRefund(refund900.id, debit.id)
        ShadowLooper.idleMainLooper()
        val afterUnlink = viewModel.uiState.value
        assertEquals(120_000L, afterUnlink.activePeriodNetSpendPaise)
        assertEquals(30_000L, afterUnlink.activePeriodTotalIncomePaise)
        assertTrue(afterUnlink.budgetSummary.activeAlerts.any { it.alertLevel == BudgetAlertLevel.EXCEEDED_100 })
    }

    @Test
    fun roomMetadataStore_persistsRefundLinksAcrossRestartsDeletesWithManualCashAndClearsOnErasure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val prefsName = "test_passbook_refund_meta_${System.nanoTime()}"
        try {
            val store1 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    legacyPrefsName = prefsName,
                )
            store1.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_lunch_1",
                    merchantName = "Corner Cafe",
                    amountPaise = 50_000L,
                    occurredAtEpochMillis = mar14Millis,
                    category = PassbookExpenseCategory.FOOD_AND_DINING,
                ),
            )
            store1.linkRefund("refund-cash-1", "cash_lunch_1", 20_000L)
            store1.linkRefund("refund-sms-1", "debit-sms-1", 45_000L)
            runBlocking { store1.awaitPendingWrites() }

            val store2 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    legacyPrefsName = prefsName,
                )
            runBlocking { store2.awaitPendingWrites() }
            assertEquals(2, store2.refundLinks.value.size)

            // Deleting manual cash expense cleans up its linked refunds automatically
            store2.deleteManualCashExpense("cash_lunch_1")
            runBlocking { store2.awaitPendingWrites() }
            assertEquals(1, store2.refundLinks.value.size)
            assertEquals(
                "refund-sms-1",
                store2.refundLinks.value
                    .single()
                    .refundTransactionId,
            )

            // Full erasure clears all persisted refund links
            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            runBlocking { store2.awaitPendingWrites() }
            assertTrue(store2.refundLinks.value.isEmpty())

            val store3 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                    legacyPrefsName = prefsName,
                )
            runBlocking { store3.awaitPendingWrites() }
            assertTrue(store3.refundLinks.value.isEmpty())
        } finally {
            database.close()
        }
    }

    @Test
    fun csvExport_preservesGrossAmountAndIncludesLinkedRefundAndNetSpendColumns() {
        val debit =
            sampleDebit(
                id = "debit-1",
                merchant = "Swiggy",
                amountPaise = 120_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar14Millis,
            )
        val refund =
            sampleCredit(
                id = "refund-1",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar15Millis,
            )
        val links =
            listOf(
                RefundLink(
                    refundTransactionId = refund.id,
                    debitTransactionId = debit.id,
                    appliedAmountPaise = 45_000L,
                    updatedAtEpochMillis = mar16Millis,
                ),
            )

        val out = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(
            transactions = listOf(debit, refund),
            outputStream = out,
            refundLinks = links,
        )
        val lines = out.toString(StandardCharsets.UTF_8.name()).trim().split("\r\n")
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains(",currency,amount,linked_refund,net_spend,"))
        assertTrue("Debit must keep gross 1200.00 and emit 450.00 refund + 750.00 net", lines[1].contains(",INR,1200.00,450.00,750.00,"))
        assertTrue("Refund must keep gross 450.00 and emit 450.00 refund + 0.00 net", lines[2].contains(",INR,450.00,450.00,0.00,"))
    }

    @Test
    fun composeUi_linksG34SwiggyRefundInTwoTapsShowsLiveAnnouncementBadgeAndUnlinks() {
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-swiggy-debit",
                    senderAddress = "AD-HDFCBK",
                    body = "Rs 1200.00 spent on HDFC Bank Card XX1234 at SWIGGY on 14-03-26. Ref 607401122334.",
                    timestampEpochMillis = mar14Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-g34-refund",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Your HDFC Bank Card XX1234 has been credited with INR 450.00 towards refund from SWIGGY on 15-03-26. " +
                            "Ref 607401122334.",
                    timestampEpochMillis = mar15Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-uber-debit",
                    senderAddress = "AD-HDFCBK",
                    body = "Rs 350.00 spent on HDFC Bank Card XX1234 at UBER on 13-03-26. Ref 607401999999.",
                    timestampEpochMillis = mar12Millis,
                ),
            )
        val viewModel = createSeededViewModel(smsRecords = smsRecords)

        val debit =
            viewModel.uiState.value.summary.allTransactions
                .first { it.sourceSmsId == "sms-swiggy-debit" }
        val refund =
            viewModel.uiState.value.summary.allTransactions
                .first { it.sourceSmsId == "sms-g34-refund" }
        val uber =
            viewModel.uiState.value.summary.allTransactions
                .first { it.sourceSmsId == "sms-uber-debit" }

        composeRule.setContent {
            MySmsTheme {
                val state by viewModel.uiState.collectAsState()
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = viewModel::selectTransaction,
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onLinkRefund = viewModel::linkRefund,
                    onUnlinkRefund = viewModel::unlinkRefund,
                )
            }
        }
        composeRule.waitForIdle()
        ShadowLooper.idleMainLooper()

        // Switch to Activity tab and tap Swiggy refund row
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_sms-g34-refund"))
        composeRule.onNodeWithTag("txn_row_sms-g34-refund").performClick()
        composeRule.waitForIdle()

        // Top suggestion for Swiggy debit is shown with >= 48.dp touch target once More details is expanded
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        val linkSuggestionTag = PassbookRefundLinkingTestTags.suggestionLinkButton(debit.id)
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.SECTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(linkSuggestionTag).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(linkSuggestionTag).assertHeightIsAtLeast(48.dp)

        // Tap 2: link refund in 1 tap from the sheet (2 taps total)
        composeRule.onNodeWithTag(linkSuggestionTag).performClick()
        composeRule.waitForIdle()
        ShadowLooper.idleMainLooper()

        // Verify polite live region announcement and updated net spend (1200 + 350 - 450 = 1100)
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.STATUS_ANNOUNCEMENT)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertEquals(110_000L, viewModel.uiState.value.activePeriodNetSpendPaise)

        // Verify View and Unlink controls have >= 48.dp height
        val unlinkTag = PassbookRefundLinkingTestTags.unlinkButton(refund.id, debit.id)
        val openPairedTag = PassbookRefundLinkingTestTags.openPairedButton(debit.id)
        composeRule.onNodeWithTag(unlinkTag).performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(openPairedTag).performScrollTo().assertHeightIsAtLeast(48.dp)

        // Close sheet and verify linked badge in settled activity
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_sms-g34-refund"))
        composeRule.onNodeWithTag("txn_refund_badge_${refund.id}", useUnmergedTree = true).assertIsDisplayed()

        // Re-open refund, unlink, then link via manual picker search to Uber
        composeRule.onNodeWithTag("txn_row_sms-g34-refund").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(unlinkTag).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(155_000L, viewModel.uiState.value.activePeriodNetSpendPaise)

        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.MANUAL_PICKER_SEARCH)
            .performScrollTo()
            .performTextInput("Uber")
        composeRule.waitForIdle()
        val uberPickerTag = PassbookRefundLinkingTestTags.pickerLinkButton(uber.id)
        composeRule.onNodeWithTag(uberPickerTag).performScrollTo().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(uberPickerTag).performClick()
        composeRule.waitForIdle()

        assertNotNull(
            viewModel.uiState.value.refundLinks
                .firstOrNull { it.debitTransactionId == uber.id },
        )
        // Uber ₹350 debit offset by ₹450 refund clamps Uber net spend to ₹0 -> total net spend = ₹1,200
        assertEquals(120_000L, viewModel.uiState.value.activePeriodNetSpendPaise)
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.linkedRow(refund.id, uber.id))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun matchRanker_rejectsCrossCurrencyPairsAcrossRankingAndManualPickers() {
        val usdRefund =
            sampleCredit(
                id = "refund-usd",
                merchant = "OpenAI",
                amountPaise = 2_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar15Millis,
                currencyCode = "USD",
            )
        val inrDebitSameRrn =
            sampleDebit(
                id = "debit-inr",
                merchant = "OpenAI",
                amountPaise = 2_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar14Millis,
                currencyCode = "INR",
            )
        val usdDebit =
            sampleDebit(
                id = "debit-usd",
                merchant = "OpenAI",
                amountPaise = 5_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar14Millis,
                currencyCode = "USD",
            )
        val allTxns = listOf(inrDebitSameRrn, usdDebit, usdRefund)

        val rankedDebitsForUsdRefund =
            PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                refund = usdRefund,
                allTransactions = allTxns,
                existingLinks = emptyList(),
            )
        assertEquals(listOf("debit-usd"), rankedDebitsForUsdRefund.map { it.transaction.id })

        val manualDebitsForUsdRefund =
            PassbookRefundMatchRanker.eligibleManualPickerCandidates(
                target = usdRefund,
                allTransactions = allTxns,
                existingLinks = emptyList(),
            )
        assertEquals(listOf("debit-usd"), manualDebitsForUsdRefund.map { it.transaction.id })

        val rankedRefundsForInrDebit =
            PassbookRefundMatchRanker.rankCandidateRefundsForDebit(
                debit = inrDebitSameRrn,
                allTransactions = allTxns,
                existingLinks = emptyList(),
            )
        assertTrue(rankedRefundsForInrDebit.isEmpty())

        val manualRefundsForInrDebit =
            PassbookRefundMatchRanker.eligibleManualPickerCandidates(
                target = inrDebitSameRrn,
                allTransactions = allTxns,
                existingLinks = emptyList(),
            )
        assertTrue(manualRefundsForInrDebit.isEmpty())
    }

    @Test
    fun matchRanker_normalizesCaseAndBlankCurrencyCodes() {
        val lowercaseUsdRefund =
            sampleCredit(
                id = "refund-usd-lower",
                merchant = "OpenAI",
                amountPaise = 2_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar15Millis,
                currencyCode = " usd ",
            )
        val uppercaseUsdDebit =
            sampleDebit(
                id = "debit-usd-upper",
                merchant = "OpenAI",
                amountPaise = 2_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar14Millis,
                currencyCode = "USD",
            )
        val blankCurrencyRefund =
            sampleCredit(
                id = "refund-blank",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                last4 = "1234",
                rrn = "607401122335",
                occurredAt = mar15Millis,
                currencyCode = "   ",
            )
        val inrDebit =
            sampleDebit(
                id = "debit-inr",
                merchant = "Swiggy",
                amountPaise = 45_000L,
                last4 = "1234",
                rrn = "607401122335",
                occurredAt = mar14Millis,
                currencyCode = "INR",
            )

        assertTrue(PassbookRefundMatchRanker.hasMatchingCurrency(uppercaseUsdDebit, lowercaseUsdRefund))
        assertTrue(PassbookRefundMatchRanker.hasMatchingCurrency(inrDebit, blankCurrencyRefund))
        assertFalse(PassbookRefundMatchRanker.hasMatchingCurrency(uppercaseUsdDebit, blankCurrencyRefund))

        val usdCandidates =
            PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                refund = lowercaseUsdRefund,
                allTransactions = listOf(uppercaseUsdDebit, inrDebit, lowercaseUsdRefund),
                existingLinks = emptyList(),
            )
        assertEquals(listOf("debit-usd-upper"), usdCandidates.map { it.transaction.id })

        val inrCandidates =
            PassbookRefundMatchRanker.rankCandidateDebitsForRefund(
                refund = blankCurrencyRefund,
                allTransactions = listOf(uppercaseUsdDebit, inrDebit, blankCurrencyRefund),
                existingLinks = emptyList(),
            )
        assertEquals(listOf("debit-inr"), inrCandidates.map { it.transaction.id })
    }

    @Test
    fun viewModelLinkRefund_blocksCrossCurrencyPairsAllowsSameCurrencyAndPreservesLegacyUnlink() {
        val smsRecords =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-inr-debit",
                    senderAddress = "AD-HDFCBK",
                    body = "Rs 1200.00 spent on HDFC Bank Card XX1234 at OPENAI on 14-03-26. Ref 607401122334.",
                    timestampEpochMillis = mar14Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-usd-debit",
                    senderAddress = "AD-HDFCBK",
                    body = "USD 50.00 spent on HDFC Bank Card XX1234 at OPENAI on 14-03-26. Ref 607401122334.",
                    timestampEpochMillis = mar14Millis + 1_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-usd-refund",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Your HDFC Bank Card XX1234 has been credited with USD 20.00 towards refund from OPENAI " +
                            "on 15-03-26. Ref 607401122334.",
                    timestampEpochMillis = mar15Millis,
                ),
            )
        val localStore = InMemoryPassbookLocalMetadataStore()
        val viewModel = createSeededViewModel(smsRecords = smsRecords, localStore = localStore)

        val txns = viewModel.uiState.value.summary.allTransactions
        val inrDebit = txns.first { it.sourceSmsId == "sms-inr-debit" }
        val usdDebit = txns.first { it.sourceSmsId == "sms-usd-debit" }
        val usdRefund = txns.first { it.sourceSmsId == "sms-usd-refund" }

        assertEquals("INR", inrDebit.currencyCode)
        assertEquals("USD", usdDebit.currencyCode)
        assertEquals("USD", usdRefund.currencyCode)

        // Cross-currency link request is ignored
        viewModel.linkRefund(usdRefund.id, inrDebit.id, usdRefund.amountPaise)
        ShadowLooper.idleMainLooper()
        assertTrue(
            viewModel.uiState.value.refundLinks
                .isEmpty(),
        )
        assertEquals(120_000L, viewModel.uiState.value.activePeriodNetSpendPaise)

        // Same-currency USD link request succeeds
        viewModel.linkRefund(usdRefund.id, usdDebit.id, usdRefund.amountPaise)
        ShadowLooper.idleMainLooper()
        assertEquals(1, viewModel.uiState.value.refundLinks.size)
        assertEquals(
            usdDebit.id,
            viewModel.uiState.value.refundLinks
                .single()
                .debitTransactionId,
        )

        // Legacy persisted cross-currency link remains visible and unlinkable
        viewModel.unlinkRefund(usdRefund.id, usdDebit.id)
        localStore.linkRefund(usdRefund.id, inrDebit.id, usdRefund.amountPaise)
        ShadowLooper.idleMainLooper()
        assertEquals(1, viewModel.uiState.value.refundLinks.size)
        assertEquals(
            inrDebit.id,
            viewModel.uiState.value.refundLinks
                .single()
                .debitTransactionId,
        )

        viewModel.unlinkRefund(usdRefund.id, inrDebit.id)
        ShadowLooper.idleMainLooper()
        assertTrue(
            viewModel.uiState.value.refundLinks
                .isEmpty(),
        )
    }

    @Test
    fun composeUi_foreignCurrencyRefundLinkingSectionRendersForeignSymbolNotRupee() {
        val usdDebit =
            sampleDebit(
                id = "debit-usd",
                merchant = "OpenAI",
                amountPaise = 5_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar14Millis,
                currencyCode = "USD",
            )
        val usdRefund =
            sampleCredit(
                id = "refund-usd",
                merchant = "OpenAI",
                amountPaise = 2_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar15Millis,
                currencyCode = "USD",
            )
        val inrRefund =
            sampleCredit(
                id = "refund-inr",
                merchant = "OpenAI",
                amountPaise = 2_000L,
                last4 = "1234",
                rrn = "607401122334",
                occurredAt = mar15Millis,
                currencyCode = "INR",
            )
        val allTxns = listOf(usdDebit, usdRefund, inrRefund)

        composeRule.setContent {
            MySmsTheme {
                var links by remember { mutableStateOf(emptyList<RefundLink>()) }
                PassbookRefundLinkingSection(
                    transaction = usdDebit,
                    allTransactions = allTxns,
                    refundLinks = links,
                    annotation = null,
                    isEffectivelyMasked = false,
                    onLinkRefund = { refundId, debitId, applied ->
                        links =
                            links +
                            RefundLink(
                                refundTransactionId = refundId,
                                debitTransactionId = debitId,
                                appliedAmountPaise = applied,
                            )
                    },
                    onUnlinkRefund = { refundId, debitId ->
                        links =
                            links.filterNot {
                                it.refundTransactionId == refundId && it.debitTransactionId == debitId
                            }
                    },
                    onOpenPairedTransaction = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Candidate row renders USD symbol ($20.00), excludes INR refund
        composeRule.onNodeWithText("$20.00", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("₹", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.suggestionLinkButton(inrRefund.id)).assertDoesNotExist()

        // Link USD refund -> status announcement, debit net summary, and linked card all use $ (never ₹)
        composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.suggestionLinkButton(usdRefund.id)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.STATUS_ANNOUNCEMENT)
            .assertIsDisplayed()
            .assertTextContains("$20.00", substring = true)
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.DEBIT_NET_SUMMARY)
            .assertIsDisplayed()
            .assertTextContains("$50.00", substring = true)
            .assertTextContains("$20.00", substring = true)
            .assertTextContains("$30.00", substring = true)
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.linkedRow(usdRefund.id, usdDebit.id))
            .assertIsDisplayed()
        composeRule.onNodeWithText("₹", substring = true).assertDoesNotExist()
    }

    @Test
    fun linkedRefundTotalsByDebitId_handlesExcludingRefundIdPartialRefundsAndManualRemainderOrdering() {
        val debitPartial =
            sampleDebit(
                id = "debit-partial",
                merchant = "Swiggy",
                amountPaise = 100_000L,
                last4 = "1234",
                rrn = "607400001001",
                occurredAt = mar14Millis,
            )
        val debitExhausted =
            sampleDebit(
                id = "debit-exhausted",
                merchant = "Swiggy",
                amountPaise = 50_000L,
                last4 = "1234",
                rrn = "607400001002",
                occurredAt = mar14Millis,
            )
        val debitOldA =
            sampleDebit(
                id = "debit-old-a",
                merchant = "Unrelated Alpha",
                amountPaise = 80_000L,
                last4 = "5555",
                rrn = "607400001003",
                occurredAt = jan10Millis,
            )
        val debitOldB =
            sampleDebit(
                id = "debit-old-b",
                merchant = "Unrelated Beta",
                amountPaise = 80_000L,
                last4 = "6666",
                rrn = "607400001004",
                occurredAt = jan10Millis,
            )
        val debitOlderUnrelated =
            sampleDebit(
                id = "debit-older",
                merchant = "Unrelated Gamma",
                amountPaise = 80_000L,
                last4 = "7777",
                rrn = "607400001005",
                occurredAt = jan10Millis - PassbookRefundMatchRanker.MILLIS_PER_DAY,
            )
        val targetRefund =
            sampleCredit(
                id = "refund-target",
                merchant = "Swiggy",
                amountPaise = 40_000L,
                last4 = "1234",
                rrn = "607400009999",
                occurredAt = mar15Millis,
            )

        val existingLinks =
            listOf(
                RefundLink(
                    refundTransactionId = "refund-other-1",
                    debitTransactionId = debitPartial.id,
                    appliedAmountPaise = 30_000L,
                ),
                RefundLink(
                    refundTransactionId = targetRefund.id,
                    debitTransactionId = debitExhausted.id,
                    appliedAmountPaise = 20_000L,
                ),
                RefundLink(
                    refundTransactionId = "refund-other-2",
                    debitTransactionId = debitExhausted.id,
                    appliedAmountPaise = 50_000L,
                ),
                RefundLink(
                    refundTransactionId = "refund-zero",
                    debitTransactionId = debitOldA.id,
                    appliedAmountPaise = 0L,
                ),
            )

        val allTotals = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(existingLinks)
        assertEquals(30_000L, allTotals[debitPartial.id])
        assertEquals(70_000L, allTotals[debitExhausted.id])
        assertFalse(debitOldA.id in allTotals)

        val excludingTargetTotals =
            PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(
                refundLinks = existingLinks,
                excludingRefundId = targetRefund.id,
            )
        assertEquals(30_000L, excludingTargetTotals[debitPartial.id])
        assertEquals(50_000L, excludingTargetTotals[debitExhausted.id])

        val allTxns = listOf(debitOlderUnrelated, debitOldB, debitOldA, debitExhausted, debitPartial, targetRefund)
        val manualCandidates =
            PassbookRefundMatchRanker.eligibleManualPickerCandidates(
                target = targetRefund,
                allTransactions = allTxns,
                existingLinks = existingLinks,
            )

        // debitExhausted is excluded (already linked to targetRefund and 0 remaining from refund-other-2)
        assertFalse(manualCandidates.any { it.transaction.id == debitExhausted.id })
        // debitPartial is ranked first with remaining 70_000 and suggested apply 40_000
        assertEquals(debitPartial.id, manualCandidates[0].transaction.id)
        assertEquals(70_000L, manualCandidates[0].remainingDebitPaise)
        assertEquals(40_000L, manualCandidates[0].suggestedApplyAmountPaise)
        // Remainder items are sorted by occurredAtEpochMillis descending, then transaction id ascending
        val remainderIds = manualCandidates.drop(1).map { it.transaction.id }
        assertEquals(listOf(debitOldA.id, debitOldB.id, debitOlderUnrelated.id), remainderIds)
    }

    private fun createSeededViewModel(
        smsRecords: List<PassbookSmsRecord>,
        localStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
        budgetStore: PassbookBudgetStore = InMemoryPassbookBudgetStore(),
    ): PassbookViewModel {
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = mar16Millis,
                engine = PassbookLedgerEngine(),
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
                budgetStore = budgetStore,
                localMetadataStore = localStore,
            )
        runBlocking {
            vm.ingestMessages(
                messages = smsRecords,
                referenceTimeMillis = mar16Millis,
                monthLabelOverride = "Mar 2026",
            )
        }
        return vm
    }

    private fun sampleDebit(
        id: String,
        merchant: String,
        amountPaise: Long,
        last4: String,
        rrn: String?,
        occurredAt: Long,
        currencyCode: String = "INR",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-$last4",
            institution = "HDFC Bank",
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            last4 = last4,
            state = FinancialTransactionState.POSTED_EXPENSE,
            rrn = rrn,
            merchantRaw = merchant.uppercase(),
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            currencyCode = currencyCode,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.CARD,
            direction = TransactionDirection.DEBIT,
        )

    private fun sampleCredit(
        id: String,
        merchant: String,
        amountPaise: Long,
        last4: String,
        rrn: String?,
        occurredAt: Long,
        currencyCode: String = "INR",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-$last4",
            institution = "HDFC Bank",
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            last4 = last4,
            state = FinancialTransactionState.POSTED_EXPENSE,
            rrn = rrn,
            merchantRaw = "REFUND $merchant",
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            currencyCode = currencyCode,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.CARD,
            direction = TransactionDirection.CREDIT,
        )
}
