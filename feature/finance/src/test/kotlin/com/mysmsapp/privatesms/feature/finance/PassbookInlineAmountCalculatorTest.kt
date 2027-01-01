package com.mysmsapp.privatesms.feature.finance

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
class PassbookInlineAmountCalculatorTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `PassbookBudgetCalculator evaluates arithmetic expressions with standard precedence and left-to-right associativity`() {
        assertEquals(20_500L, PassbookBudgetCalculator.parseRupeeInputToPaise("140+65", "INR"))
        assertEquals(20_500L, PassbookBudgetCalculator.parseRupeeInputToPaise("₹140 + 65", "INR"))
        assertEquals(2_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("10+5*2", "INR"))
        assertEquals(2_000L, PassbookBudgetCalculator.parseRupeeInputToPaise("10+5×2", "INR"))
        assertEquals(4_500L, PassbookBudgetCalculator.parseRupeeInputToPaise("100 - 20 * 3 + 10 / 2", "INR"))
        assertEquals(500L, PassbookBudgetCalculator.parseRupeeInputToPaise("10 - 3 - 2", "INR"))
        assertEquals(200L, PassbookBudgetCalculator.parseRupeeInputToPaise("24 / 6 / 2", "INR"))
        assertEquals(200L, PassbookBudgetCalculator.parseRupeeInputToPaise("24 ÷ 6 ÷ 2", "INR"))
        assertEquals(42_500L, PassbookBudgetCalculator.parseRupeeInputToPaise("850/2", "INR"))
        assertEquals(350_050L, PassbookBudgetCalculator.parseRupeeInputToPaise("1,000 + 2,500.50", "INR"))
        assertEquals(2_100L, PassbookBudgetCalculator.parseRupeeInputToPaise("$10.50 * 2", "USD"))
        assertTrue(PassbookBudgetCalculator.hasArithmeticExpression("140+65", "INR"))
        assertFalse(PassbookBudgetCalculator.hasArithmeticExpression("140.50", "INR"))
    }

    @Test
    fun `PassbookBudgetCalculator rounds evaluated expressions with HALF_UP for 2-decimal and zero-decimal currencies`() {
        // 2-decimal currencies round HALF_UP
        assertEquals(3_333L, PassbookBudgetCalculator.parseRupeeInputToPaise("100/3", "INR"))
        assertEquals(6_667L, PassbookBudgetCalculator.parseRupeeInputToPaise("200/3", "USD"))
        assertEquals(101L, PassbookBudgetCalculator.parseRupeeInputToPaise("2.01/2", "INR"))

        // Zero-decimal currencies round HALF_UP on arithmetic results
        assertEquals(333L, PassbookBudgetCalculator.parseRupeeInputToPaise("1000/3", "JPY"))
        assertEquals(667L, PassbookBudgetCalculator.parseRupeeInputToPaise("2000/3", "JPY"))
        assertEquals(1_500L, PassbookBudgetCalculator.parseRupeeInputToPaise("¥1,000 * 1.5", "JPY"))
        assertEquals(2_500L, PassbookBudgetCalculator.parseRupeeInputToPaise("KRW 1,000 + 1,500", "KRW"))

        // Single-number strict scale validation remains untouched
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("1000.5", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("100.505", "USD"))
    }

    @Test
    fun `PassbookBudgetCalculator rejects division by zero, invalid operators, negative totals, zero, scientific notation, and overflow`() {
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10/0", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10÷0.00", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10+", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10-", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10++5", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10×÷2", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("+10+5", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("-10+20", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10-20", "INR"))
        assertNull(PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise("1-1.001", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("50-50", "INR"))
        assertEquals(0L, PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise("50-50", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("1e3+5", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("99999999999+1", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("9999999999900+1", "JPY"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10..5+1", "INR"))
        assertNull(PassbookBudgetCalculator.parseRupeeInputToPaise("10.+5", "INR"))
    }

    @Test
    fun `PassbookPrivacyAmountState manages expression helpers, operator replacement, and auto-evaluation on submit`() {
        val state = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "INR")
        assertFalse(state.appendOperator('+'))
        assertFalse(state.hasArithmeticExpression)
        assertNull(state.evaluatedExpressionPaise)

        state.onValueChange("140")
        assertTrue(state.appendOperator('+'))
        assertEquals("140+", state.text)
        assertTrue(state.hasArithmeticExpression)
        assertNull(state.evaluatedExpressionPaise)

        // Tapping another operator replaces trailing operator cleanly
        assertTrue(state.appendOperator('×'))
        assertEquals("140×", state.text)
        assertFalse(state.appendOperator('×'))

        state.onValueChange("140+65")
        assertEquals(20_500L, state.evaluatedExpressionPaise)
        // Auto-evaluates without tapping =
        assertEquals(20_500L, state.resolveRequiredPaise())
        assertEquals(PassbookOptionalAmountResolution.Valid(20_500L), state.resolveOptionalPaise())

        // In-place evaluation formats total cleanly
        assertTrue(state.evaluateExpressionInPlace())
        assertEquals("205", state.text)
        assertFalse(state.hasArithmeticExpression)
        assertNull(state.evaluatedExpressionPaise)
    }

    @Test
    fun `PassbookPrivacyAmountState preserves privacy masking when tapping operators or evaluate on masked fields`() {
        val maskedSaved =
            PassbookPrivacyAmountState(
                savedPaise = 50_000L,
                hideBalances = true,
                currencyCode = "INR",
            )
        assertTrue(maskedSaved.isShowingPrivacyHint)
        assertFalse(maskedSaved.appendOperator('+'))
        assertFalse(maskedSaved.evaluateExpressionInPlace())
        assertTrue(maskedSaved.isMasked)
        assertTrue(maskedSaved.isShowingPrivacyHint)
        assertEquals("", maskedSaved.text)
        assertEquals(50_000L, maskedSaved.resolveRequiredPaise())

        val maskedPending =
            PassbookPrivacyAmountState(
                savedPaise = 50_000L,
                hideBalances = true,
                currencyCode = "INR",
            )
        maskedPending.applySuggestedPaise(75_000L)
        assertTrue(maskedPending.isShowingPrivacyHint)
        assertFalse(maskedPending.appendOperator('-'))
        assertFalse(maskedPending.evaluateExpressionInPlace())
        assertEquals("", maskedPending.text)
        assertEquals(75_000L, maskedPending.resolveRequiredPaise())
    }

    @Test
    fun `PassbookPrivacyAmountField shows operator bar on focus, previews live total, and evaluates in place`() {
        val state = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "INR")
        composeRule.setContent {
            MySmsTheme {
                PassbookPrivacyAmountField(
                    state = state,
                    label = "Amount",
                    placeholder = "0",
                    privacyHint = "Hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    inputTestTag = "test_amount_input",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertDoesNotExist()

        composeRule.onNodeWithTag("test_amount_input").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_EVALUATE).assertIsNotEnabled()

        composeRule.onNodeWithTag("test_amount_input").performTextReplacement("140")
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_ADD).performClick()
        composeRule.onNodeWithTag("test_amount_input").performTextReplacement("140+65")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("= ₹205")
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_EVALUATE).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals("205", state.text)
        composeRule.onNodeWithTag("test_amount_input").assertTextContains("205")
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `PassbookPrivacyAmountField gives error message precedence over live preview and keeps bar visible for active expressions`() {
        val state = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "JPY")
        state.onValueChange("1000+500")
        var errorMessage by mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                PassbookPrivacyAmountField(
                    state = state,
                    label = "Amount",
                    placeholder = "0",
                    privacyHint = "Hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    errorMessage = errorMessage,
                    inputTestTag = "jpy_amount_input",
                    errorTestTag = "jpy_amount_error",
                )
            }
        }
        composeRule.waitForIdle()

        // Active expression keeps operator bar visible and shows formatted JPY preview
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("= ¥1,500")

        // When error is active, error message replaces preview
        composeRule.runOnIdle { errorMessage = "Enter a valid amount." }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("jpy_amount_error", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `PassbookPrivacyAmountField preserves privacy masking in UI when tapping operators on hidden saved amount`() {
        val state = PassbookPrivacyAmountState(savedPaise = 42_500L, hideBalances = true, currencyCode = "INR")
        composeRule.setContent {
            MySmsTheme {
                PassbookPrivacyAmountField(
                    state = state,
                    label = "Amount",
                    placeholder = "Hidden",
                    privacyHint = "Saved amount hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    inputTestTag = "masked_amount_input",
                    hintTestTag = "masked_amount_hint",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("masked_amount_input").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_ADD).performClick()
        composeRule.waitForIdle()

        assertTrue(state.isMasked)
        assertTrue(state.isShowingPrivacyHint)
        assertEquals("", state.text)
        assertEquals(42_500L, state.resolveRequiredPaise())
        composeRule.onNodeWithTag("masked_amount_hint").assertIsDisplayed()
    }

    @Test
    fun `PassbookPrivacyAmountField operator buttons provide localized content descriptions and 48dp touch targets`() {
        val state = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "INR")
        state.onValueChange("10+5")
        composeRule.setContent {
            MySmsTheme {
                PassbookPrivacyAmountField(
                    state = state,
                    label = "Amount",
                    placeholder = "0",
                    privacyHint = "Hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    inputTestTag = "a11y_amount_input",
                )
            }
        }
        composeRule.waitForIdle()

        val expectedButtons =
            listOf(
                PassbookAmountCalculatorTestTags.OPERATOR_ADD to "Add",
                PassbookAmountCalculatorTestTags.OPERATOR_SUBTRACT to "Subtract",
                PassbookAmountCalculatorTestTags.OPERATOR_MULTIPLY to "Multiply",
                PassbookAmountCalculatorTestTags.OPERATOR_DIVIDE to "Divide",
                PassbookAmountCalculatorTestTags.OPERATOR_EVALUATE to "Calculate amount",
            )
        expectedButtons.forEach { (tag, cd) ->
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertContentDescriptionEquals(cd)
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        composeRule
            .onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true)
            .assertContentDescriptionEquals("Calculated total ₹15")
    }

    @Test
    fun `PassbookManualEntryAmountAndMerchantFields auto-evaluates expression on submit without tapping equals`() {
        val amountState = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "INR")
        var merchant by mutableStateOf("Coffee Shop")
        var submittedPaise: Long? = null

        composeRule.setContent {
            MySmsTheme {
                Column {
                    PassbookManualEntryAmountAndMerchantFields(
                        amountState = amountState,
                        showAmountError = false,
                        onAmountUserValueChange = {},
                        amountInputTestTag = "manual_amount_input",
                        amountErrorTestTag = "manual_amount_error",
                        amountRevealButtonTestTag = "manual_amount_reveal",
                        amountHintTestTag = "manual_amount_hint",
                        merchantText = merchant,
                        onMerchantChange = { merchant = it },
                        showMerchantError = false,
                        merchantInputTestTag = "manual_merchant_input",
                        merchantErrorTestTag = "manual_merchant_error",
                    )
                    Button(
                        onClick = { submittedPaise = amountState.resolveRequiredPaise() },
                        modifier = Modifier.testTag("manual_submit_button"),
                    ) {
                        Text("Save")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("manual_amount_input").performTextReplacement("240+60*2")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("manual_submit_button").performClick()
        composeRule.waitForIdle()

        assertEquals(36_000L, submittedPaise)
    }

    @Test
    fun `PassbookPrivacyAmountField keeps operator bar mounted on keyboard focus and collapses on exit`() {
        val state = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "INR")
        lateinit var focusManager: FocusManager
        lateinit var inputModeManager: InputModeManager

        composeRule.setContent {
            MySmsTheme {
                focusManager = LocalFocusManager.current
                inputModeManager = LocalInputModeManager.current
                Column {
                    PassbookPrivacyAmountField(
                        state = state,
                        label = "Amount",
                        placeholder = "0",
                        privacyHint = "Hidden",
                        revealContentDescription = "Reveal",
                        hideContentDescription = "Hide",
                        inputTestTag = "focus_amount_input",
                    )
                    Button(
                        onClick = {},
                        modifier = Modifier.testTag("outside_next_button"),
                    ) {
                        Text("Next")
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertDoesNotExist()

        composeRule.onNodeWithTag("focus_amount_input").requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("focus_amount_input").assertIsFocused()
        composeRule.onNodeWithTag("focus_amount_input").performTextReplacement("140")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertIsDisplayed()

        // Tabbing forward from the text field before entering an operator lands on the operator bar
        // without unmounting it.
        composeRule.runOnIdle {
            inputModeManager.requestInputMode(InputMode.Keyboard)
            assertTrue(focusManager.moveFocus(FocusDirection.Next))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_ADD).assertIsFocused()

        // Continuing through the remaining enabled operator buttons keeps the bar mounted.
        val remainingOperatorTags =
            listOf(
                PassbookAmountCalculatorTestTags.OPERATOR_SUBTRACT,
                PassbookAmountCalculatorTestTags.OPERATOR_MULTIPLY,
                PassbookAmountCalculatorTestTags.OPERATOR_DIVIDE,
            )
        remainingOperatorTags.forEach { tag ->
            composeRule.runOnIdle { assertTrue(focusManager.moveFocus(FocusDirection.Next)) }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertIsDisplayed()
            composeRule.onNodeWithTag(tag).assertIsFocused()
        }

        // Moving focus past the operator bar to an external control collapses the bar when no
        // arithmetic expression is active.
        composeRule.runOnIdle { assertTrue(focusManager.moveFocus(FocusDirection.Next)) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("outside_next_button").assertIsFocused()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR).assertDoesNotExist()
    }

    @Test
    fun `PassbookPrivacyAmountField attaches polite live region only when calculation preview is active`() {
        val state = PassbookPrivacyAmountState(savedPaise = 50_000L, hideBalances = true, currencyCode = "INR")

        composeRule.setContent {
            MySmsTheme {
                PassbookPrivacyAmountField(
                    state = state,
                    label = "Amount",
                    placeholder = "Hidden",
                    privacyHint = "Saved amount hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    inputTestTag = "live_region_amount_input",
                )
            }
        }
        composeRule.waitForIdle()

        // When only the privacy hint is shown (no preview), no live region is attached.
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true).assertDoesNotExist()
        val privacyHintNode = composeRule.onNodeWithText("Saved amount hidden", useUnmergedTree = true).fetchSemanticsNode()
        assertNull(privacyHintNode.config.getOrNull(SemanticsProperties.LiveRegion))

        // Entering an arithmetic expression exposes LiveRegionMode.Polite on the preview supporting text.
        composeRule.onNodeWithTag("live_region_amount_input").performTextReplacement("10+5")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Calculated total ₹15")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Clearing back to a plain number removes the preview and its live region.
        composeRule.onNodeWithTag("live_region_amount_input").performTextReplacement("15")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.PREVIEW, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `PassbookAmountCalculatorButton exposes only clean contentDescription and Role Button without redundant symbol text`() {
        val state = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "INR")
        state.onValueChange("10+5")

        composeRule.setContent {
            MySmsTheme {
                PassbookPrivacyAmountField(
                    state = state,
                    label = "Amount",
                    placeholder = "0",
                    privacyHint = "Hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    inputTestTag = "clean_cd_amount_input",
                )
            }
        }
        composeRule.waitForIdle()

        val expectedButtons =
            listOf(
                PassbookAmountCalculatorTestTags.OPERATOR_ADD to "Add",
                PassbookAmountCalculatorTestTags.OPERATOR_SUBTRACT to "Subtract",
                PassbookAmountCalculatorTestTags.OPERATOR_MULTIPLY to "Multiply",
                PassbookAmountCalculatorTestTags.OPERATOR_DIVIDE to "Divide",
                PassbookAmountCalculatorTestTags.OPERATOR_EVALUATE to "Calculate amount",
            )
        expectedButtons.forEach { (tag, expectedCd) ->
            val node = composeRule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
            assertEquals(listOf(expectedCd), node.config.getOrNull(SemanticsProperties.ContentDescription))
            assertEquals(Role.Button, node.config.getOrNull(SemanticsProperties.Role))
            assertNull(
                "Expected decorative symbol text to be excluded from merged button semantics for $tag",
                node.config.getOrNull(SemanticsProperties.Text),
            )
        }
    }

    @Test
    fun `PassbookBudgetCalculator evaluateArithmeticExpressionResult distinguishes typed expression errors`() {
        assertEquals(
            PassbookAmountExpressionResult.Valid(20_500L),
            PassbookBudgetCalculator.evaluateArithmeticExpressionResult("140+65", "INR"),
        )
        assertEquals(
            PassbookAmountExpressionResult.Incomplete,
            PassbookBudgetCalculator.evaluateArithmeticExpressionResult("140+", "INR"),
        )
        assertEquals(
            PassbookAmountExpressionResult.DivisionByZero,
            PassbookBudgetCalculator.evaluateArithmeticExpressionResult("10/0", "INR"),
        )
        assertEquals(
            PassbookAmountExpressionResult.NonPositiveResult,
            PassbookBudgetCalculator.evaluateArithmeticExpressionResult("10-20", "INR"),
        )
        assertEquals(
            PassbookAmountExpressionResult.OutOfRange,
            PassbookBudgetCalculator.evaluateArithmeticExpressionResult("99999999999+1", "INR"),
        )
        assertEquals(
            PassbookAmountExpressionResult.Malformed,
            PassbookBudgetCalculator.evaluateArithmeticExpressionResult("10..5+1", "INR"),
        )
    }

    @Test
    fun `PassbookPrivacyAmountField disables invalid operators and shows localized typed expression errors`() {
        val state = PassbookPrivacyAmountState(savedPaise = null, hideBalances = false, currencyCode = "INR")
        var callerError by mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                PassbookPrivacyAmountField(
                    state = state,
                    label = "Amount",
                    placeholder = "0",
                    privacyHint = "Hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    errorMessage = callerError,
                    inputTestTag = "typed_err_amount_input",
                    errorTestTag = "typed_err_caller_error",
                )
            }
        }
        composeRule.waitForIdle()

        // Focus empty field: all operator buttons disabled
        composeRule.onNodeWithTag("typed_err_amount_input").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_ADD).assertIsNotEnabled()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_SUBTRACT).assertIsNotEnabled()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_MULTIPLY).assertIsNotEnabled()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_DIVIDE).assertIsNotEnabled()

        // Trailing decimal point: all operator buttons disabled
        composeRule.onNodeWithTag("typed_err_amount_input").performTextReplacement("140.")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_ADD).assertIsNotEnabled()

        // Valid number: all operator buttons enabled
        composeRule.onNodeWithTag("typed_err_amount_input").performTextReplacement("140")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_ADD).assertIsEnabled()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_SUBTRACT).assertIsEnabled()

        // Trailing +: + disabled, other operators enabled, and no error text shown (Incomplete is quiet)
        composeRule.onNodeWithTag("typed_err_amount_input").performTextReplacement("140+")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_ADD).assertIsNotEnabled()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.OPERATOR_SUBTRACT).assertIsEnabled()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.EXPRESSION_ERROR, useUnmergedTree = true).assertDoesNotExist()

        // Division by zero: localized error text shown
        composeRule.onNodeWithTag("typed_err_amount_input").performTextReplacement("10/0")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAmountCalculatorTestTags.EXPRESSION_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Cannot divide by zero")

        // Non-positive result: localized error text shown
        composeRule.onNodeWithTag("typed_err_amount_input").performTextReplacement("10-20")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAmountCalculatorTestTags.EXPRESSION_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Result must be greater than zero")

        // Caller errorMessage takes precedence over inline expression error
        composeRule.runOnIdle { callerError = "Amount is required." }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("typed_err_caller_error", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAmountCalculatorTestTags.EXPRESSION_ERROR, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `rememberPassbookPrivacyAmountState restores edited expression, reveal state, and pending suggestion across config changes`() {
        val restorationTester = StateRestorationTester(composeRule)
        lateinit var capturedState: PassbookPrivacyAmountState

        restorationTester.setContent {
            MySmsTheme {
                capturedState =
                    rememberPassbookPrivacyAmountState(
                        savedPaise = 50_000L,
                        hideBalances = true,
                        "budget_restore_test",
                        currencyCode = "INR",
                    )
                PassbookPrivacyAmountField(
                    state = capturedState,
                    label = "Amount",
                    placeholder = "Hidden",
                    privacyHint = "Hidden",
                    revealContentDescription = "Reveal",
                    hideContentDescription = "Hide",
                    inputTestTag = "restore_amount_input",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            capturedState.toggleReveal()
            capturedState.onValueChange("140+65")
        }
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        assertEquals("140+65", capturedState.text)
        assertTrue(capturedState.hasUserEdited)
        assertTrue(capturedState.isRevealed)
        assertEquals(20_500L, capturedState.evaluatedExpressionPaise)
    }

    @Test
    fun `PassbookManualRecurringTemplateSheet preserves in-progress draft inputs across state restoration`() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                PassbookManualRecurringTemplateSheet(
                    existingTemplate = null,
                    defaultEpochMillis = 1_773_100_800_000L,
                    hideBalances = false,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.MERCHANT_INPUT).performTextReplacement("Gym Membership")
        composeRule.onNodeWithTag(PassbookManualRecurringTestTags.AMOUNT_INPUT).performTextReplacement("1200+300")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.MERCHANT_INPUT)
            .assertTextContains("Gym Membership")
        composeRule
            .onNodeWithTag(PassbookManualRecurringTestTags.AMOUNT_INPUT)
            .assertTextContains("1200+300")
    }
}
