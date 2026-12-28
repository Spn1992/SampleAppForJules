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

        val sortChip = composeRule.onNodeWithTag("passbook_activity_sort_chip")
        sortChip.assertIsDisplayed()
        sortChip.assertHeightIsAtLeast(48.dp)
        sortChip.assertContentDescriptionContains("Newest first", substring = true)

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

        composeRule.onNodeWithTag("passbook_activity_sort_chip").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_sort_option_AMOUNT_HIGH_TO_LOW").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_sort_multi_currency_note").assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_currency_filter_INR").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_sort_multi_currency_note").assertDoesNotExist()
    }

    @Test
    fun hideBalances_keepsSortChipAndMenuLabelsFreeOfAmounts() {
        val vm = createViewModel(multiCurrency = false)
        vm.toggleHideBalances()
        assertTrue(vm.uiState.value.hideBalances)

        renderPassbookScreen(vm)
        openActivityTab()

        val sortChipNode = composeRule.onNodeWithTag("passbook_activity_sort_chip").fetchSemanticsNode()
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

    private fun createViewModel(multiCurrency: Boolean): PassbookViewModel {
        val nov12 = 1_794_480_000_000L // 2026-11-12T10:40:00Z
        val nov18 = 1_794_998_400_000L // 2026-11-18T10:40:00Z
        val messages =
            buildList {
                add(
                    PassbookSmsRecord(
                        smsId = "SMS-ALPHA",
                        senderAddress = "AX-HDFCBK-S",
                        body = "Spent Rs.1250.00 on HDFC Bank A/c XX4321 at Alpha Cafe on 12-11-2026 via UPI Ref 777788889991.",
                        timestampEpochMillis = nov12,
                        category = "TRANSACTIONS",
                    ),
                )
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
}
