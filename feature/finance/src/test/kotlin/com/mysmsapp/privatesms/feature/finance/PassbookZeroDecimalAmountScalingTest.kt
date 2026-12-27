package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class PassbookZeroDecimalAmountScalingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `PassbookBudgetCalculator formats and parses zero-decimal currencies with 1x whole-unit scaling`() {
        val zeroDecimalCodes = listOf("JPY", "KRW", "VND", "CLP", "ISK", "HUF", "TWD", "jpy")
        zeroDecimalCodes.forEach { code ->
            assertEquals("5000", PassbookBudgetCalculator.formatPaiseForInput(5_000L, code))
            assertEquals("", PassbookBudgetCalculator.formatPaiseForInput(0L, code))
            assertEquals("0", PassbookBudgetCalculator.formatNonNegativePaiseForInput(0L, code))
            assertEquals("5000", PassbookBudgetCalculator.formatNonNegativePaiseForInput(5_000L, code))
            assertEquals(1_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("1000", code))
            assertEquals(0L, PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise("0", code))
            assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("1000.5", code))
            assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("1000.0", code))
            assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("1000.", code))
            assertNull(PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise("0.5", code))
        }
    }

    @Test
    fun `PassbookBudgetCalculator strips active currency symbol or code prefix, commas, and spaces`() {
        assertEquals(5_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("¥5,000", "JPY"))
        assertEquals(5_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("JPY 5,000", "JPY"))
        assertEquals(5_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("jpy 5 000", "JPY"))
        assertEquals(12_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("KRW 12,000", "KRW"))
        assertEquals(0L, PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise("¥0", "JPY"))

        assertEquals(1_500_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("₹15,000.50", "INR"))
        assertEquals(1_500_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("INR 15,000.50", "INR"))
        assertEquals(2_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("$20.50", "USD"))
        assertEquals(2_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("USD 20.50", "USD"))
        assertEquals(9_999L, PassbookBudgetCalculator.parseRupeeInputToPaise("€99.99", "EUR"))
        assertEquals(4_210L, PassbookBudgetCalculator.parseRupeeInputToPaise("£42.10", "GBP"))
        assertEquals(125_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("AED 1,250.50", "AED"))

        // Mismatched currency prefix should not be stripped
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("$5000", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("¥5000", "USD"))
    }

    @Test
    fun `PassbookBudgetCalculator preserves 2-decimal formatting and rejects overflow or invalid inputs`() {
        assertEquals("50", PassbookBudgetCalculator.formatPaiseForInput(5_000L, "INR"))
        assertEquals("100.50", PassbookBudgetCalculator.formatPaiseForInput(10_050L, "USD"))
        assertEquals(10_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("100.50", "USD"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("100.505", "USD"))

        // Boundary and Long overflow rejection for zero-decimal inputs
        assertEquals(99_999_999_999_00L, PassbookBudgetCalculator.parseRupeeInputToPaise("9999999999900", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("9999999999901", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("9223372036854775808", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("999999999999999999999999", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("-1000", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("-¥1000", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("1e3", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("0", "JPY"))
    }

    @Test
    fun `PassbookPrivacyAmountState handles zero-decimal formatting, parsing, masking, and currency switching`() {
        val visibleJpy =
            PassbookPrivacyAmountState(
                savedPaise = 5_000L,
                hideBalances = false,
                currencyCode = "JPY",
            )
        assertTrue(visibleJpy.isZeroDecimalCurrency)
        assertEquals("5000", visibleJpy.text)
        assertFalse(visibleJpy.isDirty)
        assertEquals(5_000L, visibleJpy.resolveRequiredPaise())

        visibleJpy.onValueChange("1000")
        assertTrue(visibleJpy.isDirty)
        assertEquals(1_000L, visibleJpy.resolveRequiredPaise())
        assertEquals(PassbookOptionalAmountResolution.Valid(1_000L), visibleJpy.resolveOptionalPaise())

        visibleJpy.onValueChange("1000.5")
        assertNull(visibleJpy.resolveRequiredPaise())
        assertEquals(PassbookOptionalAmountResolution.Invalid, visibleJpy.resolveOptionalPaise())

        // Privacy masking & reveal toggle
        val maskedJpy =
            PassbookPrivacyAmountState(
                savedPaise = 5_000L,
                hideBalances = true,
                currencyCode = "JPY",
            )
        assertTrue(maskedJpy.isMasked)
        assertEquals("", maskedJpy.text)
        assertEquals(5_000L, maskedJpy.resolveRequiredPaise())
        maskedJpy.toggleReveal()
        assertFalse(maskedJpy.isMasked)
        assertEquals("5000", maskedJpy.text)
        assertFalse(maskedJpy.isDirty)

        // Switching currencyCode in rememberPassbookPrivacyAmountState refreshes formatted state
        var activeCurrency by mutableStateOf("INR")
        lateinit var rememberedState: PassbookPrivacyAmountState
        composeRule.setContent {
            rememberedState =
                rememberPassbookPrivacyAmountState(
                    savedPaise = 5_000L,
                    hideBalances = false,
                    currencyCode = activeCurrency,
                )
        }
        composeRule.waitForIdle()
        assertEquals("50", rememberedState.text)
        assertFalse(rememberedState.isZeroDecimalCurrency)

        composeRule.runOnIdle { activeCurrency = "JPY" }
        composeRule.waitForIdle()
        assertEquals("5000", rememberedState.text)
        assertTrue(rememberedState.isZeroDecimalCurrency)
    }

    @Test
    fun `PassbookIouEditorDialog prefills and saves JPY amounts at 1x scale and rejects fractional decimals`() {
        val jpyEntry =
            PassbookIouEntry(
                iouId = "iou-jpy-1",
                counterpartyName = "Kenji",
                normalizedCounterpartyKey = "kenji",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 5_000L,
                currencyCode = "JPY",
                updatedAtEpochMillis = 1_796_000_000_000L,
            )
        var savedAmount: Long? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookIouEditorDialog(
                    existingEntry = jpyEntry,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, amountPaise, _, _ -> savedAmount = amountPaise },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT)
            .assertTextContains("5000")

        // Fractional decimal fails validation
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT)
            .performTextReplacement("6000.5")
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertNull(savedAmount)
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_ERROR, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Whole unit succeeds at 1x scale
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_AMOUNT_INPUT)
            .performScrollTo()
            .performTextReplacement("6000")
        composeRule
            .onNodeWithTag(PassbookIouTestTags.EDITOR_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(6_000L, savedAmount)
    }

    @Test
    fun `PassbookIouSettlementSheet prefills 5000 for JPY IOU and records 1000 settlement without balance error`() {
        val jpyEntry =
            PassbookIouEntry(
                iouId = "iou-jpy-settle",
                counterpartyName = "Kenji",
                normalizedCounterpartyKey = "kenji",
                direction = PassbookIouDirection.LENT,
                principalAmountPaise = 5_000L,
                currencyCode = "JPY",
                updatedAtEpochMillis = 1_796_000_000_000L,
            )
        val summary =
            PassbookIouEntrySummary(
                entry = jpyEntry,
                principalPaise = 5_000L,
                settledPaise = 0L,
                remainingPaise = 5_000L,
                effectiveStatus = PassbookIouStatus.OPEN,
                settlements = emptyList(),
            )
        var recordedSettlementAmount: Long? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookIouSettlementSheet(
                    entrySummary = summary,
                    candidateTransactions = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onRecordSettlement = { _, amountPaise, _, _ -> recordedSettlementAmount = amountPaise },
                    onDeleteSettlement = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT)
            .assertTextContains("5000")

        // Fractional input rejected
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT)
            .performTextReplacement("1000.5")
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertNull(recordedSettlementAmount)
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_ERROR, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Fill remaining restores "5000"
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_FILL_REMAINING_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT)
            .assertTextContains("5000")

        // Partial settlement of ¥1,000 succeeds against ¥5,000 remaining
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_AMOUNT_INPUT)
            .performScrollTo()
            .performTextReplacement("1000")
        composeRule
            .onNodeWithTag(PassbookIouTestTags.SETTLEMENT_SUBMIT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1_000L, recordedSettlementAmount)
    }

    @Test
    fun `PassbookSavingsGoalEditorDialog and ContributionSheet preserve 1x scale for JPY goals and withdrawals`() {
        val jpyGoal =
            PassbookSavingsGoal(
                goalId = "goal-jpy-1",
                name = "Tokyo Trip",
                targetAmountPaise = 50_000L,
                currencyCode = "JPY",
                createdAtEpochMillis = 1_796_000_000_000L,
                updatedAtEpochMillis = 1_796_000_000_000L,
            )
        val progress =
            PassbookSavingsGoalProgress(
                goal = jpyGoal,
                contributions = emptyList(),
                savedPaise = 5_000L,
                targetPaise = 50_000L,
                remainingPaise = 45_000L,
                progressRatio = 0.1f,
                progressPercent = 10,
                remainingMonths = null,
                requiredMonthlyPacePaise = null,
                status = PassbookSavingsGoalStatus.ON_TRACK,
            )
        var showContribution by mutableStateOf(false)
        var savedGoalTarget: Long? = null
        var loggedContributionAmount: Long? = null

        composeRule.setContent {
            MySmsTheme {
                if (!showContribution) {
                    PassbookSavingsGoalEditorDialog(
                        existingGoal = jpyGoal,
                        hideBalances = false,
                        referenceTimeMillis = 1_796_000_000_000L,
                        onDismiss = {},
                        onSave = { _, targetPaise, _, _ -> savedGoalTarget = targetPaise },
                    )
                } else {
                    PassbookSavingsGoalContributionSheet(
                        progress = progress,
                        hideBalances = false,
                        onDismiss = {},
                        onLogContribution = { _, amountPaise, _ -> loggedContributionAmount = amountPaise },
                        onDeleteContribution = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Editor pre-fills "50000" and saves edits at 1x scale
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT)
            .assertTextContains("50000")
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT)
            .performTextReplacement("75000")
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(75_000L, savedGoalTarget)

        // Contribution sheet allows withdrawing ¥1,000 from ¥5,000 balance
        composeRule.runOnIdle { showContribution = true }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_WITHDRAW)
            .performClick()
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT)
            .performTextReplacement("1000")
        composeRule
            .onNodeWithTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_SUBMIT_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(-1_000L, loggedContributionAmount)
    }

    @Test
    fun `PassbookTransactionDetailSheet scales JPY inputs at 1x and pins billed INR override to 2 decimals`() {
        val jpyTx =
            FinancialTransaction(
                id = "tx-jpy-1",
                sourceSmsId = "sms-jpy-1",
                merchantRaw = "SHIBUYA CAFE",
                merchantDisplayName = "Shibuya Cafe",
                merchantNormalized = "shibuyacafe",
                amountPaise = 6_000L,
                parsedAmountPaise = 5_000L,
                currencyCode = "JPY",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "acct-hdfc-1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                paymentRail = PaymentRail.CARD,
                occurredAtEpochMillis = 1_796_000_000_000L,
            )
        val emptyState = PassbookUiState.empty(referenceTimeMillis = 1_796_000_000_000L)
        val uiState =
            emptyState.copy(
                summary =
                    emptyState.summary.copy(
                        settledActivity = listOf(jpyTx),
                        allTransactions = listOf(jpyTx),
                    ),
                selectedTransactionId = jpyTx.id,
            )
        var savedAmountOverride: Long? = -1L
        var savedBilledInrOverride: Long? = null
        var savedPersonalShare: Long? = null
        var savedSplits: List<TransactionCategorySplit> = emptyList()

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onApplyOverrideWithAmount = { _, _, _, amountOverridePaise ->
                        savedAmountOverride = amountOverridePaise
                    },
                    onSaveTransactionBilledInrOverride = { _, billedInrPaise ->
                        savedBilledInrOverride = billedInrPaise
                    },
                    onSaveTransactionCategorySplitsAnnotation = { _, _, _, _, personalSharePaise, splits ->
                        savedPersonalShare = personalSharePaise
                        savedSplits = splits
                    },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        // More Details auto-expands when transaction has an amount override.
        // Amount override pre-fills "6000" (not "60")
        composeRule
            .onNodeWithTag("detail_amount_override_input")
            .performScrollTo()
            .assertTextContains("6000")

        // Revert to parsed restores "5000" (not "50")
        composeRule
            .onNodeWithTag("detail_amount_revert_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_amount_override_input")
            .performScrollTo()
            .assertTextContains("5000")

        // Billed INR override stays pinned to 2-decimal INR ("100.50" -> 10050L)
        composeRule
            .onNodeWithTag(PassbookOfflineFxTestTags.DETAIL_OVERRIDE_INPUT)
            .performScrollTo()
            .performTextReplacement("100.50")

        // Personal share uses JPY 1x scale ("2500" -> 2500L)
        composeRule
            .onNodeWithTag("detail_personal_share_input")
            .performScrollTo()
            .performTextReplacement("2500")

        // Start category split against 2500L effective share -> splits into 1250 and 1250
        composeRule
            .onNodeWithTag("detail_split_categories_toggle_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("detail_split_leg_amount_0")
            .performScrollTo()
            .assertTextContains("1250")
        composeRule
            .onNodeWithTag("detail_split_leg_amount_1")
            .performScrollTo()
            .assertTextContains("1250")

        // Save and verify resolved minor units
        composeRule
            .onNodeWithTag("save_override_button")
            .performClick()
        composeRule.waitForIdle()

        assertNull("Reverting to parsed should clear amount override", savedAmountOverride)
        assertEquals(10_050L, savedBilledInrOverride)
        assertEquals(2_500L, savedPersonalShare)
        assertEquals(listOf(1_250L, 1_250L), savedSplits.map { it.amountPaise })
    }
}
