package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookOfflineFxUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val engine = PassbookLedgerEngine()
    private val mar15Millis = Instant.parse("2026-03-15T10:00:00Z").toEpochMilli()

    private fun buildState(
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
    ): PassbookUiState {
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
                    body = "USD 20.00 spent on HDFC Bank Card XX1234 at OPENAI on 15-03-26.",
                    timestampEpochMillis = mar15Millis + 1_000L,
                ),
            )
        val summary = engine.processCorpus(records, referenceTimeEpochMillis = mar15Millis + 10_000L)
        return PassbookUiState(
            messages = records,
            summary = summary,
            referenceTimeMillis = mar15Millis + 10_000L,
            offlineFxRates = offlineFxRates,
            transactionAnnotations = annotations,
        )
    }

    @Test
    fun `unconverted foreign spend strip opens offline FX sheet and saves rate`() {
        var state by mutableStateOf(buildState())
        var savedCode: String? = null
        var savedRateMicro: Long? = null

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
                    onSaveOfflineFxRate = { code, micro ->
                        savedCode = code
                        savedRateMicro = micro
                        state = state.copy(offlineFxRates = state.offlineFxRates + (code to OfflineFxRate(code, micro)))
                    },
                    onRemoveOfflineFxRate = { code ->
                        state = state.copy(offlineFxRates = state.offlineFxRates - code)
                    },
                )
            }
        }

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("foreign_currency_spend_strip"))
        composeRule.onNodeWithTag("foreign_currency_spend_strip").assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.STRIP_MANAGE_BUTTON).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextInput("83.50")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.SAVE_BUTTON).performClick()

        assertEquals("USD", savedCode)
        assertEquals(83_500_000L, savedRateMicro)
        assertEquals(217_000L, state.activePeriodNetSpendPaise)
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.rateRow("USD")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `offline FX rates sheet supports editing and removing a saved rate`() {
        var rates by mutableStateOf(mapOf("USD" to OfflineFxRate("USD", 83_500_000L, mar15Millis)))
        var removedCode: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookOfflineFxRatesSheet(
                    offlineFxRates = rates,
                    detectedForeignCurrencies = listOf("USD", "EUR"),
                    initialCurrencyCode = null,
                    onSaveRate = { code, micro -> rates = rates + (code to OfflineFxRate(code, micro)) },
                    onRemoveRate = { code ->
                        removedCode = code
                        rates = rates - code
                    },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.editRateButton("USD")).performClick()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextInput("85.00")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.SAVE_BUTTON).performClick()
        assertEquals(85_000_000L, rates["USD"]?.rateMicroInrPerUnit)

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.removeRateButton("USD")).performClick()
        assertEquals("USD", removedCode)
        assertTrue(rates.isEmpty())
    }

    @Test
    fun `manage accounts sheet exposes offline exchange rates entry`() {
        var openedFxSheet = false
        val state = buildState()

        composeRule.setContent {
            MySmsTheme {
                PassbookManageAccountsSheet(
                    visibleAccounts = state.summary.accounts,
                    hiddenAccounts = emptyList(),
                    onSetAccountHidden = { _, _ -> },
                    onRestoreAllHiddenAccounts = {},
                    onOpenOfflineFxRates = { openedFxSheet = true },
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(PassbookOfflineFxTestTags.MANAGE_ENTRY_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertTrue(openedFxSheet)
    }

    @Test
    fun `transaction detail foreign INR card sets and clears override`() {
        val state = buildState(offlineFxRates = mapOf("USD" to OfflineFxRate("USD", 83_500_000L)))
        val usdTxn = state.summary.settledActivity.first { it.currencyCode == "USD" }
        val overrideState = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false)
        var cleared = false

        composeRule.setContent {
            MySmsTheme {
                TransactionDetailForeignInrCard(
                    transaction = usdTxn,
                    offlineFxRates = state.offlineFxRates,
                    billedInrOverrideState = overrideState,
                    parsedBilledInrOverridePaise = 171_500L,
                    billedInrOverrideError = null,
                    isEffectivelyMasked = false,
                    onClearOverride = { cleared = true },
                    onOpenOfflineFxRates = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.DETAIL_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.DETAIL_OVERRIDE_INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.DETAIL_OVERRIDE_CLEAR).performClick()
        assertTrue(cleared)
        assertNull(overrideState.resolveRequiredPaise())
    }

    @Test
    fun `saving rate with initialCurrencyCode leaves both inputs empty after offlineFxRates updates`() {
        var rates by mutableStateOf(mapOf("USD" to OfflineFxRate("USD", 83_500_000L, mar15Millis)))

        composeRule.setContent {
            MySmsTheme {
                PassbookOfflineFxRatesSheet(
                    offlineFxRates = rates,
                    detectedForeignCurrencies = listOf("USD", "EUR"),
                    initialCurrencyCode = "USD",
                    onSaveRate = { code, micro -> rates = rates + (code to OfflineFxRate(code, micro, mar15Millis)) },
                    onRemoveRate = { code -> rates = rates - code },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("USD")),
        )
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("83.50")),
        )

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextInput("84.25")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(84_250_000L, rates["USD"]?.rateMicroInrPerUnit)
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")),
        )
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")),
        )
    }

    @Test
    fun `removing another saved rate mid-edit preserves currencyInput and rateInput`() {
        var rates by mutableStateOf(mapOf("USD" to OfflineFxRate("USD", 83_500_000L, mar15Millis)))

        composeRule.setContent {
            MySmsTheme {
                PassbookOfflineFxRatesSheet(
                    offlineFxRates = rates,
                    detectedForeignCurrencies = listOf("USD", "EUR"),
                    initialCurrencyCode = "USD",
                    onSaveRate = { code, micro -> rates = rates + (code to OfflineFxRate(code, micro, mar15Millis)) },
                    onRemoveRate = { code -> rates = rates - code },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).performTextInput("EUR")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextInput("91.25")

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.removeRateButton("USD")).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(rates.isEmpty())
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("EUR")),
        )
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("91.25")),
        )
    }

    @Test
    fun `zero-decimal currency preview displays 1 unit instead of 100 units`() {
        composeRule.setContent {
            MySmsTheme {
                PassbookOfflineFxRatesSheet(
                    offlineFxRates = emptyMap(),
                    detectedForeignCurrencies = listOf("JPY", "USD"),
                    initialCurrencyCode = null,
                    onSaveRate = { _, _ -> },
                    onRemoveRate = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).performTextInput("JPY")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextInput("0.56")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.PREVIEW_TEXT).assertTextEquals("Preview: ¥1 = ₹0.56")

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.CURRENCY_INPUT).performTextInput("USD")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextClearance()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.RATE_INPUT).performTextInput("83.50")
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.PREVIEW_TEXT).assertTextEquals("Preview: $1.00 = ₹83.50")
    }

    @Test
    fun `invalid billed INR override lists error in unsaved dialog and Keep editing scrolls to foreign INR card`() {
        val baseState = buildState()
        val usdTxn = baseState.summary.settledActivity.first { it.currencyCode == "USD" }
        var selectedId by mutableStateOf<String?>(usdTxn.id)

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = baseState.copy(selectedTransactionId = selectedId),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = { selectedId = it },
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.DETAIL_OVERRIDE_INPUT).performScrollTo().performTextInput("0")
        composeRule.onNodeWithTag("detail_note_input").performScrollTo()
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_validation_issues").assertIsDisplayed()
        composeRule.onNodeWithText("Billed INR override:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("detail_unsaved_keep_editing_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookOfflineFxTestTags.DETAIL_CARD).assertIsDisplayed()
        assertEquals(usdTxn.id, selectedId)
    }
}
