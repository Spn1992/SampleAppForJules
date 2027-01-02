@file:Suppress("TooManyFunctions", "LargeClass")

package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.PassbookReceiptVaultCrypto
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookBudgetStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookCategoryOverrideStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookLocalMetadataStore
import com.mysmsapp.privatesms.feature.finance.InMemoryPassbookNetWorthStore
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.PassbookAccountCardsTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookActiveFiltersTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookActivityFilterTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookAnalyticsTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookCsvExportFeedback
import com.mysmsapp.privatesms.feature.finance.PassbookCsvExportScope
import com.mysmsapp.privatesms.feature.finance.PassbookCustomCategoryCreateResult
import com.mysmsapp.privatesms.feature.finance.PassbookExpenseCategory
import com.mysmsapp.privatesms.feature.finance.PassbookExportFormat
import com.mysmsapp.privatesms.feature.finance.PassbookManualAccountCategory
import com.mysmsapp.privatesms.feature.finance.PassbookManualAccountSide
import com.mysmsapp.privatesms.feature.finance.PassbookManualCashTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookPeriodHeaderTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookPeriodScope
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachResult
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachmentRepository
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptAttachmentViewModel
import com.mysmsapp.privatesms.feature.finance.PassbookReceiptTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookReconciliationTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookRefundLinkingTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookTabTestTags
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class FinancePassbookSectionCallbackWiringTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun istEpoch(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long =
        LocalDateTime
            .of(year, month, day, hour, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun fakeBiometricAuthenticator(): VaultBiometricAuthenticator =
        object : VaultBiometricAuthenticator {
            override fun checkAvailability(
                context: Context,
                allowDeviceCredentialFallback: Boolean,
            ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

            override fun authenticate(
                activity: Activity,
                request: VaultBiometricPromptRequest,
                onResult: (VaultBiometricAuthResult) -> Unit,
            ) {
                onResult(VaultBiometricAuthResult.Succeeded)
            }
        }

    private fun debitSms(
        id: String,
        merchant: String,
        rupees: Int,
        epochMillis: Long,
    ): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = id,
            senderAddress = "AX-HDFCBK",
            body = "Rs.$rupees.00 spent on HDFC Bank A/c XX4321 at $merchant via UPI. Avl Bal Rs.50000.00",
            timestampEpochMillis = epochMillis,
        )

    private fun createInMemoryViewModel(referenceTimeMillis: Long): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = referenceTimeMillis,
            engine = PassbookLedgerEngine(),
            repository = null,
            financeAuthSessionManager = FinanceAuthSessionManager(),
            localMetadataStore = InMemoryPassbookLocalMetadataStore(),
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            customCategoryStore = InMemoryPassbookCustomCategoryStore(),
            budgetStore = InMemoryPassbookBudgetStore(),
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
        )

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_routesAllNinePeriodAndFilterCallbacks_andPreservesStateAcrossTabSwitch() {
        val now = istEpoch(2026, 12, 20)
        val viewModel = createInMemoryViewModel(now)
        val corpus =
            listOf(
                debitSms("sms-2026-07-netflix", "Netflix", 649, istEpoch(2026, 7, 5)),
                debitSms("sms-2026-08-netflix", "Netflix", 649, istEpoch(2026, 8, 5)),
                debitSms("sms-2026-09-netflix", "Netflix", 649, istEpoch(2026, 9, 5)),
                debitSms("sms-2026-10-netflix", "Netflix", 649, istEpoch(2026, 10, 5)),
                debitSms("sms-2026-11-netflix", "Netflix", 649, istEpoch(2026, 11, 5)),
                debitSms("sms-2026-12-netflix", "Netflix", 649, istEpoch(2026, 12, 5)),
                debitSms("sms-2026-12-petcare", "PetCare Clinic", 900, istEpoch(2026, 12, 10)),
                debitSms("sms-2026-12-swiggy", "Swiggy", 1200, istEpoch(2026, 12, 12)),
                PassbookSmsRecord(
                    smsId = "sms-2026-12-usd",
                    senderAddress = "AD-HDFCBK-T",
                    body = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-12-26.",
                    timestampEpochMillis = istEpoch(2026, 12, 15),
                ),
            )
        runBlocking { viewModel.ingestMessages(corpus, referenceTimeMillis = now) }
        val pets = (viewModel.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
        val petTxn =
            viewModel.uiState.value.summary.settledActivity
                .first { it.sourceSmsId == "sms-2026-12-petcare" }
        viewModel.setCategoryKeyOverride(petTxn.id, pets.key)

        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        var showFinanceTab by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                if (showFinanceTab) {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                        onOpenSourceSms = {},
                        passbookViewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. onSelectPeriodScope -> Quarter
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_scope_QUARTER").performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookPeriodScope.Quarter(2026, 4), viewModel.uiState.value.periodScope)

        // 2. onPreviousPeriodClick -> Q3 2026
        composeRule.onNodeWithTag("passbook_prev_month_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookPeriodScope.Quarter(2026, 3), viewModel.uiState.value.periodScope)

        // 3. onNextPeriodClick -> Q4 2026
        composeRule.onNodeWithTag("passbook_next_month_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookPeriodScope.Quarter(2026, 4), viewModel.uiState.value.periodScope)

        // Switch to Year 2026
        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_period_scope_YEAR").performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookPeriodScope.Year(2026), viewModel.uiState.value.periodScope)

        // 4. onToggleCurrencyFilter -> USD
        composeRule.onNodeWithTag("foreign_currency_spend_pill_USD").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("USD", viewModel.uiState.value.selectedCurrencyCode)

        // 5. onToggleCategoryKeyFilter -> custom "Pets" category via filter sheet
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.FILTERS_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_CATEGORY_TOGGLE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_category_${pets.key.rawKey}").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(pets.key, viewModel.uiState.value.selectedCategoryKey)

        // 6. onSetAmountRangeFilter -> [₹500, ₹1500]
        composeRule.onNodeWithTag("passbook_amount_filter_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("500")
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("1500")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(50_000L, viewModel.uiState.value.minAmountPaise)
        assertEquals(150_000L, viewModel.uiState.value.maxAmountPaise)

        // 7. onToggleMerchantFilter (Overview tab -> drills down to Activity)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("top_merchants_card")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(0)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNotNull(viewModel.uiState.value.selectedMerchantKey)

        // 8. onToggleTrendMonthFilter (Overview tab -> drills down to Activity)
        val trendMonth =
            viewModel.uiState.value.spendTrendComparison.points
                .first()
                .yearMonth
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("spend_trends_card")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.trendMonthRow(trendMonth.toString()))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(trendMonth, viewModel.uiState.value.selectedTrendYearMonth)

        // 9. onToggleRecurringBillFilter (Budgets & Bills tab -> drills down to Activity)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("recurring_bills_card")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.recurringBillRow(0)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNotNull(viewModel.uiState.value.selectedRecurringMerchantKey)

        val expectedMerchantKey = viewModel.uiState.value.selectedMerchantKey
        val expectedRecurringKey = viewModel.uiState.value.selectedRecurringMerchantKey

        // Simulate tab switch away and back -> ViewModel preserves period scope & all active filters
        showFinanceTab = false
        composeRule.waitForIdle()
        showFinanceTab = true
        composeRule.waitForIdle()

        val restored = viewModel.uiState.value
        assertEquals(PassbookPeriodScope.Year(2026), restored.periodScope)
        assertEquals("USD", restored.selectedCurrencyCode)
        assertEquals(pets.key, restored.selectedCategoryKey)
        assertEquals(50_000L, restored.minAmountPaise)
        assertEquals(150_000L, restored.maxAmountPaise)
        assertEquals(expectedMerchantKey, restored.selectedMerchantKey)
        assertEquals(trendMonth, restored.selectedTrendYearMonth)
        assertEquals(expectedRecurringKey, restored.selectedRecurringMerchantKey)

        // Clear all filters resets ViewModel filter state without relying on local variables
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON))
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.waitForIdle()

        val cleared = viewModel.uiState.value
        assertFalse(cleared.hasActiveActivityFilters)
        assertNull(cleared.selectedCurrencyCode)
        assertNull(cleared.selectedCategoryKey)
        assertNull(cleared.minAmountPaise)
        assertNull(cleared.maxAmountPaise)
        assertNull(cleared.selectedMerchantKey)
        assertNull(cleared.selectedTrendYearMonth)
        assertNull(cleared.selectedRecurringMerchantKey)
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_quarterAndYearScope_expandRoomWindowBoundsBeyondSixMonths() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val dao = database.passbookDao()
            runBlocking { seedFifteenMonthPassbookDatabase(dao, istZone) }

            val now = istEpoch(2025, 11, 20)
            val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = now,
                    engine = PassbookLedgerEngine(),
                    repository = OfflinePassbookRepository(dao),
                    financeAuthSessionManager = financeAuth,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                    ledgerDebounceMillis = 0L,
                )
            ShadowLooper.idleMainLooper()

            // Initial Month scope (Nov 2025) is capped at 6 months (Jun..Nov 2025) -> Jan 2025 is outside window
            assertFalse(
                "Jan 2025 txn should be outside initial 6-month Room window",
                viewModel.uiState.value.summary.allTransactions
                    .any { it.id == "txn_2025-01_0" },
            )

            composeRule.setContent {
                MySmsTheme {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                        onOpenSourceSms = {},
                        passbookViewModel = viewModel,
                    )
                }
            }
            composeRule.waitForIdle()

            // Select Quarter -> step back to Q1 2025 (> 6 months before Nov 2025)
            composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("passbook_period_scope_QUARTER").performClick()
            composeRule.waitForIdle()
            ShadowLooper.idleMainLooper()
            assertEquals(PassbookPeriodScope.Quarter(2025, 4), viewModel.uiState.value.periodScope)

            repeat(3) {
                composeRule.onNodeWithTag("passbook_prev_month_btn").performClick()
                composeRule.waitForIdle()
                ShadowLooper.idleMainLooper()
            }
            assertEquals(PassbookPeriodScope.Quarter(2025, 1), viewModel.uiState.value.periodScope)
            assertTrue(
                "Q1 2025 must expand Room window bounds beyond 6 months",
                viewModel.uiState.value.filteredSettledActivity
                    .any { it.id == "txn_2025-01_0" },
            )

            // Select Year 2025 -> loads all 11 months of 2025 including Jan 2025
            composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("passbook_period_scope_YEAR").performClick()
            composeRule.waitForIdle()
            ShadowLooper.idleMainLooper()
            assertEquals(PassbookPeriodScope.Year(2025), viewModel.uiState.value.periodScope)
            assertEquals(11, viewModel.uiState.value.filteredSettledActivity.size)
            assertTrue(
                viewModel.uiState.value.filteredSettledActivity
                    .any { it.id == "txn_2025-01_0" },
            )
        } finally {
            database.close()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_fullSettledCsvAndPdfExports_routeThroughViewModelExportStatementToStream() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val pdfFile = File.createTempFile("passbook_full_", ".pdf", context.cacheDir)
        val csvFile = File.createTempFile("passbook_full_", ".csv", context.cacheDir)
        try {
            val dao = database.passbookDao()
            runBlocking { seedFifteenMonthPassbookDatabase(dao, istZone) }

            val now = istEpoch(2025, 11, 20)
            val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = now,
                    engine = PassbookLedgerEngine(),
                    repository = OfflinePassbookRepository(dao),
                    financeAuthSessionManager = financeAuth,
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                    ledgerDebounceMillis = 0L,
                )
            ShadowLooper.idleMainLooper()
            assertTrue(
                "Active summary must be narrower than full 15-month Room history",
                viewModel.uiState.value.summary.settledActivity.size < 15,
            )

            composeRule.setContent {
                MySmsTheme {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                        onOpenSourceSms = {},
                        passbookViewModel = viewModel,
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
            composeRule.waitForIdle()

            // 1. Export FULL_SETTLED as PDF through FinancePassbookSection -> PassbookViewModel.exportStatementToStream
            composeRule
                .onNodeWithTag("passbook_lazy_list")
                .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON))
            composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("passbook_export_csv_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("passbook_export_format_pdf").performClick()
            composeRule.onNodeWithTag("passbook_export_scope_full_settled").performClick()
            composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").performClick()
            composeRule.waitForIdle()

            val shadowActivity = Shadows.shadowOf(composeRule.activity)
            val pdfStarted = shadowActivity.nextStartedActivityForResult
            assertNotNull("PDF export must launch ACTION_CREATE_DOCUMENT", pdfStarted)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, pdfStarted.intent.action)
            assertEquals("application/pdf", pdfStarted.intent.type)
            shadowActivity.receiveResult(
                pdfStarted.intent,
                Activity.RESULT_OK,
                Intent().setData(Uri.fromFile(pdfFile)),
            )
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()

            val pdfBytes = pdfFile.readBytes()
            assertTrue("Exported PDF must be non-empty", pdfBytes.size > 4)
            assertEquals("%PDF", pdfBytes.copyOfRange(0, 4).toString(Charsets.US_ASCII))
            assertEquals(
                PassbookCsvExportFeedback.Success(
                    exportedCount = 15,
                    scope = PassbookCsvExportScope.FULL_SETTLED,
                    format = PassbookExportFormat.PDF,
                ),
                viewModel.uiState.value.csvExportFeedback,
            )

            // 2. Export FULL_SETTLED as CSV through FinancePassbookSection -> PassbookViewModel.exportStatementToStream
            composeRule
                .onNodeWithTag("passbook_lazy_list")
                .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON))
            composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("passbook_export_csv_btn").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("passbook_export_scope_full_settled").performClick()
            composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").performClick()
            composeRule.waitForIdle()

            val csvStarted = shadowActivity.nextStartedActivityForResult
            assertNotNull("CSV export must launch ACTION_CREATE_DOCUMENT", csvStarted)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, csvStarted.intent.action)
            assertEquals("text/csv", csvStarted.intent.type)
            shadowActivity.receiveResult(
                csvStarted.intent,
                Activity.RESULT_OK,
                Intent().setData(Uri.fromFile(csvFile)),
            )
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()

            val csvLines =
                csvFile
                    .readText(Charsets.UTF_8)
                    .trim()
                    .lines()
                    .filter { it.isNotBlank() }
            assertEquals(16, csvLines.size)
            assertTrue(csvLines.any { it.contains("Merchant 2025-01") })
            assertEquals(
                PassbookCsvExportFeedback.Success(
                    exportedCount = 15,
                    scope = PassbookCsvExportScope.FULL_SETTLED,
                    format = PassbookExportFormat.CSV,
                ),
                viewModel.uiState.value.csvExportFeedback,
            )
        } finally {
            pdfFile.delete()
            csvFile.delete()
            database.close()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_filteredCsvExportDialogCountMatchesExportedCsvStreamRows() {
        val now = istEpoch(2026, 12, 20)
        val viewModel = createInMemoryViewModel(now)
        val corpus =
            listOf(
                debitSms("sms-1", "PetCare Clinic", 900, istEpoch(2026, 12, 10)),
                debitSms("sms-2", "PetCare Clinic", 2500, istEpoch(2026, 12, 11)),
                debitSms("sms-3", "Swiggy", 800, istEpoch(2026, 12, 12)),
            )
        runBlocking { viewModel.ingestMessages(corpus, referenceTimeMillis = now) }
        val pets = (viewModel.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
        viewModel.uiState.value.summary.settledActivity
            .filter { it.sourceSmsId == "sms-1" || it.sourceSmsId == "sms-2" }
            .forEach { viewModel.setCategoryKeyOverride(it.id, pets.key) }

        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)

        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Switch to Activity tab and filter by custom category "Pets" (2 rows) and amount <= ₹1,000 (1 row: sms-1)
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.FILTERS_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_CATEGORY_TOGGLE)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_category_${pets.key.rawKey}").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_amount_filter_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("1000")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(1, viewModel.uiState.value.filteredSettledActivity.size)

        // Open CSV export dialog and verify dialog filtered count matches ViewModel
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_export_csv_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_export_csv_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithTag("passbook_export_scope_active_filtered")
            .assertTextContains("(1", substring = true)

        // Verify exportCsvToStream writes the exact same 1 filtered row (header + 1 data row)
        val out = ByteArrayOutputStream()
        viewModel.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { out }
        ShadowLooper.idleMainLooper()

        val csvLines =
            out
                .toString(Charsets.UTF_8.name())
                .trim()
                .lines()
                .filter { it.isNotBlank() }
        assertEquals(2, csvLines.size)
        assertTrue(csvLines[1].contains("900.00"))
        assertFalse(csvLines[1].contains("2500.00"))
    }

    @Test
    fun financePassbookSection_handlesNullAndNonNullPassbookReceiptViewModel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val tempFilesDir = Files.createTempDirectory("passbook_receipt_wiring_test").toFile()
        val viewModelStore = ViewModelStore()
        try {
            val now = istEpoch(2026, 12, 20)
            val passbookViewModel = createInMemoryViewModel(now)
            runBlocking {
                passbookViewModel.ingestMessages(
                    listOf(debitSms("sms-receipt-1", "Swiggy", 1200, istEpoch(2026, 12, 12))),
                    referenceTimeMillis = now,
                )
            }
            val txn =
                passbookViewModel.uiState.value.summary.settledActivity
                    .first()
            passbookViewModel.selectTransaction(txn.id)

            val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
            val receiptViewModel = createTestReceiptViewModel(context, database, tempFilesDir, viewModelStore)
            var activeReceiptViewModel by mutableStateOf<PassbookReceiptAttachmentViewModel?>(null)

            composeRule.setContent {
                MySmsTheme {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                        onOpenSourceSms = {},
                        passbookViewModel = passbookViewModel,
                        passbookReceiptViewModel = activeReceiptViewModel,
                    )
                }
            }
            composeRule.waitForIdle()

            // Null passbookReceiptViewModel provides null LocalPassbookReceiptHostCallbacks -> receipt strip hidden
            composeRule.onAllNodesWithTag(PassbookReceiptTestTags.STRIP).assertCountEquals(0)

            // Non-null passbookReceiptViewModel wires LocalPassbookReceiptHostCallbacks -> receipt controls shown
            activeReceiptViewModel = receiptViewModel
            composeRule.waitForIdle()
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(PassbookReceiptTestTags.STRIP).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PHOTO_BUTTON).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(PassbookReceiptTestTags.ADD_PDF_BUTTON).performScrollTo().assertIsDisplayed()
        } finally {
            viewModelStore.clear()
            database.close()
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_manualCashSaveAndDelete_reconcileNetWorthAndCleanUpReceipts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val tempFilesDir = Files.createTempDirectory("passbook_manual_cash_wiring_test").toFile()
        try {
            val now = istEpoch(2026, 12, 20)
            val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
            val localMetadataStore = InMemoryPassbookLocalMetadataStore()
            val categoryOverrideStore = InMemoryPassbookCategoryOverrideStore()
            val netWorthStore = InMemoryPassbookNetWorthStore()
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val receiptRepository =
                PassbookReceiptAttachmentRepository(
                    context = context,
                    dao = database.passbookReceiptAttachmentDao(),
                    vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempFilesDir, key),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = now,
                    engine = PassbookLedgerEngine(),
                    repository = null,
                    financeAuthSessionManager = financeAuth,
                    localMetadataStore = localMetadataStore,
                    categoryOverrideStore = categoryOverrideStore,
                    customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                    budgetStore = InMemoryPassbookBudgetStore(),
                    netWorthStore = netWorthStore,
                    receiptAttachmentRepository = receiptRepository,
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val manualAccount =
                requireNotNull(
                    viewModel.createManualAccount(
                        name = "Cash Reserve",
                        side = PassbookManualAccountSide.ASSET,
                        category = PassbookManualAccountCategory.OTHER_ASSET,
                        currentBalancePaise = 1_000_000L,
                    ),
                )
            val pets = (viewModel.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
            val initialSnapshotCount = netWorthStore.snapshots.value.size

            composeRule.setContent {
                MySmsTheme {
                    FinancePassbookSection(
                        activity = composeRule.activity,
                        financeAuthSessionManager = financeAuth,
                        vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                        onOpenSourceSms = {},
                        passbookViewModel = viewModel,
                    )
                }
            }
            composeRule.waitForIdle()

            // Save manual cash expense with custom category & linked manual Net Worth account via UI
            composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag("passbook_lazy_list")
                .performScrollToNode(hasTestTag(PassbookManualCashTestTags.ADD_CASH_BUTTON))
            composeRule.onNodeWithTag(PassbookManualCashTestTags.ADD_CASH_BUTTON).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(PassbookManualCashTestTags.ACCOUNT_PICKER_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule
                .onNodeWithTag(PassbookManualCashTestTags.accountPickerOption(manualAccount.accountId))
                .performScrollTo()
                .performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performScrollTo().performTextInput("500")
            composeRule
                .onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT)
                .performScrollTo()
                .performTextInput("Pet Store")
            composeRule
                .onNodeWithTag(PassbookManualCashTestTags.categoryChipByKey(pets.key))
                .performScrollTo()
                .performClick()
            composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
            composeRule.waitForIdle()
            ShadowLooper.idleMainLooper()

            val savedExpense = localMetadataStore.manualCashExpenses.value.single()
            assertEquals(manualAccount.accountId, savedExpense.accountId)
            assertEquals(50_000L, savedExpense.amountPaise)
            assertNull(savedExpense.category)
            assertTrue(savedExpense.adjustsManualNetWorthBalance)
            assertEquals(pets.key, viewModel.uiState.value.categoryKeyOverrides[savedExpense.id])
            assertEquals(
                950_000L,
                netWorthStore.manualAccounts.value
                    .first { it.accountId == manualAccount.accountId }
                    .currentBalancePaise,
            )
            assertTrue(netWorthStore.snapshots.value.size >= initialSnapshotCount)

            // Attach an encrypted PDF receipt to the manual cash entry
            val attachResult =
                runBlocking {
                    receiptRepository.attachFromStream(
                        transactionId = savedExpense.id,
                        displayName = "pet_receipt.pdf",
                        mimeType = "application/pdf",
                        openInputStream = {
                            ByteArrayInputStream("%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".toByteArray())
                        },
                        nowEpochMillis = now,
                    )
                }
            assertTrue(attachResult is PassbookReceiptAttachResult.Success)
            assertEquals(
                1,
                runBlocking { database.passbookReceiptAttachmentDao().countByTransactionId(savedExpense.id) },
            )

            // Delete manual cash expense via transaction detail sheet -> reconciles Net Worth & deletes receipt
            viewModel.selectTransaction(savedExpense.id)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("detail_delete_cash_button").performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_BUTTON).performClick()
            composeRule.waitForIdle()
            ShadowLooper.idleMainLooper()

            assertTrue(localMetadataStore.manualCashExpenses.value.isEmpty())
            assertNull(categoryOverrideStore.keyOverrides.value[savedExpense.id])
            assertEquals(
                1_000_000L,
                netWorthStore.manualAccounts.value
                    .first { it.accountId == manualAccount.accountId }
                    .currentBalancePaise,
            )
            assertEquals(
                0,
                runBlocking { database.passbookReceiptAttachmentDao().countByTransactionId(savedExpense.id) },
            )
        } finally {
            database.close()
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_restoreAllHiddenAccounts_restoresSmsAndManualNetWorthAccounts() {
        val now = istEpoch(2026, 12, 20)
        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val netWorthStore = InMemoryPassbookNetWorthStore()
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = now,
                engine = PassbookLedgerEngine(),
                repository = null,
                financeAuthSessionManager = financeAuth,
                localMetadataStore = localMetadataStore,
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                netWorthStore = netWorthStore,
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(debitSms("sms-hide-1", "Swiggy", 450, istEpoch(2026, 12, 10))),
                referenceTimeMillis = now,
            )
        }
        val smsAccountId =
            viewModel.uiState.value.summary.accounts
                .first()
                .accountId
        val manualAccount =
            requireNotNull(
                viewModel.createManualAccount(
                    name = "Gold ETF",
                    side = PassbookManualAccountSide.ASSET,
                    category = PassbookManualAccountCategory.GOLD,
                    currentBalancePaise = 2_500_000L,
                ),
            )
        viewModel.setAccountHidden(smsAccountId, true)
        viewModel.setManualAccountHidden(manualAccount.accountId, true)
        assertTrue(localMetadataStore.hiddenAccountIds.value.contains(smsAccountId))
        assertTrue(
            netWorthStore.manualAccounts.value
                .first { it.accountId == manualAccount.accountId }
                .isHidden,
        )

        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON))
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.RESTORE_ALL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        ShadowLooper.idleMainLooper()

        assertTrue(localMetadataStore.hiddenAccountIds.value.isEmpty())
        assertTrue(
            viewModel.uiState.value.hiddenAccounts
                .isEmpty(),
        )
        assertFalse(
            netWorthStore.manualAccounts.value
                .first { it.accountId == manualAccount.accountId }
                .isHidden,
        )
        assertTrue(
            viewModel.uiState.value.manualAccounts
                .none { it.isHidden },
        )
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_setCategoryKeyOverrideOnManualCash_syncsManualCashCategory() {
        val now = istEpoch(2026, 12, 20)
        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val categoryOverrideStore = InMemoryPassbookCategoryOverrideStore()
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = now,
                engine = PassbookLedgerEngine(),
                repository = null,
                financeAuthSessionManager = financeAuth,
                localMetadataStore = localMetadataStore,
                categoryOverrideStore = categoryOverrideStore,
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        viewModel.upsertManualCashExpense(
            ManualCashExpense(
                id = "manual_cash_cat_sync",
                merchantName = "Local Cafe",
                amountPaise = 35_000L,
                occurredAtEpochMillis = istEpoch(2026, 12, 12),
                category = PassbookExpenseCategory.FOOD_AND_DINING,
            ),
        )
        val pets = (viewModel.addCustomCategory("Pets") as PassbookCustomCategoryCreateResult.Created).category
        val manualId =
            localMetadataStore.manualCashExpenses.value
                .single()
                .id

        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Switch manual cash entry to custom category -> clears ManualCashExpense.category and stores key override
        viewModel.selectTransaction(manualId)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("category_chip_${pets.key.rawKey}").performScrollTo().performClick()
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        assertEquals(pets.key, viewModel.uiState.value.categoryKeyOverrides[manualId])
        assertNull(
            localMetadataStore.manualCashExpenses.value
                .first { it.id == manualId }
                .category,
        )

        // Switch manual cash entry to built-in Travel -> clears key override and syncs ManualCashExpense.category
        viewModel.selectTransaction(manualId)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("category_chip_${PassbookExpenseCategory.TRAVEL.name}")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("save_override_button").performClick()
        composeRule.waitForIdle()

        assertNull(viewModel.uiState.value.categoryKeyOverrides[manualId])
        assertEquals(
            PassbookExpenseCategory.TRAVEL,
            localMetadataStore.manualCashExpenses.value
                .first { it.id == manualId }
                .category,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_linkAndUnlinkRefund_routesThroughViewModelAndEnforcesCurrency() {
        val now = istEpoch(2026, 12, 20)
        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = now,
                engine = PassbookLedgerEngine(),
                repository = null,
                financeAuthSessionManager = financeAuth,
                localMetadataStore = localMetadataStore,
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(
                    debitSms("sms-debit-inr", "Amazon", 1000, istEpoch(2026, 12, 10)),
                    PassbookSmsRecord(
                        smsId = "sms-refund-inr",
                        senderAddress = "AX-HDFCBK",
                        body = "Rs.1000.00 credited to HDFC Bank A/c XX4321 as refund from Amazon on 12-12-26.",
                        timestampEpochMillis = istEpoch(2026, 12, 12),
                    ),
                    PassbookSmsRecord(
                        smsId = "sms-debit-usd",
                        senderAddress = "AD-HDFCBK-T",
                        body = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-12-26.",
                        timestampEpochMillis = istEpoch(2026, 12, 15),
                    ),
                ),
                referenceTimeMillis = now,
            )
        }
        val allTxns = viewModel.uiState.value.summary.allTransactions
        val inrDebit = allTxns.first { it.sourceSmsId == "sms-debit-inr" }
        val inrRefund = allTxns.first { it.sourceSmsId == "sms-refund-inr" }
        val usdDebit = allTxns.first { it.sourceSmsId == "sms-debit-usd" }

        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        viewModel.selectTransaction(inrRefund.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Link refund through UI -> routes through PassbookViewModel.linkRefund
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.suggestionLinkButton(inrDebit.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, viewModel.uiState.value.refundLinks.size)
        assertEquals(
            inrRefund.id,
            localMetadataStore.refundLinks.value
                .single()
                .refundTransactionId,
        )
        assertEquals(
            inrDebit.id,
            localMetadataStore.refundLinks.value
                .single()
                .debitTransactionId,
        )

        // Unlink refund through UI -> routes through PassbookViewModel.unlinkRefund
        composeRule
            .onNodeWithTag(PassbookRefundLinkingTestTags.unlinkButton(inrRefund.id, inrDebit.id))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(
            viewModel.uiState.value.refundLinks
                .isEmpty(),
        )
        assertTrue(localMetadataStore.refundLinks.value.isEmpty())

        // Verify ViewModel currency guard rejects mismatched-currency refund linking
        viewModel.linkRefund(
            refundTransactionId = inrRefund.id,
            debitTransactionId = usdDebit.id,
            appliedAmountPaise = 10_000L,
        )
        assertTrue(
            viewModel.uiState.value.refundLinks
                .isEmpty(),
        )
    }

    @Test
    @Suppress("LongMethod")
    fun financePassbookSection_setFinancialMonthStartDay_updatesViewModelAndClearsSelections() {
        val now = istEpoch(2026, 12, 20)
        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = now,
                engine = PassbookLedgerEngine(),
                repository = null,
                financeAuthSessionManager = financeAuth,
                localMetadataStore = localMetadataStore,
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                customCategoryStore = InMemoryPassbookCustomCategoryStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(
                    debitSms("sms-month-11", "Swiggy", 750, istEpoch(2026, 11, 10)),
                    debitSms("sms-month-12", "Swiggy", 900, istEpoch(2026, 12, 12)),
                ),
                referenceTimeMillis = now,
            )
        }
        viewModel.toggleTrendMonthFilter(YearMonth.of(2026, 12))
        viewModel.toggleCalendarDateSelection(LocalDate.of(2026, 12, 12))
        viewModel.navigateCalendarMonth(-1)
        assertEquals(1, viewModel.uiState.value.financialMonthStartDay)
        assertNotNull(viewModel.uiState.value.selectedTrendYearMonth)
        assertNotNull(viewModel.uiState.value.selectedCalendarDate)

        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookPeriodHeaderTestTags.SCOPE_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_cycle_start_day_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_cycle_day_15").performScrollTo().performClick()
        composeRule.onNodeWithTag("passbook_cycle_start_day_apply_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(15, viewModel.uiState.value.financialMonthStartDay)
        assertEquals(15, localMetadataStore.financialMonthStartDay.value)
        assertNotNull(viewModel.uiState.value.activeFinancialCycleDateRange)
        assertTrue(
            viewModel.uiState.value.activeFinancialCycleDateRange
                .orEmpty()
                .contains("15"),
        )
    }

    @Test
    fun financePassbookSection_reconciliationAdjustmentUsesLocalizedStringsAndUndoDeletesEntry() {
        val now = istEpoch(2026, 12, 20)
        val localMetadataStore = InMemoryPassbookLocalMetadataStore()
        val financeAuth = FinanceAuthSessionManager(clockMillis = { now }, pbkdf2Iterations = 10_000)
        val viewModel = createReconciliationWiringTestViewModel(now, financeAuth, localMetadataStore)
        val account =
            viewModel.uiState.value.summary.accounts
                .first()

        composeRule.setContent {
            MySmsTheme {
                FinancePassbookSection(
                    activity = composeRule.activity,
                    financeAuthSessionManager = financeAuth,
                    vaultBiometricAuthenticator = fakeBiometricAuthenticator(),
                    onOpenSourceSms = {},
                    passbookViewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON))
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(account.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountReconcileButton(account.accountId))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT).performTextInput("99999")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_PROCEED).performClick()
        composeRule.waitForIdle()

        val created = localMetadataStore.manualCashExpenses.value.single()
        val expectedMerchant =
            composeRule.activity.getString(
                com.mysmsapp.privatesms.feature.finance.R.string.passbook_reconcile_adjustment_merchant,
            )
        val expectedNote =
            composeRule.activity.getString(
                com.mysmsapp.privatesms.feature.finance.R.string.passbook_reconcile_adjustment_note,
            )
        assertEquals(expectedMerchant, created.merchantName)
        assertEquals(expectedNote, created.note)

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()
        assertTrue(localMetadataStore.manualCashExpenses.value.isEmpty())
    }

    private fun createReconciliationWiringTestViewModel(
        now: Long,
        financeAuth: FinanceAuthSessionManager,
        localMetadataStore: InMemoryPassbookLocalMetadataStore,
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = now,
            engine = PassbookLedgerEngine(),
            repository = null,
            financeAuthSessionManager = financeAuth,
            localMetadataStore = localMetadataStore,
            categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
            customCategoryStore = InMemoryPassbookCustomCategoryStore(),
            budgetStore = InMemoryPassbookBudgetStore(),
            defaultDispatcher = Dispatchers.Unconfined,
            ioDispatcher = Dispatchers.Unconfined,
        ).apply {
            runBlocking {
                ingestMessages(
                    listOf(debitSms("sms-recon-1", "Swiggy", 1200, istEpoch(2026, 12, 12))),
                    referenceTimeMillis = now,
                )
            }
        }
}

