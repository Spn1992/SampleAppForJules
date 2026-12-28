package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN14PassbookParityComposeTest {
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

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
    ): Long =
        LocalDateTime
            .of(year, month, day, 12, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun sampleBankAccount() =
        FinancialAccountRef(
            accountId = "hdfc_4321",
            institution = "HDFC Bank",
            displayName = "HDFC Bank XX4321",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            reportedBalancePaise = 85_000_00L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = istEpoch(2026, 3, 10),
            lastSmsId = "sms_acc_4321",
        )

    private fun sampleCreditCard() =
        FinancialAccountRef(
            accountId = "cc_hdfc_8812",
            institution = "HDFC Bank",
            displayName = "HDFC Bank RuPay Credit Card XX8812",
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            last4 = "8812",
            reportedBalancePaise = null,
            availableCreditLimitPaise = 120_000_00L,
            lastSmsTimestampMillis = istEpoch(2026, 3, 10),
            lastSmsId = "sms_cc_8812",
        )

    private fun sampleDebitTxn(
        id: String = "txn_dinner",
        amountPaise: Long = 2_000_00L,
        merchant: String = "Zomato",
    ) = FinancialTransaction(
        id = id,
        sourceSmsId = "sms_$id",
        accountId = "hdfc_4321",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4321",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = merchant,
        merchantNormalized = merchant,
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = istEpoch(2026, 3, 10),
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
    )

    private fun sampleIncomeTxn(
        id: String = "txn_salary",
        amountPaise: Long = 90_000_00L,
    ) = FinancialTransaction(
        id = id,
        sourceSmsId = "sms_$id",
        accountId = "hdfc_4321",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4321",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = "ACME SALARY",
        merchantNormalized = "ACME SALARY",
        merchantDisplayName = "ACME SALARY",
        amountPaise = amountPaise,
        occurredAtEpochMillis = istEpoch(2026, 3, 2),
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.CREDIT,
    )

    @Test
    fun heroCashflowSummary_rendersSignedValuesTalkBackAndMasking() {
        val txns = listOf(sampleIncomeTxn(), sampleDebitTxn(amountPaise = 30_000_00L))
        val summary =
            MonthlyPassbookSummary(
                monthLabel = "March 2026",
                netSpendPaise = 30_000_00L,
                settledExpenseCount = 1,
                excludedInternalTransferPaise = 0L,
                excludedMandateCapPaise = 0L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = listOf(sampleBankAccount()),
                openUpcomingMandates = emptyList(),
                expiredMandates = emptyList(),
                mandateRegistrations = emptyList(),
                settledActivity = txns,
                allTransactions = txns,
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
                totalIncomePaise = 90_000_00L,
                settledIncomeCount = 1,
                netCashflowPaise = 60_000_00L,
            )
        var hideBalances by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = PassbookUiState(messages = emptyList(), summary = summary, hideBalances = hideBalances),
                    onToggleHideBalances = { hideBalances = !hideBalances },
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        val cashflowRow = composeRule.onNodeWithTag("passbook_cashflow_summary_row")
        cashflowRow.assertIsDisplayed()
        composeRule
            .onNodeWithTag("passbook_cashflow_income_value", useUnmergedTree = true)
            .assertTextContains("₹90,000", substring = true)
        composeRule
            .onNodeWithTag("passbook_cashflow_net_value", useUnmergedTree = true)
            .assertTextContains("+₹60,000", substring = true)
        val desc = cashflowRow.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
        assertTrue("Expected TalkBack cashflow description, got: $desc", desc.contains("plus ₹60,000"))

        hideBalances = true
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_cashflow_income_value", useUnmergedTree = true)
            .assertTextContains("••••", substring = true)
        val hiddenDesc = cashflowRow.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
        assertTrue("Expected hidden TalkBack cashflow description, got: $hiddenDesc", hiddenDesc.contains("Amount hidden"))
    }

    @Test
    fun cashflowTrendCard_rendersMonthsMaskingAndEmptyState() {
        var trend by mutableStateOf(
            PassbookCashflowTrendSummary(
                points =
                    listOf(
                        PassbookMonthlyCashflowPoint(
                            yearMonth = YearMonth.of(2026, 2),
                            monthLabel = "Feb 2026",
                            incomePaise = 80_000_00L,
                            spendPaise = 95_000_00L,
                            netCashflowPaise = -15_000_00L,
                            incomeCount = 1,
                            spendCount = 2,
                            isSelectedMonth = false,
                        ),
                        PassbookMonthlyCashflowPoint(
                            yearMonth = YearMonth.of(2026, 3),
                            monthLabel = "Mar 2026",
                            incomePaise = 90_000_00L,
                            spendPaise = 30_000_00L,
                            netCashflowPaise = 60_000_00L,
                            incomeCount = 1,
                            spendCount = 1,
                            isSelectedMonth = true,
                        ),
                    ),
            ),
        )
        var hideBalances by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                PassbookCashflowTrendCard(trend = trend, hideBalances = hideBalances)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_TREND_CARD).assertIsDisplayed()
        assertCashflowRowSemantics("2026-02", expectedCd = "₹15,000", expectedVisual = "-₹15,000")
        assertCashflowRowSemantics("2026-03", expectedCd = "₹60,000", expectedVisual = "+₹60,000")

        hideBalances = true
        composeRule.waitForIdle()
        assertCashflowRowSemantics("2026-02", expectedCd = "Amount hidden", expectedVisual = "••••")

        trend = PassbookCashflowTrendSummary()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CASHFLOW_TREND_EMPTY).assertIsDisplayed()
    }

    private fun assertCashflowRowSemantics(
        yearMonth: String,
        expectedCd: String,
        expectedVisual: String,
    ) {
        val tag = PassbookAnalyticsTestTags.cashflowMonthRow(yearMonth)
        composeRule.onNodeWithTag(tag).assertContentDescriptionContains(expectedCd, substring = true)
        composeRule
            .onNode(hasTestTag(tag) and hasAnyDescendant(hasText(expectedVisual, substring = true)), useUnmergedTree = true)
            .assertExists()
    }

    private fun singleTxnSummary(txn: FinancialTransaction): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "March 2026",
            netSpendPaise = txn.amountPaise,
            settledExpenseCount = 1,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = listOf(sampleBankAccount()),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(txn),
            allTransactions = listOf(txn),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )

    private fun setSpendExclusionTestContent(
        txn: FinancialTransaction,
        selectedTxnId: () -> String?,
        onSelectTransaction: (String?) -> Unit,
        onSave: (Boolean, Long?) -> Unit,
    ) {
        val summary = singleTxnSummary(txn)
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summary,
                            selectedTransactionId = selectedTxnId(),
                            transactionAnnotations =
                                mapOf(txn.id to TransactionAnnotation(transactionId = txn.id, personalSharePaise = 800_00L)),
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = onSelectTransaction,
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSaveTransactionSpendAnnotation = { _, _, _, excluded, personalShare ->
                        onSave(excluded, personalShare)
                    },
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun spendExclusionAndSplitShare_validateInputSaveCallbackAndRenderRowCues() {
        val txn = sampleDebitTxn(id = "txn_split", amountPaise = 2_000_00L, merchant = "Zomato")
        var savedExcluded: Boolean? = null
        var savedPersonalShare: Long? = -1L
        var selectedTxnId by mutableStateOf<String?>(null)
        setSpendExclusionTestContent(
            txn = txn,
            selectedTxnId = { selectedTxnId },
            onSelectTransaction = { selectedTxnId = it },
            onSave = { excluded, personalShare ->
                savedExcluded = excluded
                savedPersonalShare = personalShare
            },
        )

        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_${txn.sourceSmsId}").assertTextContains("Your share ₹800", substring = true)
        composeRule.onNodeWithTag("txn_row_${txn.sourceSmsId}").assertTextContains("-₹2,000", substring = true)

        selectedTxnId = txn.id
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        val shareInput = composeRule.onNodeWithTag("detail_personal_share_input")
        val saveButton = composeRule.onNodeWithTag("save_override_button")
        shareInput.performScrollTo().performTextClearance()
        shareInput.performTextInput("5000")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        saveButton.performClick()
        composeRule.waitForIdle()
        assertEquals(null, savedExcluded)

        shareInput.performScrollTo().performTextClearance()
        shareInput.performTextInput("750")
        saveButton.performClick()
        composeRule.waitForIdle()
        assertEquals(false, savedExcluded)
        assertEquals(750_00L, savedPersonalShare)

        selectedTxnId = txn.id
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_exclude_from_spend_row").performScrollTo().performClick()
        composeRule.waitForIdle()
        shareInput.assertIsNotEnabled()
        saveButton.performClick()
        composeRule.waitForIdle()
        assertEquals(true, savedExcluded)
        assertEquals(null, savedPersonalShare)
    }

    @Test
    fun creditCardTile_displaysBillDueCountdownMasksAmountsAndIsolatesViewBillClick() {
        val card = sampleCreditCard()
        val now = istEpoch(2026, 3, 10)
        val dueSummary =
            CardBillDueSummary(
                accountId = card.accountId,
                reminderId = "rem_cc_8812",
                totalDuePaise = 14_500_00L,
                minimumDuePaise = 1_500_00L,
                dueEpochMillis = istEpoch(2026, 3, 14),
                providerName = "HDFC Bank",
                maskedLast4 = "8812",
            )
        var filterToggled = false
        var openedReminderId: String? = null
        var hideBalances by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = listOf(card),
                    hideBalances = hideBalances,
                    selectedAccountId = null,
                    onToggleAccountFilter = { filterToggled = true },
                    cardBillDueByAccountId = mapOf(card.accountId to dueSummary),
                    referenceTimeMillis = now,
                    onOpenBillReminder = { openedReminderId = it },
                )
            }
        }
        composeRule.waitForIdle()

        val dueSection = composeRule.onNodeWithTag(PassbookAccountCardsTestTags.cardBillSummary(card.accountId))
        dueSection.assertIsDisplayed()
        composeRule.onNodeWithText("Total due: ₹14,500", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Min due: ₹1,500", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Due in 4 days", substring = true).assertIsDisplayed()

        // Tapping "View bill" invokes onOpenBillReminder and does NOT toggle account filter
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.cardViewBillButton(card.accountId)).performClick()
        composeRule.waitForIdle()
        assertEquals("rem_cc_8812", openedReminderId)
        assertFalse("View bill tap must not toggle account filter", filterToggled)

        // When hideBalances is true, amounts are masked while due countdown remains visible
        hideBalances = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Total due: ₹••••", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Min due: ₹••••", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Due in 4 days", substring = true).assertIsDisplayed()
    }
}
