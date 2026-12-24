package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN48MultiCurrencyPassbookTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val engine = PassbookLedgerEngine()
    private val mar15Millis = Instant.parse("2026-03-15T10:00:00Z").toEpochMilli()

    private fun buildMixedCurrencyState(hideBalances: Boolean = false): PassbookUiState {
        val records =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-inr-swiggy",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Rs 500.00 spent on HDFC Bank Card XX1234 at SWIGGY on 15-03-26.",
                    timestampEpochMillis = mar15Millis,
                ),
                PassbookSmsRecord(
                    smsId = "sms-usd-openai",
                    senderAddress = "AD-HDFCBK-T",
                    body = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-03-26. Avl Limit: INR 1,45,000.00",
                    timestampEpochMillis = mar15Millis + 1_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-eur-spotify",
                    senderAddress = "AD-HDFCBK-T",
                    body = "EUR 15.50 spent on HDFC Bank Card XX1234 at SPOTIFY EUROPE on 15-03-26.",
                    timestampEpochMillis = mar15Millis + 2_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-jpy-rail",
                    senderAddress = "AD-HDFCBK-T",
                    body = "JPY 1500 spent on HDFC Bank Card XX1234 at TOKYO RAIL on 15-03-26.",
                    timestampEpochMillis = mar15Millis + 3_000L,
                ),
            )
        val summary =
            engine.processCorpus(
                messages = records,
                referenceTimeEpochMillis = mar15Millis + 10_000L,
            )
        return PassbookUiState(
            messages = records,
            summary = summary,
            hideBalances = hideBalances,
            referenceTimeMillis = mar15Millis + 10_000L,
            budgetConfigs =
                listOf(
                    PassbookBudgetConfig(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                    ),
                ),
        )
    }

    @Test
    fun `INR analytics, budgets, and period totals exclude foreign currencies while tracking foreign spend separately`() {
        val state = buildMixedCurrencyState()

        // INR net spend is strictly Rs 500.00 (50_000 paise)
        assertEquals(50_000L, state.activePeriodNetSpendPaise)
        assertEquals(1, state.derivedCache.periodTotals(state).settledExpenseCount)

        // Foreign currencies are tracked per-currency in sorted order
        assertEquals(
            linkedMapOf("EUR" to 1_550L, "JPY" to 1_500L, "USD" to 2_000L),
            state.activePeriodForeignCurrencySpendByCode,
        )

        // Available currency codes put INR first, then foreign currencies alphabetically
        assertEquals(listOf("INR", "EUR", "JPY", "USD"), state.availableCurrencyCodes)

        // Category breakdown, top merchants, budgets, and cashflow strictly sum INR only
        assertEquals(50_000L, state.categorySpendBreakdown.sumOf { it.amountPaise })
        assertEquals(1, state.topMerchantSpends.size)
        assertEquals(50_000L, state.topMerchantSpends.first().amountPaise)
        assertEquals(50_000L, state.budgetSummary.overallProgress?.spentPaise)
        assertEquals(50_000L, state.cashflowTrendSummary.totalSpendPaise)

        // Currency filter narrows settled activity cleanly
        val usdOnly = state.copy(selectedCurrencyCode = "USD")
        assertTrue(usdOnly.hasActiveActivityFilters)
        assertEquals(1, usdOnly.filteredSettledActivity.size)
        assertEquals("USD", usdOnly.filteredSettledActivity.first().currencyCode)
        assertEquals(2_000L, usdOnly.filteredSettledActivity.first().amountPaise)
    }

    @Test
    fun `PassbookScreen hides foreign currency strip and chips for INR-only ledger`() {
        val inrOnlyRecord =
            PassbookSmsRecord(
                smsId = "sms-inr-only",
                senderAddress = "AD-HDFCBK-T",
                body = "Rs 500.00 spent on HDFC Bank Card XX1234 at SWIGGY on 15-03-26.",
                timestampEpochMillis = mar15Millis,
            )
        val summary =
            engine.processCorpus(
                messages = listOf(inrOnlyRecord),
                referenceTimeEpochMillis = mar15Millis + 10_000L,
            )
        val state = PassbookUiState(messages = listOf(inrOnlyRecord), summary = summary, referenceTimeMillis = mar15Millis)

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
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

        composeRule.onNodeWithTag("foreign_currency_spend_strip").assertDoesNotExist()
        composeRule.onNodeWithTag("passbook_currency_filter_${FinancialTransaction.DEFAULT_CURRENCY_CODE}").assertDoesNotExist()
    }

    @Test
    fun `PassbookScreen shows foreign spend summary strip, filters by currency tap, and respects hideBalances masking`() {
        var state by mutableStateOf(buildMixedCurrencyState(hideBalances = false))

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onToggleCurrencyFilter = { code ->
                        val next = if (state.selectedCurrencyCode.equals(code, ignoreCase = true)) null else code
                        state = state.copy(selectedCurrencyCode = next)
                    },
                    onClearAllFilters = {
                        state = state.copy(selectedCurrencyCode = null)
                    },
                )
            }
        }

        // Foreign currency spend strip is visible with formatted pills
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("foreign_currency_spend_strip"))
        composeRule.onNodeWithTag("foreign_currency_spend_strip").assertIsDisplayed()
        composeRule.onNodeWithText("USD · $20.00").assertIsDisplayed()
        composeRule.onNodeWithText("EUR · €15.50").assertIsDisplayed()
        composeRule.onNodeWithText("JPY · ¥1,500").assertIsDisplayed()

        // Tap USD pill -> filters settled activity to USD-only and displays active currency filter chip
        composeRule.onNodeWithTag("foreign_currency_spend_pill_USD").performClick()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(PassbookActiveFiltersTestTags.CURRENCY_CHIP))
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CURRENCY_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("txn_row_sms-usd-openai"))
        composeRule.onNodeWithTag("txn_row_sms-usd-openai").assertIsDisplayed()
        composeRule.onNodeWithTag("txn_row_sms-inr-swiggy").assertDoesNotExist()

        // Clear filters restores INR row
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON))
        composeRule.onNodeWithTag(PassbookActiveFiltersTestTags.CLEAR_ALL_BUTTON).performClick()
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("txn_row_sms-inr-swiggy"))
        composeRule.onNodeWithTag("txn_row_sms-inr-swiggy").assertIsDisplayed()
    }

    @Test
    fun `PassbookScreen masks foreign currency totals when hideBalances is enabled`() {
        val state = buildMixedCurrencyState(hideBalances = true)

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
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

        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag("foreign_currency_spend_strip"))
        composeRule.onNodeWithTag("foreign_currency_spend_strip").assertIsDisplayed()
        composeRule.onNodeWithText("USD · $•••••").assertIsDisplayed()
        composeRule.onNodeWithText("USD · $20.00").assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun `TransactionDetailOverlay formats Your share label, placeholder, and validation errors by foreign currency`() {
        val records =
            listOf(
                PassbookSmsRecord(
                    smsId = "sms-usd-openai",
                    senderAddress = "AD-HDFCBK-T",
                    body = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-03-26.",
                    timestampEpochMillis = mar15Millis + 1_000L,
                ),
                PassbookSmsRecord(
                    smsId = "sms-aed-dubai",
                    senderAddress = "AD-HDFCBK-T",
                    body = "AED 100.00 spent on HDFC Bank Card XX1234 at DUBAI MALL on 15-03-26.",
                    timestampEpochMillis = mar15Millis + 2_000L,
                ),
            )
        val summary =
            engine.processCorpus(
                messages = records,
                referenceTimeEpochMillis = mar15Millis + 10_000L,
            )
        val usdTxn = summary.settledActivity.first { it.currencyCode == "USD" }
        val aedTxn = summary.settledActivity.first { it.currencyCode == "AED" }
        var selectedTxnId by mutableStateOf<String?>(usdTxn.id)
        val baseState =
            PassbookUiState(
                messages = records,
                summary = summary,
                hideBalances = false,
                referenceTimeMillis = mar15Millis + 10_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = baseState.copy(selectedTransactionId = selectedTxnId),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedTxnId = it },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        // USD: symbol label, currency placeholder, and currency-formatted invalid & exceeds errors
        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        val shareInput = composeRule.onNodeWithTag("detail_personal_share_input")
        shareInput.performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Your share ($)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Full amount ($20.00)", useUnmergedTree = true).assertIsDisplayed()

        shareInput.performTextInput("0")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Enter a valid amount greater than $0.00.", substring = true)

        shareInput.performScrollTo().performTextClearance()
        shareInput.performTextInput("50")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Your share cannot exceed $20.00.", substring = true)

        // Switch to AED: code-based currency trims trailing space in label ("Your share (AED)")
        composeRule.runOnIdle { selectedTxnId = aedTxn.id }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        shareInput.performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Your share (AED)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Full amount (AED 100.00)", useUnmergedTree = true).assertIsDisplayed()

        shareInput.performTextInput("0")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Enter a valid amount greater than AED 0.00.", substring = true)

        shareInput.performScrollTo().performTextClearance()
        shareInput.performTextInput("500")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Your share cannot exceed AED 100.00.", substring = true)
    }

    @Test
    fun `TransactionDetailOverlay masks foreign currency Your share placeholder and exceeds error when hideBalances is true`() {
        val state = buildMixedCurrencyState(hideBalances = true)
        val usdTxn = state.summary.settledActivity.first { it.currencyCode == "USD" }

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state.copy(selectedTransactionId = usdTxn.id),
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

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        val shareInput = composeRule.onNodeWithTag("detail_personal_share_input")
        shareInput.performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Your share ($)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Full amount ($•••••)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Full amount ($20.00)", useUnmergedTree = true).assertDoesNotExist()

        shareInput.performTextInput("50")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_personal_share_error", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Your share cannot exceed $•••••.", substring = true)
    }
}