private fun createTestReceiptViewModel(
    context: Context,
    database: PrivateSmsDatabase,
    tempFilesDir: File,
    viewModelStore: ViewModelStore,
): PassbookReceiptAttachmentViewModel {
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempFilesDir, key)
    val repository =
        PassbookReceiptAttachmentRepository(
            context = context,
            dao = database.passbookReceiptAttachmentDao(),
            vaultCrypto = vaultCrypto,
        )
    val factory =
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PassbookReceiptAttachmentViewModel(
                    context = context,
                    repository = repository,
                ) as T
        }
    return ViewModelProvider(viewModelStore, factory)[PassbookReceiptAttachmentViewModel::class.java]
}

@Suppress("LongMethod")
private suspend fun seedFifteenMonthPassbookDatabase(
    dao: PassbookDao,
    istZone: ZoneId,
) {
    val accountTs =
        LocalDateTime
            .of(2025, 11, 20, 12, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()
    val anchorYm = YearMonth.of(2025, 11)
    val smsRows =
        (0 until 15).map { monthsBack ->
            val ym = anchorYm.minusMonths(monthsBack.toLong())
            val ts =
                LocalDate
                    .of(ym.year, ym.monthValue, 10)
                    .atTime(12, 0)
                    .atZone(istZone)
                    .toInstant()
                    .toEpochMilli()
            SmsMessageMetaEntity(
                smsId = "sms_${ym}_0",
                senderAddress = "AD-HDFCBK-T",
                previewBody = "Rs.500.00 debited at Merchant $ym",
                timestampEpochMillis = ts,
                simSlot = 0,
                category = "Transactions",
                createdAt = ts,
                updatedAt = ts,
            )
        }
    dao.upsertSmsMessages(smsRows)
    dao.upsertAccounts(
        listOf(
            FinancialAccountEntity(
                accountId = "acct_hdfc_4321",
                institution = "HDFC Bank",
                displayName = "HDFC Savings",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                reportedBalancePaise = 5_000_000L,
                availableCreditLimitPaise = null,
                cycleUpiSpendPaise = 0L,
                lastSmsTimestampMillis = accountTs,
                lastSmsId = "sms_2025-11_0",
                createdAt = accountTs,
                updatedAt = accountTs,
            ),
        ),
    )
    val entities =
        (0 until 15).map { monthsBack ->
            val ym = anchorYm.minusMonths(monthsBack.toLong())
            val ts =
                LocalDate
                    .of(ym.year, ym.monthValue, 10)
                    .atTime(12, 0)
                    .atZone(istZone)
                    .toInstant()
                    .toEpochMilli()
            FinancialTransactionEntity(
                id = "txn_${ym}_0",
                sourceSmsId = "sms_${ym}_0",
                pairedSourceSmsId = null,
                accountId = "acct_hdfc_4321",
                counterpartyAccountId = null,
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                counterpartyLast4 = null,
                state = FinancialTransactionState.POSTED_EXPENSE,
                mandateStatus = MandateLifecycleStatus.NONE,
                supersededByTransactionId = null,
                matchedMandateId = null,
                umnOrMandateRef = null,
                rrn = "rrn_${ym}_0",
                merchantRaw = "MERCHANT $ym",
                merchantNormalized = "merchant $ym",
                merchantDisplayName = "Merchant $ym",
                amountPaise = 50_000L,
                currencyCode = FinancialTransaction.DEFAULT_CURRENCY_CODE,
                maxMandateCapPaise = null,
                scheduledDebitEpochMillis = null,
                occurredAtEpochMillis = ts,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
                reportedBalanceAfterPaise = 5_000_000L,
                availableLimitAfterPaise = null,
                confidence = 0.95f,
                userOverridden = false,
                createdAt = ts,
                updatedAt = ts,
            )
        }
    dao.upsertTransactions(entities)
}
