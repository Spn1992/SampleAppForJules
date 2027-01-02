package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookPaymentRailBreakdownAndFilterTest {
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

    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val engine = PassbookLedgerEngine()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        database.close()
    }

    private fun createSeededViewModel(
        financeAuthSessionManager: FinanceAuthSessionManager =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
    ): PassbookViewModel {
        val nov18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-UPI-1",
                    senderAddress = "VM-HDFCBK",
                    body =
                        "HDFC Bank: Rs 3,000.00 debited from A/c XX4321 on 05-Nov-26 to Swiggy " +
                            "(UPI Ref No 432100700001). Avl Bal: Rs 50,000.00.",
                    timestampEpochMillis = 1_793_875_200_000L,
                ),
                PassbookSmsRecord(
                    smsId = "SMS-UPI-2",
                    senderAddress = "VM-HDFCBK",
                    body =
                        "HDFC Bank: Rs 2,000.00 debited from A/c XX4321 on 06-Nov-26 to Zomato " +
                            "(UPI Ref No 432100700002). Avl Bal: Rs 48,000.00.",
                    timestampEpochMillis = 1_793_961_600_000L,
                ),
                PassbookSmsRecord(
                    smsId = "SMS-CARD-1",
                    senderAddress = "VM-HDFCBK",
                    body =
                        "Alert: Rs 4,000.00 spent on HDFC Bank Credit Card XX9876 at Amazon " +
                            "on 07-Nov-26. Avl Limit: Rs 96,000.00.",
                    timestampEpochMillis = 1_794_048_000_000L,
                ),
                PassbookSmsRecord(
                    smsId = "SMS-NEFT-1",
                    senderAddress = "VM-HDFCBK",
                    body =
                        "HDFC Bank: Rs 1,000.00 debited from A/c XX4321 on 08-Nov-26 via NEFT " +
                            "to Acme Services. Avl Bal: Rs 47,000.00.",
                    timestampEpochMillis = 1_794_134_400_000L,
                ),
            )
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = financeAuthSessionManager,
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = localStore,
                ioDispatcher = Dispatchers.Unconfined,
                defaultDispatcher = Dispatchers.Unconfined,
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = nov18,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }

    @Suppress("LongParameterList")
    private fun syntheticTx(
        id: String,
        amountPaise: Long,
        rail: PaymentRail,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        direction: TransactionDirection = TransactionDirection.DEBIT,
        accountId: String = "acct_hdfc_4321",
        occurredAtEpochMillis: Long = 1_793_961_600_000L,
        currencyCode: String = "INR",
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = accountId.takeLast(4),
            state = state,
            merchantRaw = "Merchant $id",
            merchantNormalized = "merchant_$id",
            merchantDisplayName = "Merchant $id",
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = rail,
            direction = direction,
            currencyCode = currencyCode,
        )

    private fun buildCalculatorFixtureTransactions(): List<FinancialTransaction> =
        listOf(
            syntheticTx("t_upi_1", 500_000L, PaymentRail.UPI),
            syntheticTx("t_upi_2", 200_000L, PaymentRail.UPI),
            syntheticTx("t_card_1", 400_000L, PaymentRail.CARD),
            syntheticTx("t_excluded", 300_000L, PaymentRail.NEFT),
            syntheticTx(
                "t_transfer",
                900_000L,
                PaymentRail.IMPS,
                state = FinancialTransactionState.INTERNAL_TRANSFER,
            ),
            syntheticTx(
                "t_mandate_cap",
                800_000L,
                PaymentRail.UPI_AUTOPAY,
                state = FinancialTransactionState.MANDATE_REGISTRATION,
            ),
            syntheticTx(
                "t_upcoming",
                700_000L,
                PaymentRail.E_MANDATE,
                state = FinancialTransactionState.UPCOMING_MANDATE,
            ),
            syntheticTx(
                "t_credit",
                600_000L,
                PaymentRail.UPI,
                state = FinancialTransactionState.POSTED_EXPENSE,
                direction = TransactionDirection.CREDIT,
            ),
            syntheticTx(
                "t_out_of_period",
                250_000L,
                PaymentRail.WALLET,
                occurredAtEpochMillis = 1_790_000_000_000L,
            ),
            syntheticTx(
                "t_usd",
                1_000L, // $10.00 -> Rs 850.00 at 85.0 INR/USD
                PaymentRail.CARD,
                currencyCode = "USD",
            ),
        )

    @Test
    fun calculator_totalsMatchCategoryBreakdown_andExcludesTransfersMandatesRefundsAndExcluded() {
        val periodBounds = 1_793_491_200_000L to 1_796_083_200_000L
        val transactions = buildCalculatorFixtureTransactions()
        val annotations =
            mapOf(
                "t_excluded" to TransactionAnnotation(transactionId = "t_excluded", excludedFromSpend = true),
                "t_upi_2" to TransactionAnnotation(transactionId = "t_upi_2", personalSharePaise = 100_000L),
            )
        val refundTotals = mapOf("t_upi_1" to 100_000L)
        val offlineFxRates =
            mapOf(
                "USD" to
                    OfflineFxRate(
                        currencyCode = "USD",
                        rateMicroInrPerUnit = 85_000_000L,
                        updatedAtEpochMillis = 1_793_961_600_000L,
                    ),
            )

        val railBreakdown =
            PassbookAnalyticsCalculator.computePaymentRailBreakdown(
                settledActivity = transactions,
                periodBounds = periodBounds,
                selectedAccountId = null,
                annotations = annotations,
                refundTotalsByDebitId = refundTotals,
                offlineFxRates = offlineFxRates,
            )
        val categoryAggregation =
            PassbookAnalyticsCalculator.computeCategoryAggregation(
                settledActivity = transactions,
                periodBounds = periodBounds,
                selectedAccountId = null,
                categorizer = { PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.OTHER) },
                annotations = annotations,
                refundTotalsByDebitId = refundTotals,
                offlineFxRates = offlineFxRates,
            )

        // UPI: (500,000 - 100,000 refund) + 100,000 split = 500,000 (2 txns)
        // CARD: 400,000 + 85,000 ($10 * 85) = 485,000 (2 txns)
        assertEquals(2, railBreakdown.size)
        assertEquals(PaymentRail.UPI, railBreakdown[0].paymentRail)
        assertEquals(500_000L, railBreakdown[0].amountPaise)
        assertEquals(2, railBreakdown[0].transactionCount)
        assertEquals(PaymentRail.CARD, railBreakdown[1].paymentRail)
        assertEquals(485_000L, railBreakdown[1].amountPaise)
        assertEquals(2, railBreakdown[1].transactionCount)

        // Total spend across payment rails must match category breakdown total
        assertEquals(
            categoryAggregation.totalSpendPaise,
            railBreakdown.sumOf { it.amountPaise },
        )
        assertEquals(985_000L, railBreakdown.sumOf { it.amountPaise })
        assertEquals(1.0f, railBreakdown.sumOf { it.shareFraction.toDouble() }.toFloat(), 0.001f)
    }

    @Test
    fun financeLock_failClosed_hidesPaymentRailBreakdownUntilUnlocked() {
        val authSession = FinanceAuthSessionManager(pbkdf2Iterations = 10_000)
        authSession.setFinanceLockEnabled(enabled = true)
        authSession.lockSession()

        val vm = createSeededViewModel(financeAuthSessionManager = authSession)
        val lockedState = vm.uiState.value
        assertTrue(lockedState.isFinanceLocked)
        assertTrue(lockedState.paymentRailSpendBreakdown.isEmpty())

        val lockedSnapshot = PassbookDerivedCache().precomputeAnalytics(lockedState)
        assertNull(lockedSnapshot.paymentRailSpendBreakdown)

        authSession.unlockWithBiometricSuccess()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val unlockedState = vm.uiState.value
        assertFalse(unlockedState.isFinanceLocked)
        assertTrue(unlockedState.paymentRailSpendBreakdown.isNotEmpty())
        assertEquals(PaymentRail.UPI, unlockedState.paymentRailSpendBreakdown.first().paymentRail)
    }

    @Test
    fun viewModel_paymentRailFilter_scopesActivityCalendarExportAndSavedPresets() {
        val vm = createSeededViewModel()
        val initial = vm.uiState.value

        // UPI has 2 txns (Rs 5,000), NEFT (ordinal 6) and Card (ordinal 7) have 1 txn each
        assertEquals(
            listOf(PaymentRail.UPI, PaymentRail.NEFT, PaymentRail.CARD),
            initial.availablePaymentRails,
        )
        assertEquals(
            listOf(PaymentRail.UPI, PaymentRail.CARD, PaymentRail.NEFT),
            initial.paymentRailSpendBreakdown.map { it.paymentRail },
        )
        assertEquals(1_000_000L, initial.paymentRailSpendBreakdown.sumOf { it.amountPaise })

        // Filter to CARD
        vm.togglePaymentRailFilter(PaymentRail.CARD)
        val filtered = vm.uiState.value
        assertEquals(PaymentRail.CARD, filtered.selectedPaymentRail)
        assertTrue(filtered.hasActiveActivityFilters)
        assertEquals(1, filtered.activeActivityFilterCount)
        assertEquals(1, filtered.filteredSettledActivityCount)
        assertEquals(listOf("SMS-CARD-1"), filtered.filteredSettledActivity.map { it.sourceSmsId })
        assertEquals(1, filtered.activityCalendarMonth.days.sumOf { it.transactionCount })

        // Active filtered CSV export respects selectedPaymentRail
        val filteredOut = ByteArrayOutputStream()
        vm.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { filteredOut }
        val filteredLines = filteredOut.toString(StandardCharsets.UTF_8.name()).trim().split("\r\n")
        assertEquals(2, filteredLines.size) // header + Amazon card row
        assertTrue(filteredLines[1].contains("Amazon"))

        // Save current filters as a preset, clear filters, then re-apply preset
        val saveResult = vm.saveCurrentFiltersAsPreset("Card Spend")
        assertTrue(saveResult is PassbookSavedFilterPresetSaveResult.Saved)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val savedPreset = (saveResult as PassbookSavedFilterPresetSaveResult.Saved).preset
        assertEquals(PaymentRail.CARD, savedPreset.selectedPaymentRail)

        vm.clearActivityFilters()
        assertNull(vm.uiState.value.selectedPaymentRail)
        assertEquals(4, vm.uiState.value.filteredSettledActivityCount)

        vm.applySavedFilterPreset(savedPreset.id)
        assertEquals(PaymentRail.CARD, vm.uiState.value.selectedPaymentRail)
        assertEquals(1, vm.uiState.value.filteredSettledActivityCount)

        // Toggling the same rail clears it
        vm.togglePaymentRailFilter(PaymentRail.CARD)
        assertNull(vm.uiState.value.selectedPaymentRail)
        assertEquals(4, vm.uiState.value.filteredSettledActivityCount)
    }

    @Test
    fun composeUi_paymentRailBreakdown_masking_tapToFilter_andFilterSheetSelection() {
        val vm = createSeededViewModel()

        composeRule.setContent {
            MySmsTheme {
                val uiState by vm.uiState.collectAsState()
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onTogglePaymentRailFilter = vm::togglePaymentRailFilter,
                    onSearchQueryChange = vm::setSearchQuery,
                    onSelectDirectionFilter = vm::setDirectionFilter,
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()

        // Scroll to Payment Modes breakdown card on Overview
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("payment_rail_spend_breakdown")
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.PAYMENT_RAIL_BREAKDOWN_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.paymentRailRow(PaymentRail.UPI)).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.paymentRailRow(PaymentRail.CARD)).assertIsDisplayed()

        // Toggle hideBalances and confirm masked content description on payment-rail row
        vm.toggleHideBalances()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.paymentRailRow(PaymentRail.UPI))
            .assert(
                SemanticsMatcher("ContentDescription hides exact amount when hideBalances is true") { node ->
                    val cd = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
                    cd.contains("Amount hidden", ignoreCase = true) && !cd.contains("5,000")
                },
            )
        vm.toggleHideBalances()
        composeRule.waitForIdle()

        // Tap UPI row -> switches to Activity tab & activates payment rail chip
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.paymentRailRow(PaymentRail.UPI)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).assertIsSelected()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.PAYMENT_RAIL_CHIP).assertIsDisplayed()
        composeRule.onNodeWithText("Mode: UPI", ignoreCase = true, useUnmergedTree = true).assertIsDisplayed()

        // Clear payment rail filter via active chip
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.PAYMENT_RAIL_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()

        // Select Card from PassbookActivityFilterSheet payment rail chip row, then clear via Clear All
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_payment_rail_filter_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_payment_rail_filter_CARD").performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.PAYMENT_RAIL_CHIP).assertIsDisplayed()
        composeRule.onNodeWithText("Mode: Card", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.ACTIVE_FILTERS_ROW).assertDoesNotExist()
        assertNull(vm.uiState.value.selectedPaymentRail)
    }
}
