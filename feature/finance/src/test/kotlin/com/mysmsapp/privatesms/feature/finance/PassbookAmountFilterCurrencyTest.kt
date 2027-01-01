package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1180dp-xxhdpi")
class PassbookAmountFilterCurrencyTest {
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

    @Test
    fun resolvePassbookAmountFilterCurrencyCode_prefersSelectedThenSoleAvailableThenDefault() {
        assertEquals("JPY", resolvePassbookAmountFilterCurrencyCode("jpy", listOf("INR", "JPY")))
        assertEquals("JPY", resolvePassbookAmountFilterCurrencyCode(null, listOf("JPY")))
        assertEquals("INR", resolvePassbookAmountFilterCurrencyCode(null, listOf("INR", "JPY")))
        assertEquals("INR", resolvePassbookAmountFilterCurrencyCode(null, emptyList()))
    }

    @Test
    @Suppress("LongMethod")
    fun singleCurrencyJpyLedger_scalesValidatesFiltersAndFormatsChipsIncludingHideBalances() {
        val vm = createViewModel(buildJpyOnlyMessages())
        assertEquals(listOf("JPY"), vm.uiState.value.availableCurrencyCodes)
        assertNull(vm.uiState.value.selectedCurrencyCode)

        renderPassbookScreen(vm)
        openActivityTab()

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_filters")
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_amount_filter_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Single-currency ledger hides currency selector and displays ¥ labels
        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_amount_filter_currency_selector").assertDoesNotExist()
        composeRule.onNodeWithText("Minimum amount (¥)").assertIsDisplayed()
        composeRule.onNodeWithText("Maximum amount (¥)").assertIsDisplayed()

        // Decimal input is rejected for zero-decimal JPY with currency-scoped error
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("1000.5")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_amount_filter_error")
            .assertIsDisplayed()
            .assertTextContains("Enter a valid amount in JPY.", substring = true)

        // Valid integer range 1000..5000 stores 1000L..5000L and matches 3000L JPY txn
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("1000")
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("5000")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_amount_filter_dialog").assertDoesNotExist()
        assertEquals(1_000L, vm.uiState.value.minAmountPaise)
        assertEquals(5_000L, vm.uiState.value.maxAmountPaise)
        assertEquals(
            listOf("Tokyo Ramen"),
            vm.uiState.value.filteredSettledActivity
                .map { it.merchantDisplayName },
        )

        // Both filter-sheet amount chip and active-filters-bar chip render ¥1,000 – ¥5,000
        composeRule
            .onNodeWithTag("passbook_amount_filter_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("¥1,000 – ¥5,000", substring = true)
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_active_filters")
        composeRule
            .onNodeWithTag(PassbookActiveFiltersTestTags.AMOUNT_CHIP)
            .assertIsDisplayed()
            .assertTextContains("¥1,000 – ¥5,000", substring = true)

        // Privacy masking uses ¥••••• and spoken "Amount hidden", and dialog reveals 1000 (1x scale)
        vm.toggleHideBalances()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_active_filters")
        composeRule
            .onNodeWithTag(PassbookActiveFiltersTestTags.AMOUNT_CHIP)
            .assertIsDisplayed()
            .assertTextContains("¥••••• – ¥•••••", substring = true)
            .assertContentDescriptionContains("Amount hidden – Amount hidden", substring = true)
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_filters")
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_amount_filter_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("¥••••• – ¥•••••", substring = true)
            .assertContentDescriptionContains("Amount hidden – Amount hidden", substring = true)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1000", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_amount_min_reveal_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_amount_min_input").assertTextContains("1000", substring = true)
    }

