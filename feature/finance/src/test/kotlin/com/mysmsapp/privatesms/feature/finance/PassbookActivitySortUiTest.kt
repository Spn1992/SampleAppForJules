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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
class PassbookActivitySortUiTest {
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
    fun sortChipAndMenu_meetTouchTargetsSemanticsAndReorderRows() {
        val vm = createViewModel(multiCurrency = false)
        renderPassbookScreen(vm)
        openActivityTab()

        // Default NEWEST_FIRST order: Zeta Mart (Nov 18) above Alpha Cafe (Nov 12).
        val zetaTopInitial =
            composeRule
                .onNodeWithText("Zeta Mart", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val alphaTopInitial =
            composeRule
                .onNodeWithText("Alpha Cafe", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Expected Zeta Mart above Alpha Cafe initially", zetaTopInitial < alphaTopInitial)

        openFiltersSheet()

        val sortChip = composeRule.onNodeWithTag("passbook_activity_sort_chip")
        sortChip.performScrollTo().assertIsDisplayed()
        sortChip.assertHeightIsAtLeast(48.dp)
        sortChip.assertContentDescriptionContains("Newest first", substring = true)

        sortChip.performClick()
        composeRule.waitForIdle()

        PassbookActivitySortOrder.entries.forEach { option ->
            composeRule
                .onNodeWithTag("passbook_sort_option_${option.name}")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        composeRule.onNodeWithTag("passbook_sort_option_MERCHANT_A_TO_Z").performClick()
        composeRule.waitForIdle()

        assertEquals(PassbookActivitySortOrder.MERCHANT_A_TO_Z, vm.uiState.value.activitySortOrder)
        assertEquals(
            listOf("Alpha Cafe", "Zeta Mart"),
            vm.uiState.value.filteredSettledActivity
                .map { it.merchantDisplayName },
        )
        sortChip.assertContentDescriptionContains("Merchant: A to Z", substring = true)

        closeFiltersSheet()

        // Non-default sort is surfaced as a dismissible summary chip below the search bar
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.ACTIVE_SORT_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        val alphaTopSorted =
            composeRule
                .onNodeWithText("Alpha Cafe", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val zetaTopSorted =
            composeRule
                .onNodeWithText("Zeta Mart", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Expected Alpha Cafe above Zeta Mart after MERCHANT_A_TO_Z", alphaTopSorted < zetaTopSorted)
    }

    @Test
    fun amountSort_showsMultiCurrencyHelperNoteOnlyWhenMultipleCurrenciesUnfiltered() {
        val vm = createViewModel(multiCurrency = true)
        renderPassbookScreen(vm)
        openActivityTab()

        composeRule.onNodeWithTag("passbook_sort_multi_currency_note").assertDoesNotExist()

        openFiltersSheet()
        composeRule.onNodeWithTag("passbook_activity_sort_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_sort_option_AMOUNT_HIGH_TO_LOW").performClick()
        composeRule.waitForIdle()
        closeFiltersSheet()

        composeRule.onNodeWithTag("passbook_sort_multi_currency_note").assertIsDisplayed()

        openFiltersSheet()
        composeRule.onNodeWithTag("passbook_currency_filter_INR").performScrollTo().performClick()
        composeRule.waitForIdle()
        closeFiltersSheet()
        composeRule.onNodeWithTag("passbook_sort_multi_currency_note").assertDoesNotExist()
    }

    @Test
    fun amountSort_resolvesOfflineFxRateIntoInrOrderAndHidesMultiCurrencyNoteWhenAllConverted() {
        val vm = createViewModel(multiCurrency = true)
        renderPassbookScreen(vm)
        openActivityTab()

        openFiltersSheet()
        composeRule.onNodeWithTag("passbook_activity_sort_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_sort_option_AMOUNT_HIGH_TO_LOW").performClick()
        composeRule.waitForIdle()
        closeFiltersSheet()

        // Without FX rate: INR rows (Alpha Cafe ₹1,250, Zeta Mart ₹420) appear above unconverted USD (Cloud Host $25).
        composeRule.onNodeWithTag("passbook_sort_multi_currency_note").assertIsDisplayed()
        assertEquals(
            listOf("Alpha Cafe", "Zeta Mart", "Cloud Host"),
            vm.uiState.value.visibleActivityTransactions
                .map { it.merchantDisplayName },
        )

        // Configure 1 USD = ₹84.00 -> Cloud Host ($25 = ₹2,100) sorts above Alpha Cafe (₹1,250) and note hides.
        vm.setOfflineFxRate(currencyCode = "USD", rateMicroInrPerUnit = 84_000_000L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_sort_multi_currency_note").assertDoesNotExist()
        assertEquals(
            listOf("Cloud Host", "Alpha Cafe", "Zeta Mart"),
            vm.uiState.value.visibleActivityTransactions
                .map { it.merchantDisplayName },
        )
        val cloudTop =
            composeRule
                .onNodeWithText("Cloud Host", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val alphaTop =
            composeRule
                .onNodeWithText("Alpha Cafe", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Expected FX-converted Cloud Host above Alpha Cafe", cloudTop < alphaTop)
    }

    @Test
    fun mandateRegistration_interleavesWithSettledRowsAcrossDateMerchantAndAmountSorts() {
        val vm = createViewModel(multiCurrency = false, includeMandate = true)
        renderPassbookScreen(vm)
        openActivityTab()

        // Default NEWEST_FIRST: Zeta Mart (Nov 18), Beta Power mandate (Nov 15), Alpha Cafe (Nov 12).
        val zetaTop =
            composeRule
                .onNodeWithText("Zeta Mart", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val mandateTop =
            composeRule
                .onNodeWithText("Beta Power", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val alphaTop =
            composeRule
                .onNodeWithText("Alpha Cafe", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Expected Beta Power mandate between Zeta Mart and Alpha Cafe", zetaTop < mandateTop && mandateTop < alphaTop)

        // Amount high to low: Beta Power mandate cap (₹15,000) sorts above Alpha Cafe (₹1,250) and Zeta Mart (₹420).
        openFiltersSheet()
        composeRule.onNodeWithTag("passbook_activity_sort_chip").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_sort_option_AMOUNT_HIGH_TO_LOW").performClick()
        composeRule.waitForIdle()
        closeFiltersSheet()

        assertEquals(
            listOf("Beta Power", "Alpha Cafe", "Zeta Mart"),
            vm.uiState.value.visibleActivityTransactions
                .map { it.merchantDisplayName },
        )
        val mandateTopByAmount =
            composeRule
                .onNodeWithText("Beta Power", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        val alphaTopByAmount =
            composeRule
                .onNodeWithText("Alpha Cafe", substring = true)
                .fetchSemanticsNode()
                .boundsInRoot.top
        assertTrue("Expected Beta Power mandate above Alpha Cafe by cap amount", mandateTopByAmount < alphaTopByAmount)
    }

    @Test
    fun hideBalances_keepsSortChipAndMenuLabelsFreeOfAmounts() {
        val vm = createViewModel(multiCurrency = false)
        vm.toggleHideBalances()
        assertTrue(vm.uiState.value.hideBalances)

        renderPassbookScreen(vm)
        openActivityTab()
        openFiltersSheet()

        val sortChipNode = composeRule.onNodeWithTag("passbook_activity_sort_chip").performScrollTo().fetchSemanticsNode()
        val chipCd = sortChipNode.config[SemanticsProperties.ContentDescription].joinToString(" ")
        assertFalse(chipCd.contains("420"))
        assertFalse(chipCd.contains("1,250"))
        assertFalse(chipCd.contains("₹"))

        composeRule.onNodeWithTag("passbook_activity_sort_chip").performClick()
        composeRule.waitForIdle()

        PassbookActivitySortOrder.entries.forEach { option ->
            val text =
                composeRule
                    .onNodeWithTag("passbook_sort_option_${option.name}")
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.Text]
                    .joinToString(" ") { it.text }
            assertFalse(text.contains("420"))
            assertFalse(text.contains("1,250"))
            assertFalse(text.contains("₹"))
        }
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
                    onClearAllFilters = vm::clearActivityFilters,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun openActivityTab() {
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
    }

    private fun openFiltersSheet() {
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET).assertIsDisplayed()
    }

    private fun closeFiltersSheet() {
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.FILTER_SHEET_APPLY_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
    }

    private fun createViewModel(
        multiCurrency: Boolean,
        includeMandate: Boolean = false,
    ): PassbookViewModel {
        val nov18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
        val messages = buildSampleMessages(multiCurrency = multiCurrency, includeMandate = includeMandate)
        val vm =
            PassbookViewModel(
                repository = repository,
                engine = engine,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            ).also(viewModelTeardown::track)
        runBlocking {
            vm.ingestMessages(messages = messages, referenceTimeMillis = nov18 + 86_400_000L)
        }
        return vm
    }

    private fun buildSampleMessages(
        multiCurrency: Boolean,
        includeMandate: Boolean,
    ): List<PassbookSmsRecord> {
        val nov12 = 1_794_480_000_000L // 2026-11-12T10:40:00Z
        val nov15 = 1_794_739_200_000L // 2026-11-15T10:40:00Z
        val nov18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
        return buildList {
            add(
                PassbookSmsRecord(
                    smsId = "SMS-ALPHA",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.1250.00 on HDFC Bank A/c XX4321 at Alpha Cafe on 12-11-2026 via UPI Ref 777788889991.",
                    timestampEpochMillis = nov12,
                    category = "TRANSACTIONS",
                ),
            )
            if (includeMandate) {
                add(
                    PassbookSmsRecord(
                        smsId = "SMS-MANDATE",
                        senderAddress = "AD-HDFCBK-T",
                        body =
                            "UPI AutoPay mandate registered for Beta Power up to max amount INR 15,000.00 " +
                                "from HDFC Bank A/c XX4321. UMN: BETA9988@okhdfcbank. Amt not debited now.",
                        timestampEpochMillis = nov15,
                        category = "TRANSACTIONS",
                    ),
                )
            }
            add(
                PassbookSmsRecord(
                    smsId = "SMS-ZETA",
                    senderAddress = "AX-HDFCBK-S",
                    body = "Spent Rs.420.00 on HDFC Bank A/c XX4321 at Zeta Mart on 18-11-2026 via UPI Ref 777788889992.",
                    timestampEpochMillis = nov18,
                    category = "TRANSACTIONS",
                ),
            )
            if (multiCurrency) {
                add(
                    PassbookSmsRecord(
                        smsId = "SMS-USD",
                        senderAddress = "AX-HDFCBK-S",
                        body = "Spent USD 25.00 on HDFC Bank A/c XX4321 at Cloud Host on 18-11-2026 Ref 777788889993.",
                        timestampEpochMillis = nov18 - 10_000L,
                        category = "TRANSACTIONS",
                    ),
                )
            }
        }
    }
}
