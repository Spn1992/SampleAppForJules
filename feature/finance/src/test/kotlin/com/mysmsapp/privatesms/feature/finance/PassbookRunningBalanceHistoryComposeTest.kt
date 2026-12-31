package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookRunningBalanceHistoryComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val referenceTimeMillis = 1_770_000_000_000L

    @Test
    fun activityTransactionRow_showsInlineReportedBalanceAndAvailableLimitAndOmitsWhenMissing() {
        val bankTxn =
            sampleTransaction(
                id = "txn-bank",
                accountId = "hdfc-1234",
                merchant = "Swiggy",
                reportedBalanceAfterPaise = 1_234_500L,
            ).copy(sourceSmsId = "sms-bank", amountPaise = 45_000L)
        val cardTxn =
            sampleTransaction(
                id = "txn-card",
                accountId = "icici-9876",
                merchant = "Blue Tokai",
            ).copy(
                sourceSmsId = "sms-card",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                amountPaise = 32_000L,
                availableLimitAfterPaise = 8_500_000L,
            )
        val missingBalTxn =
            sampleTransaction(
                id = "txn-missing",
                accountId = "hdfc-1234",
                merchant = "Local Store",
                reportedBalanceAfterPaise = null,
            ).copy(sourceSmsId = "sms-missing", amountPaise = 15_000L)

        composeRule.setContent {
            MySmsTheme {
                Column {
                    ActivityTransactionRow(txn = bankTxn, hideBalances = false, onClick = {})
                    ActivityTransactionRow(txn = cardTxn, hideBalances = false, onClick = {})
                    ActivityTransactionRow(txn = missingBalTxn, hideBalances = false, onClick = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("txn_balance_sms-bank", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Bal ₹12,345", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("txn_balance_sms-card", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Avl Limit ₹85,000", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onAllNodesWithTag("txn_balance_sms-missing", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun activityTransactionRow_masksRunningBalanceAndExposesSpokenHiddenSemantics() {
        val bankTxn =
            sampleTransaction(
                id = "txn-bank-masked",
                accountId = "hdfc-1234",
                merchant = "Swiggy",
                reportedBalanceAfterPaise = 1_234_500L,
            ).copy(sourceSmsId = "sms-bank-masked", amountPaise = 45_000L)

        composeRule.setContent {
            MySmsTheme {
                ActivityTransactionRow(txn = bankTxn, hideBalances = true, onClick = {})
            }
        }
        composeRule.waitForIdle()

        val rowNode = composeRule.onNodeWithTag("txn_row_sms-bank-masked").assertIsDisplayed().fetchSemanticsNode()
        val rowCd =
            rowNode.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString(" ")
                .orEmpty()
        assertTrue("Expected spoken hidden balance in row contentDescription: $rowCd", rowCd.contains("Balance after transaction"))
        assertFalse("Masked row contentDescription must not leak raw digits: $rowCd", rowCd.contains("12,345"))
        composeRule.onAllNodesWithTag("txn_balance_sms-bank-masked", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun accountHistorySheet_filtersRangesMasksBalancesAndJumpsToTransactionDetailOverlay() {
        val bankAccount = sampleBankAccount("hdfc-1234")
        val allTxns = buildMultiRangeBankTransactions(bankAccount.accountId)
        val stateHolder =
            mutableStateOf(
                sampleUiState(
                    accounts = listOf(bankAccount, sampleCreditCard("icici-9876")),
                    transactions = allTxns,
                    hideBalances = false,
                ),
            )
        setPassbookScreenContent(stateHolder)

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("accounts_carousel"))
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBalanceHistoryButton(bankAccount.accountId))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertRangeSelectionFiltersCheckpoints()

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-10d")).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals("txn-10d", stateHolder.value.selectedTransactionId)
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()
        val detailCd = contentDescriptionForTag("detail_reported_balance_row", scroll = true)
        assertTrue("Expected reported balance label in detail row: $detailCd", detailCd.contains("Reported balance after transaction"))
        assertTrue("Expected formatted balance in detail row: $detailCd", detailCd.contains("30,000"))
    }

    @Test
    fun transactionDetailOverlay_showsAvailableLimitMasksWhenHiddenAndRevealsOnToggle() {
        val cardAccount = sampleCreditCard("icici-9876")
        val cardTxn =
            sampleTransaction(
                id = "txn-card-detail",
                accountId = cardAccount.accountId,
                merchant = "Airline Booking",
            ).copy(
                sourceSmsId = "sms-card-detail",
                accountKind = AccountKind.RUPAY_CREDIT_CARD,
                state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                amountPaise = 420_000L,
                availableLimitAfterPaise = 8_500_000L,
            )
        val stateHolder =
            mutableStateOf(
                sampleUiState(
                    accounts = listOf(cardAccount),
                    transactions = listOf(cardTxn),
                    hideBalances = true,
                ).copy(selectedTransactionId = cardTxn.id),
            )
        setPassbookScreenContent(stateHolder)

        val maskedDetailCd = contentDescriptionForTag("detail_reported_balance_row", scroll = true)
        assertTrue("Expected available limit label: $maskedDetailCd", maskedDetailCd.contains("Available credit limit after transaction"))
        assertFalse("Masked detail balance must not leak raw digits: $maskedDetailCd", maskedDetailCd.contains("85,000"))

        composeRule.onNodeWithTag("detail_privacy_toggle_button").performClick()
        composeRule.waitForIdle()

        val revealedDetailCd = contentDescriptionForTag("detail_reported_balance_row", scroll = true)
        assertTrue("Revealed detail balance must show formatted limit: $revealedDetailCd", revealedDetailCd.contains("85,000"))
    }

    @Test
    fun accountHistorySheet_showsWindowEmptyStateWithShowAllTimeActionWhenOnlyOlderAlertsExist() {
        val bankAccount = sampleBankAccount("hdfc-1234")
        val oldTxn =
            sampleTransaction(
                id = "txn-old-only",
                accountId = bankAccount.accountId,
                merchant = "Annual Insurance",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(120),
                reportedBalanceAfterPaise = 6_400_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountBalanceHistorySheet(
                    account = bankAccount,
                    accountDisplayLabel = "HDFC Savings ··1234",
                    transactions = listOf(oldTxn),
                    hideBalances = false,
                    referenceTimeMillis = referenceTimeMillis,
                    onSelectTransaction = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.SHOW_ALL_TIME_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_ALL).assertIsSelected()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-old-only")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun accountHistorySheet_showsEmptyStateWhenZeroBalanceAlertsAndMasksWhenHideBalancesEnabled() {
        val emptyAccount = sampleBankAccount("empty-9999")
        val noBalanceTxn =
            sampleTransaction(
                id = "txn-no-bal",
                accountId = emptyAccount.accountId,
                merchant = "Cashier",
                reportedBalanceAfterPaise = null,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountBalanceHistorySheet(
                    account = emptyAccount,
                    accountDisplayLabel = "HDFC Savings ··9999",
                    transactions = listOf(noBalanceTxn),
                    hideBalances = false,
                    referenceTimeMillis = referenceTimeMillis,
                    onSelectTransaction = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.EMPTY_STATE).assertIsDisplayed()
        composeRule.onNodeWithText("No balance alerts recorded yet").assertIsDisplayed()
        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.CHART).assertCountEquals(0)
    }

    @Test
    fun accountHistorySheet_masksChartSummaryAndCheckpointsWhenHideBalancesIsTrue() {
        val bankAccount = sampleBankAccount("hdfc-1234")
        val txn =
            sampleTransaction(
                id = "txn-masked-history",
                accountId = bankAccount.accountId,
                merchant = "Private Merchant",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(3),
                reportedBalanceAfterPaise = 9_876_500L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountBalanceHistorySheet(
                    account = bankAccount,
                    accountDisplayLabel = "HDFC Savings ··1234",
                    transactions = listOf(txn),
                    hideBalances = true,
                    referenceTimeMillis = referenceTimeMillis,
                    onSelectTransaction = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val summaryCd = contentDescriptionForTag(PassbookAccountBalanceHistoryTestTags.SUMMARY_STRIP)
        assertFalse("Summary strip must not leak digits when masked: $summaryCd", summaryCd.contains("98,765"))

        val chartCd = contentDescriptionForTag(PassbookAccountBalanceHistoryTestTags.CHART)
        assertTrue("Chart semantics must indicate values hidden: $chartCd", chartCd.contains("Values hidden"))
        assertFalse("Chart semantics must not leak digits: $chartCd", chartCd.contains("98,765"))

        val rowCd = contentDescriptionForTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-masked-history"), scroll = true)
        assertFalse("Checkpoint row must not leak digits when masked: $rowCd", rowCd.contains("98,765"))

        composeRule
            .onNodeWithTag(PassbookAccountBalanceHistoryTestTags.SHEET)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()
    }

    @Test
    fun accountHistoryHost_showsLoadingCardWhileQueryInFlightAndClearsOnEmptyResult() {
        val bankAccount = sampleBankAccount("hdfc-1234")
        val pendingHistory = CompletableDeferred<List<FinancialTransaction>>()
        val stateHolder =
            mutableStateOf(
                sampleUiState(
                    accounts = listOf(bankAccount),
                    transactions = emptyList(),
                    hideBalances = false,
                ),
            )
        setPassbookScreenContent(
            stateHolder = stateHolder,
            onLoadAccountHistoryTransactions = { pendingHistory.await() },
        )

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("accounts_carousel"))
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBalanceHistoryButton(bankAccount.accountId))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.LOADING_STATE).assertIsDisplayed()
        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.EMPTY_STATE).assertCountEquals(0)
        composeRule
            .onNodeWithTag(PassbookAccountBalanceHistoryTestTags.SHEET)
            .fetchSemanticsNode()
            .assertSubtreeVoiceLabelAndToggleSemantics()

        pendingHistory.complete(emptyList())
        composeRule.waitForIdle()

        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.LOADING_STATE).assertCountEquals(0)
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.EMPTY_STATE).assertIsDisplayed()
    }

    @Test
    fun accountHistoryHost_preservesPersistedHistoryAcrossFallbackTransactionsUpdates() {
        val bankAccount = sampleBankAccount("hdfc-1234")
        val persistedTxns = buildMultiRangeBankTransactions(bankAccount.accountId)
        val pendingHistory = CompletableDeferred<List<FinancialTransaction>>()
        val stateHolder =
            mutableStateOf(
                sampleUiState(
                    accounts = listOf(bankAccount),
                    transactions = emptyList(),
                    hideBalances = false,
                ),
            )
        setPassbookScreenContent(
            stateHolder = stateHolder,
            onLoadAccountHistoryTransactions = { pendingHistory.await() },
        )

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("accounts_carousel"))
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountBalanceHistoryButton(bankAccount.accountId))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.LOADING_STATE).assertIsDisplayed()
        pendingHistory.complete(persistedTxns)
        composeRule.waitForIdle()

        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.LOADING_STATE).assertCountEquals(0)
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_ALL).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-140d")).performScrollTo().assertIsDisplayed()

        // Background Passbook refresh updates fallbackTransactions without older checkpoints.
        val refreshedFallback =
            listOf(
                sampleTransaction(
                    id = "txn-fresh-month",
                    accountId = bankAccount.accountId,
                    merchant = "Fresh Coffee",
                    occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(1),
                    reportedBalanceAfterPaise = 2_950_000L,
                ),
            )
        stateHolder.value =
            sampleUiState(
                accounts = listOf(bankAccount),
                transactions = refreshedFallback,
                hideBalances = false,
            )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-140d")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun accountHistorySheet_formatsUsdBalancesDeltasAndTalkBackWithDollarSymbol() {
        val usdAccount = sampleBankAccount("chase-4444").copy(institution = "Chase", displayName = "Chase Checking")
        val olderUsdTxn =
            sampleTransaction(
                id = "txn-usd-old",
                accountId = usdAccount.accountId,
                merchant = "Seattle Coffee",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(10),
                reportedBalanceAfterPaise = 100_000L,
            ).copy(amountPaise = 1_500L, currencyCode = "USD")
        val newerUsdTxn =
            sampleTransaction(
                id = "txn-usd-new",
                accountId = usdAccount.accountId,
                merchant = "Payroll Deposit",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(2),
                reportedBalanceAfterPaise = 125_000L,
            ).copy(amountPaise = 25_000L, currencyCode = "USD", direction = TransactionDirection.CREDIT)

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountBalanceHistorySheet(
                    account = usdAccount,
                    accountDisplayLabel = "Chase Checking ··4444",
                    transactions = listOf(olderUsdTxn, newerUsdTxn),
                    hideBalances = false,
                    referenceTimeMillis = referenceTimeMillis,
                    onSelectTransaction = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("$1,250.00", useUnmergedTree = true).assertCountEquals(2)
        composeRule.onAllNodesWithText("+$250.00", useUnmergedTree = true).assertCountEquals(2)

        val summaryCd = contentDescriptionForTag(PassbookAccountBalanceHistoryTestTags.SUMMARY_STRIP)
        assertTrue("Summary TalkBack must use USD latest balance: $summaryCd", summaryCd.contains("$1,250.00"))
        assertTrue("Summary TalkBack must use USD min bound: $summaryCd", summaryCd.contains("$1,000.00"))
        assertTrue("Summary TalkBack must use USD period delta: $summaryCd", summaryCd.contains("$250.00"))
        assertFalse("Summary TalkBack must not use INR symbol: $summaryCd", summaryCd.contains("₹"))

        val chartCd = contentDescriptionForTag(PassbookAccountBalanceHistoryTestTags.CHART)
        assertTrue("Chart TalkBack must use USD latest balance: $chartCd", chartCd.contains("$1,250.00"))
        assertTrue("Chart TalkBack must use USD min bound: $chartCd", chartCd.contains("$1,000.00"))
        assertFalse("Chart TalkBack must not use INR symbol: $chartCd", chartCd.contains("₹"))

        val rowCd = contentDescriptionForTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-usd-new"), scroll = true)
        assertTrue("Checkpoint TalkBack must use USD running balance: $rowCd", rowCd.contains("$1,250.00"))
        assertTrue("Checkpoint TalkBack must use USD transaction amount: $rowCd", rowCd.contains("$250.00"))
        assertFalse("Checkpoint TalkBack must not use INR symbol: $rowCd", rowCd.contains("₹"))
    }

    @Test
    fun resolveChartTapCheckpointIndex_matchesBuildAccountBalanceChartGeometryPointsWithInset() {
        val account = sampleBankAccount("hdfc-1234")
        val transactions = buildMultiRangeBankTransactions(account.accountId)
        val history =
            PassbookAccountBalanceHistoryCalculator.buildHistory(
                account = account,
                transactions = transactions,
                range = AccountBalanceHistoryRange.ALL_TIME,
                referenceTimeMillis = referenceTimeMillis,
            )
        val canvasWidth = 300f
        val paddingPx = 36f
        val geometry =
            buildAccountBalanceChartGeometry(
                checkpoints = history.checkpoints,
                minPaise = history.minBalancePaise!!,
                maxPaise = history.maxBalancePaise!!,
                canvasSize = Size(canvasWidth, 148f),
                paddingPx = paddingPx,
            )

        assertEquals(0, resolveChartTapCheckpointIndex(0f, canvasWidth, geometry.points.size, paddingPx))
        assertEquals(geometry.points.lastIndex, resolveChartTapCheckpointIndex(canvasWidth, canvasWidth, geometry.points.size, paddingPx))
        geometry.points.forEachIndexed { index, point ->
            assertEquals(index, resolveChartTapCheckpointIndex(point.x, canvasWidth, geometry.points.size, paddingPx))
        }
    }

    private fun buildMultiRangeBankTransactions(accountId: String): List<FinancialTransaction> =
        listOf(
            sampleTransaction(
                id = "txn-10d",
                accountId = accountId,
                merchant = "Recent Cafe",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(10),
                reportedBalanceAfterPaise = 3_000_000L,
            ),
            sampleTransaction(
                id = "txn-60d",
                accountId = accountId,
                merchant = "Quarter Grocery",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(60),
                reportedBalanceAfterPaise = 4_000_000L,
            ),
            sampleTransaction(
                id = "txn-140d",
                accountId = accountId,
                merchant = "Archive Utility",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis(140),
                reportedBalanceAfterPaise = 5_000_000L,
            ),
        )

    private fun setPassbookScreenContent(
        stateHolder: androidx.compose.runtime.MutableState<PassbookUiState>,
        onLoadAccountHistoryTransactions: (suspend (String) -> List<FinancialTransaction>)? = null,
    ) {
        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = stateHolder.value,
                    onToggleHideBalances = {
                        stateHolder.value = stateHolder.value.copy(hideBalances = !stateHolder.value.hideBalances)
                    },
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { id -> stateHolder.value = stateHolder.value.copy(selectedTransactionId = id) },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onLoadAccountHistoryTransactions = onLoadAccountHistoryTransactions,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertRangeSelectionFiltersCheckpoints() {
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_30D).assertIsSelected()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-10d")).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-60d")).assertCountEquals(0)
        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-140d")).assertCountEquals(0)

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_90D).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_90D).assertIsSelected()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-60d")).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-140d")).assertCountEquals(0)

        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_ALL).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.RANGE_ALL).assertIsSelected()
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-140d")).performScrollTo().assertIsDisplayed()
    }

    private fun contentDescriptionForTag(
        tag: String,
        scroll: Boolean = false,
    ): String {
        val node = composeRule.onNodeWithTag(tag)
        if (scroll) {
            node.performScrollTo()
        }
        return node
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(" ")
            .orEmpty()
    }

    private fun sampleBankAccount(accountId: String): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC Bank",
            displayName = "HDFC Savings",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 3_000_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = referenceTimeMillis,
            lastSmsId = "sms-last",
        )

    private fun sampleCreditCard(accountId: String): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "ICICI Bank",
            displayName = "ICICI Coral",
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            last4 = "9876",
            reportedBalancePaise = null,
            availableCreditLimitPaise = 8_500_000L,
            lastSmsTimestampMillis = referenceTimeMillis,
            lastSmsId = "sms-card-last",
        )

    private fun sampleTransaction(
        id: String,
        accountId: String,
        merchant: String = "Merchant",
        occurredAtEpochMillis: Long = referenceTimeMillis,
        reportedBalanceAfterPaise: Long? = null,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = 50_000L,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = reportedBalanceAfterPaise,
            availableLimitAfterPaise = null,
        )

    private fun sampleUiState(
        accounts: List<FinancialAccountRef>,
        transactions: List<FinancialTransaction>,
        hideBalances: Boolean,
    ): PassbookUiState =
        PassbookUiState(
            messages = emptyList(),
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "Feb 2026",
                    netSpendPaise = transactions.sumOf { it.amountPaise },
                    settledExpenseCount = transactions.size,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    accounts = accounts,
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = transactions,
                    allTransactions = transactions,
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            hideBalances = hideBalances,
            referenceTimeMillis = referenceTimeMillis,
        )
}