    @Test
    @Suppress("LongMethod")
    fun multiCurrencyLedger_dialogCurrencySelectorScopesCurrencyAndBoundsTogether() {
        val vm = createViewModel(buildMultiCurrencyInrAndJpyMessages())
        assertEquals(listOf("INR", "JPY"), vm.uiState.value.availableCurrencyCodes)
        assertNull(vm.uiState.value.selectedCurrencyCode)

        renderPassbookScreen(vm)
        openActivityTab()

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("settled_activity_filters")
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_amount_filter_chip")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        // Currency selector is visible, defaults to INR, and meets 48dp + RadioButton semantics
        composeRule.onNodeWithTag("passbook_amount_filter_currency_selector").assertIsDisplayed()
        composeRule
            .onNodeWithTag("passbook_amount_filter_currency_INR")
            .assertIsDisplayed()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertContentDescriptionContains("Filter amount in INR", substring = true)
        composeRule.onNodeWithText("Minimum amount (₹)").assertIsDisplayed()

        // Select JPY in dialog -> labels update to ¥
        composeRule
            .onNodeWithTag("passbook_amount_filter_currency_JPY")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertContentDescriptionContains("Filter amount in JPY", substring = true)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_amount_filter_currency_JPY").assertIsSelected()
        composeRule.onNodeWithText("Minimum amount (¥)").assertIsDisplayed()
        composeRule.onNodeWithText("Maximum amount (¥)").assertIsDisplayed()

        // Enter 1000..5000 and apply -> scopes both currency (JPY) and amount (1000L..5000L)
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("1000")
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("5000")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()

        assertEquals("JPY", vm.uiState.value.selectedCurrencyCode)
        assertEquals(1_000L, vm.uiState.value.minAmountPaise)
        assertEquals(5_000L, vm.uiState.value.maxAmountPaise)
        assertEquals(
            listOf("Tokyo Ramen"),
            vm.uiState.value.filteredSettledActivity
                .map { it.merchantDisplayName },
        )
        assertTrue(
            vm.uiState.value.filteredSettledActivity
                .all { it.currencyCode == "JPY" },
        )
    }

