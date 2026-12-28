package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.YearMonth

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookMaskedAmountSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun collectSpokenViolations(node: SemanticsNode): List<String> {
        val violations = mutableListOf<String>()
        val contentDescriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        val errorText = node.config.getOrNull(SemanticsProperties.Error)
        val texts =
            node.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }

        contentDescriptions.forEach { cd ->
            if (cd.contains('•')) {
                violations += "ContentDescription contains bullet: '$cd' (tag=${node.config.getOrNull(SemanticsProperties.TestTag)})"
            }
        }
        if (errorText != null && errorText.contains('•')) {
            violations += "Error semantics contains bullet: '$errorText' (tag=${node.config.getOrNull(SemanticsProperties.TestTag)})"
        }
        // If a node has no ContentDescription override, TalkBack reads its Text directly
        if (contentDescriptions.isEmpty()) {
            texts.forEach { text ->
                if (text.contains('•')) {
                    violations += "Unoverridden Text contains bullet: '$text' (tag=${node.config.getOrNull(SemanticsProperties.TestTag)})"
                }
            }
        }
        node.children.forEach { child ->
            violations += collectSpokenViolations(child)
        }
        return violations
    }

    private fun assertZeroSpokenBullets() {
        val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes()
        val violations = roots.flatMap { collectSpokenViolations(it) }
        assertTrue(
            "Expected zero literal bullet characters in TalkBack semantics, found:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun passbookMaskedAmountText_exposesSpokenLabelWhenHiddenAndPreservesExactOutputWhenVisible() {
        var hideBalances by mutableStateOf(true)
        composeRule.setContent {
            MySmsTheme {
                PassbookMaskedAmountText(
                    paise = 125_000L,
                    hideBalances = hideBalances,
                    showNegativeSign = true,
                    modifier = Modifier.testTag("masked_amount_node"),
                )
            }
        }
        composeRule.waitForIdle()

        val maskedNode = composeRule.onNodeWithTag("masked_amount_node")
        maskedNode.assertTextEquals("₹•••••")
        assertEquals(
            listOf("Amount hidden"),
            maskedNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertZeroSpokenBullets()

        composeRule.runOnIdle { hideBalances = false }
        composeRule.waitForIdle()

        val visibleNode = composeRule.onNodeWithTag("masked_amount_node")
        visibleNode.assertTextEquals("-₹1,250")
        assertNull(visibleNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
    }

    @Test
    fun passbookAmountFilterChipLabels_visibleStateFormatsRangeMinMaxAndDefault() {
        var rangeLabels: PassbookAmountFilterChipLabels? = null
        var minOnlyLabels: PassbookAmountFilterChipLabels? = null
        var maxOnlyLabels: PassbookAmountFilterChipLabels? = null
        var defaultLabels: PassbookAmountFilterChipLabels? = null

        composeRule.setContent {
            MySmsTheme {
                rangeLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 50_000L,
                        maxAmountPaise = 200_000L,
                        hideBalances = false,
                    )
                minOnlyLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 50_000L,
                        maxAmountPaise = null,
                        hideBalances = false,
                    )
                maxOnlyLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = null,
                        maxAmountPaise = 200_000L,
                        hideBalances = false,
                    )
                defaultLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = null,
                        maxAmountPaise = null,
                        hideBalances = false,
                    )
            }
        }
        composeRule.waitForIdle()

        assertEquals(PassbookAmountFilterChipLabels("₹500 – ₹2,000", "₹500 – ₹2,000"), rangeLabels)
        assertEquals(PassbookAmountFilterChipLabels("≥ ₹500", "≥ ₹500"), minOnlyLabels)
        assertEquals(PassbookAmountFilterChipLabels("≤ ₹2,000", "≤ ₹2,000"), maxOnlyLabels)
        assertEquals(PassbookAmountFilterChipLabels("Amount", "Amount"), defaultLabels)
    }

    @Test
    fun passbookAmountFilterChipLabels_hiddenStateMasksVisualAndSpeaksHiddenWithoutBullets() {
        var rangeLabels: PassbookAmountFilterChipLabels? = null
        var minOnlyLabels: PassbookAmountFilterChipLabels? = null
        var maxOnlyLabels: PassbookAmountFilterChipLabels? = null
        var defaultLabels: PassbookAmountFilterChipLabels? = null

        composeRule.setContent {
            MySmsTheme {
                rangeLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 50_000L,
                        maxAmountPaise = 200_000L,
                        hideBalances = true,
                    )
                minOnlyLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 50_000L,
                        maxAmountPaise = null,
                        hideBalances = true,
                    )
                maxOnlyLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = null,
                        maxAmountPaise = 200_000L,
                        hideBalances = true,
                    )
                defaultLabels =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = null,
                        maxAmountPaise = null,
                        hideBalances = true,
                    )
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            PassbookAmountFilterChipLabels("₹••••• – ₹•••••", "Amount hidden – Amount hidden"),
            rangeLabels,
        )
        assertEquals(
            PassbookAmountFilterChipLabels("≥ ₹•••••", "≥ Amount hidden"),
            minOnlyLabels,
        )
        assertEquals(
            PassbookAmountFilterChipLabels("≤ ₹•••••", "≤ Amount hidden"),
            maxOnlyLabels,
        )
        assertEquals(
            PassbookAmountFilterChipLabels("Amount", "Amount"),
            defaultLabels,
        )
        listOfNotNull(rangeLabels, minOnlyLabels, maxOnlyLabels, defaultLabels).forEach { labels ->
            assertFalse("Spoken label must not contain bullets: ${labels.spokenLabel}", labels.spokenLabel.contains('•'))
        }
    }

    @Test
    fun passbookAmountFilterChipLabels_formatsZeroDecimalAndForeignCurrenciesVisibleAndHidden() {
        var jpyVisible: PassbookAmountFilterChipLabels? = null
        var jpyHidden: PassbookAmountFilterChipLabels? = null
        var usdVisible: PassbookAmountFilterChipLabels? = null
        var eurVisible: PassbookAmountFilterChipLabels? = null

        composeRule.setContent {
            MySmsTheme {
                jpyVisible =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 1_000L,
                        maxAmountPaise = 5_000L,
                        hideBalances = false,
                        currencyCode = "JPY",
                    )
                jpyHidden =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 1_000L,
                        maxAmountPaise = 5_000L,
                        hideBalances = true,
                        currencyCode = "JPY",
                    )
                usdVisible =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 1_000L,
                        maxAmountPaise = 5_000L,
                        hideBalances = false,
                        currencyCode = "USD",
                    )
                eurVisible =
                    passbookAmountFilterChipLabels(
                        minAmountPaise = 1_000L,
                        maxAmountPaise = 5_000L,
                        hideBalances = false,
                        currencyCode = "EUR",
                    )
            }
        }
        composeRule.waitForIdle()

        assertEquals(PassbookAmountFilterChipLabels("¥1,000 – ¥5,000", "¥1,000 – ¥5,000"), jpyVisible)
        assertEquals(
            PassbookAmountFilterChipLabels("¥••••• – ¥•••••", "Amount hidden – Amount hidden"),
            jpyHidden,
        )
        assertEquals(PassbookAmountFilterChipLabels("$10.00 – $50.00", "$10.00 – $50.00"), usdVisible)
        assertEquals(PassbookAmountFilterChipLabels("€10.00 – €50.00", "€10.00 – €50.00"), eurVisible)
    }

    @Test
    fun cashflowTrendCard_andSignedCashflowHelpers_announceSpokenHiddenLabelWithoutBullets() {
        var signedMaskedCd = ""
        var signedPositiveCd = ""
        var signedNegativeCd = ""
        val trend =
            PassbookCashflowTrendSummary(
                points =
                    listOf(
                        PassbookMonthlyCashflowPoint(
                            yearMonth = YearMonth.of(2026, 11),
                            monthLabel = "Nov 2026",
                            incomePaise = 500_000L,
                            spendPaise = 200_000L,
                            netCashflowPaise = 300_000L,
                            incomeCount = 2,
                            spendCount = 4,
                            isSelectedMonth = true,
                        ),
                    ),
                totalIncomePaise = 500_000L,
                totalSpendPaise = 200_000L,
                netCashflowPaise = 300_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                signedMaskedCd = formatSignedCashflowContentDescription(300_000L, hideBalances = true)
                signedPositiveCd = formatSignedCashflowContentDescription(300_000L, hideBalances = false)
                signedNegativeCd = formatSignedCashflowContentDescription(-150_000L, hideBalances = false)
                PassbookCashflowTrendCard(trend = trend, hideBalances = true)
            }
        }
        composeRule.waitForIdle()

        assertEquals("Amount hidden", signedMaskedCd)
        assertTrue(signedPositiveCd.contains("₹3,000"))
        assertTrue(signedNegativeCd.contains("₹1,500"))

        val rowNode = composeRule.onNodeWithTag(PassbookAnalyticsTestTags.cashflowMonthRow("2026-11")).fetchSemanticsNode()
        val rowCd =
            rowNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Expected spoken Amount hidden in cashflow row CD: $rowCd", rowCd.contains("Amount hidden"))
        assertFalse("Cashflow row CD must not contain bullets: $rowCd", rowCd.contains('•'))
        assertZeroSpokenBullets()
    }

    @Suppress("LongMethod")
    @Test
    fun budgetHeroAlertsAndCategoryCards_announceSpokenHiddenLabelWithoutBullets() {
        val overall =
            PassbookBudgetProgress(
                scopeKey = "OVERALL",
                yearMonth = "2026-11",
                isMonthOverride = false,
                category = null,
                limitPaise = 100_000L,
                spentPaise = 120_000L,
                remainingPaise = 0L,
                overspentPaise = 20_000L,
                utilizationRatio = 1.2f,
                utilizationPercent = 120,
                alertLevel = BudgetAlertLevel.EXCEEDED_100,
                isAlertDismissed = false,
            )
        val alert =
            PassbookBudgetAlertBanner(
                scopeKey = "OVERALL",
                yearMonth = "2026-11",
                category = null,
                limitPaise = 100_000L,
                spentPaise = 120_000L,
                overspentPaise = 20_000L,
                utilizationPercent = 120,
                alertLevel = BudgetAlertLevel.EXCEEDED_100,
            )
        val categoryProgress =
            overall.copy(
                scopeKey = "FOOD_AND_DINING",
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                categoryLabel = PassbookExpenseCategory.FOOD_AND_DINING.label,
            )

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PassbookBudgetHeroStrip(
                        overallProgress = overall,
                        hasAnyBudget = true,
                        monthLabel = "Nov 2026",
                        hideBalances = true,
                        onOpenBudgetEditor = {},
                    )
                    PassbookBudgetAlertBannerItem(
                        alert = alert,
                        hideBalances = true,
                        onDismiss = {},
                    )
                    PassbookCategoryBudgetsCard(
                        categoryProgresses = listOf(categoryProgress),
                        hideBalances = true,
                        onEditCategoryBudget = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val heroCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Overall budget CD must include Amount hidden: $heroCd", heroCd.contains("Amount hidden"))
        assertFalse("Overall budget CD must not contain bullets: $heroCd", heroCd.contains('•'))
        assertZeroSpokenBullets()
    }

    @Test
    fun monthlyBudgetSummaryCard_announcesSpokenHiddenLabelWithoutBullets() {
        val overall =
            PassbookBudgetProgress(
                scopeKey = "OVERALL",
                yearMonth = "2026-11",
                isMonthOverride = true,
                category = null,
                limitPaise = 100_000L,
                spentPaise = 120_000L,
                remainingPaise = 0L,
                overspentPaise = 20_000L,
                utilizationRatio = 1.2f,
                utilizationPercent = 120,
                alertLevel = BudgetAlertLevel.EXCEEDED_100,
                isAlertDismissed = false,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookMonthlyBudgetSummaryCard(
                    isMonthlyBudgetScope = true,
                    overallProgress = overall,
                    hasAnyBudget = true,
                    monthLabel = "Nov 2026",
                    hideBalances = true,
                    onOpenBudgetEditor = {},
                    onSwitchToMonth = {},
                )
            }
        }
        composeRule.waitForIdle()

        val summaryCd =
            composeRule
                .onNodeWithTag(PassbookBudgetTestTags.OVERALL_BUDGET_PROGRESS)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Monthly budget summary CD must include Amount hidden: $summaryCd", summaryCd.contains("Amount hidden"))
        assertFalse("Monthly budget summary CD must not contain bullets: $summaryCd", summaryCd.contains('•'))
        assertZeroSpokenBullets()
    }

    @Suppress("LongMethod")
    @Test
    fun accountCards_bankCreditCardWithBillAndWallet_announceSpokenHiddenLabelWithoutBullets() {
        val bank =
            FinancialAccountRef(
                accountId = "bank-1",
                institution = "HDFC Bank",
                displayName = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 450_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1_764_500_000_000L,
                lastSmsId = "SMS-B1",
            )
        val card =
            FinancialAccountRef(
                accountId = "card-1",
                institution = "ICICI Bank",
                displayName = "ICICI RuPay",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                last4 = "9876",
                reportedBalancePaise = null,
                availableCreditLimitPaise = 800_000L,
                totalCreditLimitPaise = 1_000_000L,
                cycleTotalSpendPaise = 200_000L,
                cycleUpiSpendPaise = 50_000L,
                lastSmsTimestampMillis = 1_764_500_000_000L,
                lastSmsId = "SMS-C1",
            )
        val wallet =
            FinancialAccountRef(
                accountId = "wallet-1",
                institution = "Amazon Pay",
                displayName = "Amazon Pay",
                accountKind = AccountKind.WALLET,
                last4 = "0000",
                reportedBalancePaise = 75_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = 1_764_500_000_000L,
                lastSmsId = "SMS-W1",
            )
        val billDue =
            CardBillDueSummary(
                accountId = "card-1",
                reminderId = "rem-1",
                totalDuePaise = 200_000L,
                minimumDuePaise = 10_000L,
                dueEpochMillis = 1_764_800_000_000L,
                providerName = "ICICI Bank",
                maskedLast4 = "9876",
            )

        composeRule.setContent {
            MySmsTheme {
                AccountAndCardGrid(
                    accounts = listOf(bank, card, wallet),
                    selectedAccountId = null,
                    hideBalances = true,
                    onToggleAccountFilter = {},
                    cardBillDueByAccountId = mapOf("card-1" to billDue),
                    referenceTimeMillis = 1_764_500_000_000L,
                    onOpenManageAccounts = {},
                )
            }
        }
        composeRule.waitForIdle()

        listOf("account_card_bank-1", "account_card_card-1", "account_card_wallet-1").forEach { tag ->
            val cd =
                composeRule
                    .onNodeWithTag(tag)
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    .orEmpty()
                    .joinToString(" ")
            assertTrue("Expected Amount hidden in $tag CD: $cd", cd.contains("Amount hidden"))
            assertFalse("Must not contain bullets in $tag CD: $cd", cd.contains('•'))
        }
        assertZeroSpokenBullets()
    }

    @Suppress("LongMethod")
    @Test
    fun analyticsActiveFiltersManualCashAndRecurringSections_announceSpokenHiddenLabelWithoutBullets() {
        val categoryItem =
            PassbookCategorySpendBreakdownItem(
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                amountPaise = 150_000L,
                shareFraction = 0.75f,
                sharePercent = 75,
                transactionCount = 3,
            )
        val merchantItem =
            PassbookTopMerchantSpendItem(
                merchantKey = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 100_000L,
                shareFraction = 0.5f,
                sharePercent = 50,
                transactionCount = 2,
            )
        val trend =
            PassbookSpendTrendComparison(
                points =
                    listOf(
                        PassbookMonthlySpendTrendPoint(YearMonth.of(2026, 10), "Oct 2026", 100_000L, 2, false),
                        PassbookMonthlySpendTrendPoint(YearMonth.of(2026, 11), "Nov 2026", 150_000L, 3, true),
                    ),
                currentMonthSpendPaise = 150_000L,
                previousMonthLabel = "Oct 2026",
                previousMonthSpendPaise = 100_000L,
                deltaPaise = 50_000L,
                deltaPercent = 50,
            )
        val recurringItem =
            PassbookRecurringBillItem(
                merchantKey = "netflix",
                merchantDisplayName = "Netflix",
                amountPaise = 64_900L,
                category = PassbookExpenseCategory.SUBSCRIPTIONS,
                status = PassbookRecurringBillStatus.UPCOMING,
                dateEpochMillis = 1_764_586_400_000L,
                accountLast4 = "1234",
            )
        val recurringSummary =
            PassbookRecurringBillsSummary(
                items = listOf(recurringItem),
                totalMonthlyPaise = 64_900L,
                upcomingCount = 1,
                paidCount = 0,
            )

        composeRule.setContent {
            MySmsTheme {
                Column {
                    ActiveFiltersSummaryRow(
                        selectedAccountLabel = null,
                        selectedCategoryKey = null,
                        customCategories = emptyList(),
                        selectedMerchantKey = null,
                        selectedMerchantLabel = null,
                        selectedTrendYearMonth = null,
                        selectedRecurringMerchantKey = null,
                        selectedRecurringMerchantLabel = null,
                        searchQuery = "",
                        directionFilter = PassbookDirectionFilter.ALL,
                        selectedCurrencyCode = null,
                        minAmountPaise = 50_000L,
                        maxAmountPaise = 200_000L,
                        periodScope = PassbookPeriodScope.Month,
                        hideBalances = true,
                        onClearAccountFilter = {},
                        onClearCategoryFilter = {},
                        onClearMerchantFilter = {},
                        onClearTrendMonthFilter = {},
                        onClearRecurringBillFilter = {},
                        onClearSearchQuery = {},
                        onClearDirectionFilter = {},
                        onClearCurrencyFilter = {},
                        onClearAmountFilter = {},
                        onClearDateRangeFilter = {},
                        onClearAllFilters = {},
                    )
                    PassbookCategorySpendBreakdownCard(
                        items = listOf(categoryItem),
                        hideBalances = true,
                        onSelectCategory = {},
                    )
                    PassbookTopMerchantsCard(
                        items = listOf(merchantItem),
                        hideBalances = true,
                    )
                    PassbookSpendTrendsCard(
                        trend = trend,
                        hideBalances = true,
                    )
                    PassbookRecurringBillsCard(
                        summary = recurringSummary,
                        hideBalances = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val filterChipCd =
            composeRule
                .onNodeWithTag(PassbookActiveFiltersTestTags.AMOUNT_CHIP)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Amount filter chip CD must contain Amount hidden: $filterChipCd", filterChipCd.contains("Amount hidden"))
        assertZeroSpokenBullets()
    }

    @Test
    fun manualCashDeleteDialog_announcesSpokenHiddenLabelWithoutBullets() {
        val expense =
            ManualCashExpense(
                id = "cash-1",
                merchantName = "Local Bakery",
                amountPaise = 35_000L,
                occurredAtEpochMillis = 1_764_500_000_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
            )
        composeRule.setContent {
            MySmsTheme {
                ManualCashDeleteConfirmDialog(
                    expense = expense,
                    hideBalances = true,
                    onDismiss = {},
                    onConfirmDelete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        assertZeroSpokenBullets()
    }

    @Suppress("LongMethod")
    @Test
    fun refundLinkingSection_andPoliteLiveRegionStatus_announceSpokenHiddenLabelWithoutBullets() {
        val debit =
            FinancialTransaction(
                id = "debit-1",
                sourceSmsId = "SMS-D1",
                accountId = "acct-1",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "AMAZON",
                merchantNormalized = "amazon",
                merchantDisplayName = "Amazon",
                amountPaise = 100_000L,
                occurredAtEpochMillis = 1_764_400_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        val refund =
            FinancialTransaction(
                id = "refund-1",
                sourceSmsId = "SMS-R1",
                accountId = "acct-1",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "AMAZON REFUND",
                merchantNormalized = "amazon",
                merchantDisplayName = "Amazon",
                amountPaise = 40_000L,
                occurredAtEpochMillis = 1_764_450_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.CREDIT,
            )
        val existingLink =
            RefundLink(
                refundTransactionId = "refund-existing",
                debitTransactionId = "debit-1",
                appliedAmountPaise = 20_000L,
                updatedAtEpochMillis = 1_764_460_000_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookRefundLinkingSection(
                    transaction = debit,
                    allTransactions = listOf(debit, refund),
                    refundLinks = listOf(existingLink),
                    annotation = null,
                    isEffectivelyMasked = true,
                    onLinkRefund = { _, _, _ -> },
                    onUnlinkRefund = { _, _ -> },
                    onOpenPairedTransaction = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertZeroSpokenBullets()

        // Link suggested refund and confirm polite liveRegion statusAnnouncement has spoken text without bullets
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.suggestionLinkButton("refund-1"))
            .performClick()
        composeRule.waitForIdle()

        val statusNode = composeRule.onNodeWithTag(PassbookRefundLinkingTestTags.STATUS_ANNOUNCEMENT)
        statusNode.assertIsDisplayed()
        statusNode.assertTextContains("₹•••••", substring = true)
        val statusCd =
            statusNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .joinToString(" ")
        assertTrue("Refund statusAnnouncement CD must include Amount hidden: $statusCd", statusCd.contains("Amount hidden"))
        assertFalse("Refund statusAnnouncement CD must not contain bullets: $statusCd", statusCd.contains('•'))
        assertZeroSpokenBullets()
    }

    @Suppress("LongMethod")
    @Test
    fun passbookScreenMaskedState_hasZeroLiteralBulletsInTalkBackSemantics() {
        val mandate =
            FinancialTransaction(
                id = "mandate-1",
                sourceSmsId = "SMS-M1",
                accountId = "acct-1",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.UPCOMING_MANDATE,
                mandateStatus = MandateLifecycleStatus.OPEN,
                umnOrMandateRef = "netflix@hdfc",
                merchantRaw = "NETFLIX",
                merchantNormalized = "netflix",
                merchantDisplayName = "Netflix",
                amountPaise = 64_900L,
                scheduledDebitEpochMillis = 1_764_586_400_000L,
                occurredAtEpochMillis = 1_764_500_000_000L,
                paymentRail = PaymentRail.UPI_AUTOPAY,
                direction = TransactionDirection.NOTICE,
            )
        val settled =
            FinancialTransaction(
                id = "txn-1",
                sourceSmsId = "SMS-T1",
                accountId = "acct-1",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 50_000L,
                occurredAtEpochMillis = 1_764_400_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        val mandateReg =
            FinancialTransaction(
                id = "txn-cap",
                sourceSmsId = "SMS-CAP",
                accountId = "acct-1",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.MANDATE_REGISTRATION,
                merchantRaw = "YOUTUBE",
                merchantNormalized = "youtube",
                merchantDisplayName = "YouTube",
                amountPaise = 150_000L,
                maxMandateCapPaise = 150_000L,
                occurredAtEpochMillis = 1_764_410_000_000L,
                paymentRail = PaymentRail.UPI_AUTOPAY,
                direction = TransactionDirection.NOTICE,
            )
        val summary =
            MonthlyPassbookSummary(
                monthLabel = "Nov 2026",
                netSpendPaise = 50_000L,
                totalIncomePaise = 200_000L,
                netCashflowPaise = 150_000L,
                settledExpenseCount = 1,
                excludedInternalTransferPaise = 10_000L,
                excludedMandateCapPaise = 150_000L,
                expiredOptOutMandatePaise = 0L,
                supersededNoticeCount = 0,
                expiredNoticeCount = 0,
                accounts = emptyList(),
                openUpcomingMandates = listOf(mandate),
                expiredMandates = emptyList(),
                mandateRegistrations = listOf(mandateReg),
                settledActivity = listOf(settled, mandateReg),
                allTransactions = listOf(mandate, settled, mandateReg),
                syncedReminders = emptyList(),
                spendChartBuckets = emptyList(),
                foreignCurrencySpendByCode = mapOf("USD" to 2_500L),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summary,
                            hideBalances = true,
                            minAmountPaise = 10_000L,
                        ),
                    onToggleHideBalances = {},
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

        // Visual rendering still shows masked bullets
        composeRule.onNodeWithTag("net_spend_value").assertTextEquals("₹•••••")
        // Cashflow summary row has single merged spoken contentDescription without bullets or double-speaking
        val cashflowCd =
            composeRule
                .onNodeWithTag("passbook_cashflow_summary_row")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
        assertEquals("Expected single merged contentDescription on cashflow summary row", 1, cashflowCd.size)
        assertTrue(cashflowCd.first().contains("Amount hidden"))
        assertFalse(cashflowCd.first().contains('•'))

        assertZeroSpokenBullets()
    }
}
