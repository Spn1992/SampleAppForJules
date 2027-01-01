package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField

internal object PassbookAmountCalculatorTestTags {
    const val OPERATOR_BAR = "passbook_amount_calc_bar"
    const val OPERATOR_ADD = "passbook_amount_calc_add"
    const val OPERATOR_SUBTRACT = "passbook_amount_calc_subtract"
    const val OPERATOR_MULTIPLY = "passbook_amount_calc_multiply"
    const val OPERATOR_DIVIDE = "passbook_amount_calc_divide"
    const val OPERATOR_EVALUATE = "passbook_amount_calc_evaluate"
    const val PREVIEW = "passbook_amount_calc_preview"
    const val EXPRESSION_ERROR = "passbook_amount_calc_error"
}

internal sealed interface PassbookOptionalAmountResolution {
    data class Valid(
        val paise: Long?,
    ) : PassbookOptionalAmountResolution

    data object Invalid : PassbookOptionalAmountResolution
}

@Stable
internal class PassbookPrivacyAmountState(
    private val savedPaise: Long?,
    private val hideBalances: Boolean,
    val allowZero: Boolean = false,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    initialTextOverride: String? = null,
) {
    val currencyCode: String = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
    val isZeroDecimalCurrency: Boolean = InrCurrencyFormatter.isZeroDecimalCurrency(this.currencyCode)
    private val formattedSavedValue: String? = savedPaise?.let(::formatPaise)
    private val initialText: String =
        initialTextOverride ?: if (hideBalances && savedPaise != null) "" else formattedSavedValue.orEmpty()

    var pendingMaskedPaise: Long? by mutableStateOf(null)
        private set

    private val activeProtectedPaise: Long?
        get() = pendingMaskedPaise ?: savedPaise

    private val isPrivacyProtected: Boolean
        get() = hideBalances && activeProtectedPaise != null

    private val formattedProtectedValue: String?
        get() = pendingMaskedPaise?.let(::formatPaise) ?: formattedSavedValue

    var isRevealed: Boolean by mutableStateOf(false)
        private set

    var hasUserEdited: Boolean by mutableStateOf(false)
        private set

    var text: String by mutableStateOf(initialText)
        private set

    val canToggleReveal: Boolean
        get() = isPrivacyProtected

    val isMasked: Boolean
        get() = isPrivacyProtected && !isRevealed

    val isShowingPrivacyHint: Boolean
        get() = isMasked && text.isBlank() && (!hasUserEdited || pendingMaskedPaise != null)

    val hasArithmeticExpression: Boolean
        get() =
            !isShowingPrivacyHint &&
                PassbookBudgetCalculator.hasArithmeticExpression(
                    rawInput = text,
                    currencyCode = currencyCode,
                )

    val expressionEvaluationResult: PassbookAmountExpressionResult?
        get() =
            if (hasArithmeticExpression) {
                PassbookBudgetCalculator.evaluateArithmeticExpressionResult(
                    rawInput = text,
                    currencyCode = currencyCode,
                    allowZero = allowZero,
                )
            } else {
                null
            }

    val evaluatedExpressionPaise: Long?
        get() = (expressionEvaluationResult as? PassbookAmountExpressionResult.Valid)?.minorUnits

    val isDirty: Boolean
        get() =
            if (pendingMaskedPaise != null) {
                pendingMaskedPaise != savedPaise
            } else if (hideBalances && savedPaise != null) {
                hasUserEdited &&
                    text.trim() != (if (isRevealed) formattedSavedValue.orEmpty() else "")
            } else {
                text.trim() != initialText.trim()
            }

    fun onValueChange(next: String) {
        pendingMaskedPaise = null
        text = next
        hasUserEdited = true
    }

    fun canAppendOperator(operator: Char): Boolean {
        if (!PassbookAmountExpressionEvaluator.isArithmeticOperator(operator)) return false
        if (isShowingPrivacyHint) return false
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty() || trimmed.endsWith('.')) return false
        if (PassbookAmountExpressionEvaluator.isSameOperator(trimmed.last(), operator)) {
            return false
        }
        return true
    }

    fun appendOperator(operator: Char): Boolean {
        if (!canAppendOperator(operator)) return false
        val trimmed = text.trimEnd()
        val nextText =
            if (PassbookAmountExpressionEvaluator.isArithmeticOperator(trimmed.last())) {
                trimmed.dropLast(1) + operator
            } else {
                "$trimmed$operator"
            }
        pendingMaskedPaise = null
        text = nextText
        hasUserEdited = true
        return true
    }

    fun evaluateExpressionInPlace(): Boolean {
        if (isShowingPrivacyHint) return false
        val evaluated = evaluatedExpressionPaise ?: return false
        pendingMaskedPaise = null
        text = formatPaise(evaluated)
        hasUserEdited = true
        return true
    }

    fun applySuggestedPaise(paise: Long) {
        hasUserEdited = true
        if (hideBalances) {
            pendingMaskedPaise = paise
            text = if (isRevealed) formatPaise(paise) else ""
        } else {
            pendingMaskedPaise = null
            text = formatPaise(paise)
        }
    }

    fun toggleReveal() {
        if (!isPrivacyProtected) return
        if (isMasked) {
            isRevealed = true
            if (text.isBlank() && (!hasUserEdited || pendingMaskedPaise != null)) {
                text = formattedProtectedValue.orEmpty()
            }
        } else {
            isRevealed = false
            if (!hasUserEdited || pendingMaskedPaise != null) {
                text = ""
            }
        }
    }

    fun syncRevealState(revealed: Boolean) {
        if (!isPrivacyProtected || isRevealed == revealed) return
        toggleReveal()
    }

    fun resolveRequiredPaise(): Long? {
        if (pendingMaskedPaise != null && text.isBlank()) {
            return pendingMaskedPaise
        }
        if (!hasUserEdited && savedPaise != null) {
            return savedPaise
        }
        return parsePrivacyAmountInputToPaise(text, allowZero, currencyCode)
    }

    fun resolveOptionalPaise(): PassbookOptionalAmountResolution {
        if (pendingMaskedPaise != null && text.isBlank()) {
            return PassbookOptionalAmountResolution.Valid(pendingMaskedPaise)
        }
        if (!hasUserEdited && savedPaise != null) {
            return PassbookOptionalAmountResolution.Valid(savedPaise)
        }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return PassbookOptionalAmountResolution.Valid(null)
        }
        val parsed = parsePrivacyAmountInputToPaise(trimmed, allowZero, currencyCode)
        return if (parsed != null) {
            PassbookOptionalAmountResolution.Valid(parsed)
        } else {
            PassbookOptionalAmountResolution.Invalid
        }
    }

    private fun formatPaise(paise: Long): String =
        if (allowZero) {
            PassbookBudgetCalculator.formatNonNegativePaiseForInput(
                paise = paise,
                currencyCode = currencyCode,
            )
        } else {
            PassbookBudgetCalculator.formatPaiseForInput(
                paise = paise,
                currencyCode = currencyCode,
            )
        }

    companion object {
        fun saver(
            savedPaise: Long?,
            hideBalances: Boolean,
            allowZero: Boolean,
            currencyCode: String,
            initialTextOverride: String?,
        ): Saver<PassbookPrivacyAmountState, Any> =
            listSaver(
                save = { state ->
                    listOf(
                        state.text,
                        state.hasUserEdited,
                        state.isRevealed,
                        state.pendingMaskedPaise,
                    )
                },
                restore = { saved ->
                    PassbookPrivacyAmountState(
                        savedPaise = savedPaise,
                        hideBalances = hideBalances,
                        allowZero = allowZero,
                        currencyCode = currencyCode,
                        initialTextOverride = initialTextOverride,
                    ).apply {
                        text = saved[0] as String
                        hasUserEdited = saved[1] as Boolean
                        isRevealed = saved[2] as Boolean
                        pendingMaskedPaise = saved[3] as Long?
                    }
                },
            )
    }
}