    @Test
    fun dialogLabelsAndValidationCopy_adaptToUsdAndEur() {
        var appliedUsd: Pair<Long?, Long?>? = null
        composeRule.setContent {
            MySmsTheme {
                PassbookAmountFilterDialog(
                    initialMinPaise = null,
                    initialMaxPaise = null,
                    selectedCurrencyCode = "USD",
                    availableCurrencyCodes = listOf("INR", "USD"),
                    onDismiss = {},
                    onApply = { min, max -> appliedUsd = min to max },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_amount_filter_currency_selector").assertDoesNotExist()
        composeRule.onNodeWithText("Minimum amount ($)").assertIsDisplayed()
        composeRule.onNodeWithText("Maximum amount ($)").assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("abc")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_amount_filter_error")
            .assertIsDisplayed()
            .assertTextContains("Enter a valid amount in USD.", substring = true)

        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("passbook_amount_min_input").performScrollTo().performTextInput("10")
        composeRule.onNodeWithTag("passbook_amount_max_input").performScrollTo().performTextInput("50")
        composeRule.onNodeWithTag("passbook_amount_filter_apply_button").performClick()
        composeRule.waitForIdle()

        assertEquals(1_000L to 5_000L, appliedUsd)
    }

    @Test
    fun toggleCurrencyFilter_clearsStaleAmountRangeOnCurrencySwitchOrMultiCurrencyClear() {
        val multiVm = createViewModel(buildMultiCurrencyInrAndJpyMessages())
        multiVm.toggleCurrencyFilter("JPY")
        assertTrue(multiVm.setAmountRangeFilter(minPaise = 1_000L, maxPaise = 5_000L))
        assertEquals("JPY", multiVm.uiState.value.selectedCurrencyCode)
        assertTrue(multiVm.uiState.value.hasActiveAmountFilter)

        // Switching to INR clears stale JPY amount bounds
        multiVm.toggleCurrencyFilter("INR")
        assertEquals("INR", multiVm.uiState.value.selectedCurrencyCode)
        assertFalse(multiVm.uiState.value.hasActiveAmountFilter)
        assertNull(multiVm.uiState.value.minAmountPaise)
        assertNull(multiVm.uiState.value.maxAmountPaise)

        // Setting INR range then clearing currency chip on multi-currency ledger clears amount bounds
        assertTrue(multiVm.setAmountRangeFilter(minPaise = 10_000L, maxPaise = 50_000L))
        assertTrue(multiVm.uiState.value.hasActiveAmountFilter)
        multiVm.toggleCurrencyFilter("INR")
        assertNull(multiVm.uiState.value.selectedCurrencyCode)
        assertFalse(multiVm.uiState.value.hasActiveAmountFilter)

        // Single-currency JPY ledger preserves amount bounds when toggling the sole currency
        val singleVm = createViewModel(buildJpyOnlyMessages())
        assertTrue(singleVm.setAmountRangeFilter(minPaise = 1_000L, maxPaise = 5_000L))
        singleVm.toggleCurrencyFilter("JPY")
        assertEquals("JPY", singleVm.uiState.value.selectedCurrencyCode)
        assertEquals(1_000L, singleVm.uiState.value.minAmountPaise)
        assertEquals(5_000L, singleVm.uiState.value.maxAmountPaise)
        singleVm.toggleCurrencyFilter("JPY")
        assertNull(singleVm.uiState.value.selectedCurrencyCode)
        assertEquals(1_000L, singleVm.uiState.value.minAmountPaise)
        assertEquals(5_000L, singleVm.uiState.value.maxAmountPaise)
    }

    private fun renderPassbookScreen(vm: PassbookViewModel) {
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
                    onSearchQueryChange = vm::setSearchQuery,
                    onSelectDirectionFilter = vm::setDirectionFilter,
                    onSelectActivitySortOrder = vm::setActivitySortOrder,
                    onToggleCurrencyFilter = vm::toggleCurrencyFilter,
                    onSetAmountRangeFilter = { min, max -> vm.setAmountRangeFilter(min, max) },
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun openActivityTab() {
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToKey("passbook_tab_bar")
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
    }

    private fun createViewModel(messages: List<PassbookSmsRecord>): PassbookViewModel {
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(messages = messages, referenceTimeMillis = NOV_18 + 86_400_000L)
        }
        return vm
    }

    private fun buildJpyOnlyMessages(): List<PassbookSmsRecord> =
        listOf(
            PassbookSmsRecord(
                smsId = "SMS-JPY-SMALL",
                senderAddress = "AX-HDFCBK-S",
                body = "Spent JPY 500 on HDFC Bank A/c XX4321 at Konbini on 12-11-2026 Ref 888877776601.",
                timestampEpochMillis = NOV_12,
                category = "TRANSACTIONS",
            ),
            PassbookSmsRecord(
                smsId = "SMS-JPY-MID",
                senderAddress = "AX-HDFCBK-S",
                body = "Spent JPY 3000 on HDFC Bank A/c XX4321 at Tokyo Ramen on 15-11-2026 Ref 888877776602.",
                timestampEpochMillis = NOV_15,
                category = "TRANSACTIONS",
            ),
            PassbookSmsRecord(
                smsId = "SMS-JPY-LARGE",
                senderAddress = "AX-HDFCBK-S",
                body = "Spent JPY 9000 on HDFC Bank A/c XX4321 at Shinkansen on 18-11-2026 Ref 888877776603.",
                timestampEpochMillis = NOV_18,
                category = "TRANSACTIONS",
            ),
        )

    private fun buildMultiCurrencyInrAndJpyMessages(): List<PassbookSmsRecord> =
        buildJpyOnlyMessages() +
            listOf(
                // ₹25.00 == 2500 paise (raw minor units fall inside 1000..5000 if currency isn't scoped!)
                PassbookSmsRecord(
                    smsId = "SMS-INR-SMALL",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.25.00 on HDFC Bank A/c XX4321 at Chai Stall on 16-11-2026 via UPI Ref 888877776604.",
                    timestampEpochMillis = NOV_15 + 86_400_000L,
                    category = "TRANSACTIONS",
                ),
                PassbookSmsRecord(
                    smsId = "SMS-INR-MID",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.1250.00 on HDFC Bank A/c XX4321 at Alpha Cafe on 17-11-2026 via UPI Ref 888877776605.",
                    timestampEpochMillis = NOV_18 - 86_400_000L,
                    category = "TRANSACTIONS",
                ),
            )

    private companion object {
        const val NOV_12 = 1_794_480_000_000L // 2026-11-12T10:40:00Z
        const val NOV_15 = 1_794_739_200_000L // 2026-11-15T10:40:00Z
        const val NOV_18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
    }
}
