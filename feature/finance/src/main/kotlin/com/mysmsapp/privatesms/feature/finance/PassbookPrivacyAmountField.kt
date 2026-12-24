package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTextFieldDefaults

internal sealed interface PassbookOptionalAmountResolution {
    data class Valid(
        val paise: Long?,
    ) : PassbookOptionalAmountResolution

    data object Invalid : PassbookOptionalAmountResolution
}

@Stable
internal class PassbookPrivacyAmountState(
    private val savedPaise: Long?,
    hideBalances: Boolean,
    private val allowZero: Boolean = false,
) {
    private val isPrivacyProtected: Boolean = hideBalances && savedPaise != null
    private val formattedSavedValue: String? =
        savedPaise?.let { paise ->
            if (allowZero) {
                PassbookBudgetCalculator.formatNonNegativePaiseForInput(paise)
            } else {
                PassbookBudgetCalculator.formatPaiseForInput(paise)
            }
        }
    private val initialText: String = if (isPrivacyProtected) "" else formattedSavedValue.orEmpty()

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
        get() = isMasked && !hasUserEdited && text.isBlank()

    val isDirty: Boolean
        get() =
            if (isPrivacyProtected) {
                hasUserEdited &&
                    text.trim() != (if (isRevealed) formattedSavedValue.orEmpty() else "")
            } else {
                text.trim() != initialText.trim()
            }

    fun onValueChange(next: String) {
        text = next
        hasUserEdited = true
    }

    fun toggleReveal() {
        if (!isPrivacyProtected) return
        if (isMasked) {
            isRevealed = true
            if (!hasUserEdited && text.isBlank()) {
                text = formattedSavedValue.orEmpty()
            }
        } else {
            isRevealed = false
            if (!hasUserEdited) {
                text = ""
            }
        }
    }

    fun syncRevealState(revealed: Boolean) {
        if (!isPrivacyProtected || isRevealed == revealed) return
        toggleReveal()
    }

    fun resolveRequiredPaise(): Long? {
        if (!hasUserEdited && savedPaise != null) {
            return savedPaise
        }
        return if (allowZero) {
            PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise(text)
        } else {
            PassbookBudgetCalculator.parseRupeeInputToPaise(text)
        }
    }

    fun resolveOptionalPaise(): PassbookOptionalAmountResolution {
        if (!hasUserEdited && savedPaise != null) {
            return PassbookOptionalAmountResolution.Valid(savedPaise)
        }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return PassbookOptionalAmountResolution.Valid(null)
        }
        val parsed =
            if (allowZero) {
                PassbookBudgetCalculator.parseNonNegativeRupeeInputToPaise(trimmed)
            } else {
                PassbookBudgetCalculator.parseRupeeInputToPaise(trimmed)
            }
        return if (parsed != null) {
            PassbookOptionalAmountResolution.Valid(parsed)
        } else {
            PassbookOptionalAmountResolution.Invalid
        }
    }
}

@Composable
internal fun rememberPassbookPrivacyAmountState(
    savedPaise: Long?,
    hideBalances: Boolean,
    vararg resetKeys: Any?,
    allowZero: Boolean = false,
): PassbookPrivacyAmountState =
    remember(savedPaise, hideBalances, allowZero, *resetKeys) {
        PassbookPrivacyAmountState(
            savedPaise = savedPaise,
            hideBalances = hideBalances,
            allowZero = allowZero,
        )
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

    Box(modifier = containerModifier) {
        if (hasSpokenPlaceholderOverride || hasSpokenErrorOverride) {
            val normalizedError = errorMessage?.takeIf { it.isNotBlank() }
            val resolvedSpokenError = errorSpokenMessage?.takeIf { it.isNotBlank() } ?: normalizedError
            val fieldModifier =
                Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (inputTestTag != null) base.testTag(inputTestTag) else base
                    }.let { base ->
                        if (resolvedSpokenError != null) {
                            base.semantics { error(resolvedSpokenError) }
                        } else {
                            base
                        }
                    }
            val supporting: (@Composable () -> Unit)? =
                when {
                    normalizedError != null -> {
                        {
                            val errorModifier =
                                Modifier
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .let { base ->
                                        if (errorTestTag != null) base.testTag(errorTestTag) else base
                                    }
                            PassbookMaskedText(
                                visualText = normalizedError,
                                spokenText = resolvedSpokenError ?: normalizedError,
                                isMasked = hasSpokenErrorOverride,
                                modifier = errorModifier,
                            )
                        }
                    }
                    showPrivacyHint -> {
                        { Text(text = privacyHint) }
                    }
                    else -> null
                }
            OutlinedTextField(
                value = state.text,
                onValueChange = { next ->
                    state.onValueChange(next)
                    onUserValueChange?.invoke()
                },
                modifier = fieldModifier,
                enabled = enabled,
                label = { Text(text = label) },
                placeholder = {
                    PassbookMaskedText(
                        visualText = placeholder,
                        spokenText = placeholderSpokenText ?: placeholder,
                        isMasked = hasSpokenPlaceholderOverride,
                    )
                },
                trailingIcon = trailingIcon,
                supportingText = supporting,
                isError = normalizedError != null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = MaterialTheme.shapes.medium,
                colors = PrivateSmsTextFieldDefaults.outlinedColors(),
            )
        } else {
            PrivateSmsLabeledTextField(
                value = state.text,
                onValueChange = { next ->
                    state.onValueChange(next)
                    onUserValueChange?.invoke()
                },
                label = label,
                placeholder = placeholder,
                enabled = enabled,
                supportingText = if (showPrivacyHint) privacyHint else null,
                errorMessage = errorMessage,
                errorTestTag = errorTestTag,
                trailingIcon = trailingIcon,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .let { base ->
                            if (inputTestTag != null) base.testTag(inputTestTag) else base
                        },
            )
        }
    }
}