private fun parsePrivacyAmountInputToPaise(
    rawInput: String,
    allowZero: Boolean,
    currencyCode: String,
): Long? =
    if (allowZero) {
        PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise(
            rawInput = rawInput,
            currencyCode = currencyCode,
        )
    } else {
        PassbookBudgetCalculator.parseRupeeInputToPaise(
            rawInput = rawInput,
            currencyCode = currencyCode,
        )
    }

@Suppress("LongParameterList")
@Composable
internal fun rememberPassbookPrivacyAmountState(
    savedPaise: Long?,
    hideBalances: Boolean,
    vararg resetKeys: Any?,
    allowZero: Boolean = false,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    initialTextOverride: String? = null,
): PassbookPrivacyAmountState {
    val normalizedCurrencyCode = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
    return rememberSaveable(
        savedPaise,
        hideBalances,
        allowZero,
        normalizedCurrencyCode,
        *resetKeys,
        saver =
            PassbookPrivacyAmountState.saver(
                savedPaise = savedPaise,
                hideBalances = hideBalances,
                allowZero = allowZero,
                currencyCode = normalizedCurrencyCode,
                initialTextOverride = initialTextOverride,
            ),
    ) {
        PassbookPrivacyAmountState(
            savedPaise = savedPaise,
            hideBalances = hideBalances,
            allowZero = allowZero,
            currencyCode = normalizedCurrencyCode,
            initialTextOverride = initialTextOverride,
        )
    }
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
@Composable
internal fun PassbookPrivacyAmountField(
    state: PassbookPrivacyAmountState,
    label: String,
    placeholder: String,
    privacyHint: String,
    revealContentDescription: String,
    hideContentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    errorMessage: String? = null,
    placeholderSpokenText: String? = null,
    errorSpokenMessage: String? = null,
    onUserValueChange: (() -> Unit)? = null,
    inputTestTag: String? = null,
    errorTestTag: String? = null,
    revealButtonTestTag: String? = null,
    hintTestTag: String? = null,
) {
    val showPrivacyHint = state.isShowingPrivacyHint && errorMessage.isNullOrBlank()
    val containerModifier =
        if (showPrivacyHint && hintTestTag != null) {
            modifier.testTag(hintTestTag)
        } else {
            modifier
        }
    val trailingIcon: (@Composable () -> Unit)? =
        if (state.canToggleReveal) {
            {
                val revealCd = if (state.isMasked) revealContentDescription else hideContentDescription
                val revealStateDesc =
                    stringResource(
                        if (state.isMasked) {
                            R.string.passbook_detail_privacy_state_hidden
                        } else {
                            R.string.passbook_detail_privacy_state_visible
                        },
                    )
                IconButton(
                    onClick = { state.toggleReveal() },
                    enabled = enabled,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics {
                                contentDescription = revealCd
                                stateDescription = revealStateDesc
                            }.let { base ->
                                if (revealButtonTestTag != null) base.testTag(revealButtonTestTag) else base
                            },
                ) {
                    Icon(
                        imageVector =
                            if (state.isMasked) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                        contentDescription = null,
                    )
                }
            }
        } else {
            null
        }

    val hasSpokenPlaceholderOverride =
        placeholderSpokenText != null && placeholderSpokenText != placeholder
    val hasSpokenErrorOverride =
        errorSpokenMessage != null && errorMessage != null && errorSpokenMessage != errorMessage
    val normalizedError = errorMessage?.takeIf { it.isNotBlank() }
    val resolvedSpokenError = errorSpokenMessage?.takeIf { it.isNotBlank() } ?: normalizedError
    var hasGroupFocus by remember { mutableStateOf(false) }
    val expressionResult = if (normalizedError == null) state.expressionEvaluationResult else null
    val evaluatedPaise = (expressionResult as? PassbookAmountExpressionResult.Valid)?.minorUnits
    val formattedPreviewAmount =
        evaluatedPaise?.let { paise ->
            InrCurrencyFormatter.formatAmount(
                amountMinorUnits = paise,
                currencyCode = state.currencyCode,
            )
        }
    val previewSupportingText =
        formattedPreviewAmount?.let { formatted ->
            stringResource(R.string.passbook_amount_calc_preview, formatted)
        }
    val previewSpokenText =
        formattedPreviewAmount?.let { formatted ->
            stringResource(R.string.passbook_amount_calc_preview_cd, formatted)
        }
    val expressionErrorSupportingText =
        when (expressionResult) {
            PassbookAmountExpressionResult.DivisionByZero ->
                stringResource(R.string.passbook_amount_calc_error_division_by_zero)
            PassbookAmountExpressionResult.NonPositiveResult ->
                stringResource(
                    if (state.allowZero) {
                        R.string.passbook_amount_calc_error_negative
                    } else {
                        R.string.passbook_amount_calc_error_non_positive
                    },
                )
            PassbookAmountExpressionResult.OutOfRange ->
                stringResource(R.string.passbook_amount_calc_error_out_of_range)
            PassbookAmountExpressionResult.Malformed ->
                stringResource(R.string.passbook_amount_calc_error_malformed)
            is PassbookAmountExpressionResult.Valid,
            PassbookAmountExpressionResult.Incomplete,
            null,
            -> null
        }
    val resolvedSupportingText =
        when {
            previewSupportingText != null -> previewSupportingText
            expressionErrorSupportingText != null -> expressionErrorSupportingText
            showPrivacyHint -> privacyHint
            else -> null
        }
    val resolvedSupportingTextModifier =
        when {
            previewSpokenText != null ->
                Modifier
                    .testTag(PassbookAmountCalculatorTestTags.PREVIEW)
                    .semantics {
                        contentDescription = previewSpokenText
                        liveRegion = LiveRegionMode.Polite
                    }
            expressionErrorSupportingText != null ->
                Modifier
                    .testTag(PassbookAmountCalculatorTestTags.EXPRESSION_ERROR)
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                    }
            else -> Modifier
        }
    val showCalculatorBar = enabled && (hasGroupFocus || state.hasArithmeticExpression)

    Column(
        modifier =
            containerModifier.onFocusChanged { focusState ->
                hasGroupFocus = focusState.hasFocus
            },
    ) {
        PrivateSmsLabeledTextField(
            value = state.text,
            onValueChange = { next ->
                state.onValueChange(next)
                onUserValueChange?.invoke()
            },
            label = label,
            placeholder = placeholder,
            placeholderContent =
                if (hasSpokenPlaceholderOverride) {
                    {
                        PassbookMaskedText(
                            visualText = placeholder,
                            spokenText = placeholderSpokenText ?: placeholder,
                            isMasked = true,
                        )
                    }
                } else {
                    null
                },
            enabled = enabled,
            supportingText = resolvedSupportingText,
            supportingTextModifier = resolvedSupportingTextModifier,
            errorMessage = normalizedError,
            errorSpokenMessage = if (normalizedError != null) resolvedSpokenError else null,
            errorContent =
                if (normalizedError != null && hasSpokenErrorOverride) {
                    { errorModifier ->
                        PassbookMaskedText(
                            visualText = normalizedError,
                            spokenText = resolvedSpokenError ?: normalizedError,
                            isMasked = true,
                            modifier = errorModifier,
                        )
                    }
                } else {
                    null
                },
            errorTestTag = errorTestTag,
            trailingIcon = trailingIcon,
            singleLine = true,
            keyboardOptions =
                KeyboardOptions(
                    keyboardType =
                        if (state.isZeroDecimalCurrency) {
                            KeyboardType.Number
                        } else {
                            KeyboardType.Decimal
                        },
                ),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (inputTestTag != null) base.testTag(inputTestTag) else base
                    },
        )
        if (showCalculatorBar) {
            PassbookAmountCalculatorBar(
                canAppendOperator = state::canAppendOperator,
                canEvaluate = state.evaluatedExpressionPaise != null,
                onOperatorClick = { op ->
                    if (state.appendOperator(op)) {
                        onUserValueChange?.invoke()
                    }
                },
                onEvaluateClick = {
                    if (state.evaluateExpressionInPlace()) {
                        onUserValueChange?.invoke()
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PassbookAmountCalculatorBar(
    canAppendOperator: (Char) -> Boolean,
    canEvaluate: Boolean,
    onOperatorClick: (Char) -> Unit,
    onEvaluateClick: () -> Unit,
) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .testTag(PassbookAmountCalculatorTestTags.OPERATOR_BAR),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PassbookAmountCalculatorButton(
            symbol = "+",
            contentDescription = stringResource(R.string.passbook_amount_calc_add_cd),
            testTag = PassbookAmountCalculatorTestTags.OPERATOR_ADD,
            enabled = canAppendOperator('+'),
            onClick = { onOperatorClick('+') },
        )
        PassbookAmountCalculatorButton(
            symbol = "−",
            contentDescription = stringResource(R.string.passbook_amount_calc_subtract_cd),
            testTag = PassbookAmountCalculatorTestTags.OPERATOR_SUBTRACT,
            enabled = canAppendOperator('-'),
            onClick = { onOperatorClick('-') },
        )
        PassbookAmountCalculatorButton(
            symbol = "×",
            contentDescription = stringResource(R.string.passbook_amount_calc_multiply_cd),
            testTag = PassbookAmountCalculatorTestTags.OPERATOR_MULTIPLY,
            enabled = canAppendOperator('×'),
            onClick = { onOperatorClick('×') },
        )
        PassbookAmountCalculatorButton(
            symbol = "÷",
            contentDescription = stringResource(R.string.passbook_amount_calc_divide_cd),
            testTag = PassbookAmountCalculatorTestTags.OPERATOR_DIVIDE,
            enabled = canAppendOperator('÷'),
            onClick = { onOperatorClick('÷') },
        )
        PassbookAmountCalculatorButton(
            symbol = "=",
            contentDescription = stringResource(R.string.passbook_amount_calc_evaluate_cd),
            testTag = PassbookAmountCalculatorTestTags.OPERATOR_EVALUATE,
            enabled = canEvaluate,
            isProminent = true,
            onClick = onEvaluateClick,
        )
    }
}

@Composable
private fun PassbookAmountCalculatorButton(
    symbol: String,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    isProminent: Boolean = false,
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor =
        when {
            !enabled -> colorScheme.surfaceContainerLow
            isProminent -> colorScheme.primary
            else -> PrivateSmsInteractiveSurfaceDefaults.tonalContainerColor()
        }
    val contentColor =
        when {
            !enabled -> colorScheme.onSurface.copy(alpha = 0.38f)
            isProminent -> colorScheme.onPrimary
            else -> PrivateSmsInteractiveSurfaceDefaults.tonalContentColor()
        }
    val border =
        when {
            !enabled -> PrivateSmsInteractiveSurfaceDefaults.border()
            isProminent -> PrivateSmsInteractiveSurfaceDefaults.prominentBorder()
            else -> PrivateSmsInteractiveSurfaceDefaults.tonalBorder()
        }
    PrivateSmsInteractiveTonalSurface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        modifier =
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag(testTag)
                .semantics { this.contentDescription = contentDescription },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Text(
                text = symbol,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}
