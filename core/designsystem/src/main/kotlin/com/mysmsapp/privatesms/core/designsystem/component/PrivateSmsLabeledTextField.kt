package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Shared accessible Material 3 [OutlinedTextField] requiring a persistent non-blank [label]
 * (WCAG 2.2 SC 3.3.2 / Technique G131) so field identity remains visible both when empty and
 * when populated. When [errorMessage] is non-blank, attaches `semantics { error(...) }`
 * (WCAG 2.2 SC 4.1.2) using [errorSpokenMessage] when provided or [errorMessage] otherwise,
 * and renders it inside `supportingText` with `LiveRegionMode.Polite` (WCAG 2.2 SC 3.3.1),
 * taking precedence over non-error [supportingText]. When [isError] is true and [errorMessage]
 * is blank, promotes non-blank [supportingText] (or a localized fallback error message when
 * both are blank) so active error states never omit programmatic error semantics or polite
 * live-region announcements. Optional [placeholderContent] and [errorContent] slots allow
 * callers (such as masked privacy fields) to customize visual rendering while preserving
 * shared defaults and accessibility semantics.
 */
@Composable
@Suppress("LongParameterList")
fun PrivateSmsLabeledTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    colors: TextFieldColors = PrivateSmsTextFieldDefaults.outlinedColors(),
    errorMessage: String? = null,
    textStyle: TextStyle = LocalTextStyle.current,
    errorTestTag: String? = null,
    supportingTextModifier: Modifier = Modifier,
    supportingTextStyle: TextStyle? = null,
    placeholderContent: (@Composable () -> Unit)? = null,
    errorContent: (@Composable (Modifier) -> Unit)? = null,
    errorSpokenMessage: String? = null,
) {
    require(label.isNotBlank()) {
        "PrivateSmsLabeledTextField requires a non-blank label."
    }

    val effectiveIsError = isError || !errorMessage.isNullOrBlank() || errorContent != null
    val normalizedErrorMessage =
        resolveLabeledFieldErrorMessage(
            isError = effectiveIsError,
            errorMessage = errorMessage,
            supportingText = supportingText,
        )
    val resolvedSpokenError =
        resolveLabeledFieldSpokenError(
            effectiveIsError = effectiveIsError,
            errorSpokenMessage = errorSpokenMessage,
            normalizedErrorMessage = normalizedErrorMessage,
        )
    val fieldModifier =
        if (resolvedSpokenError != null) {
            modifier.semantics { error(resolvedSpokenError) }
        } else {
            modifier
        }
    val resolvedSupportingText =
        buildLabeledFieldErrorText(
            normalizedErrorMessage = normalizedErrorMessage,
            errorContent = errorContent,
            errorTestTag = errorTestTag,
        )
            ?: buildLabeledFieldHelperText(
                supportingText = supportingText,
                supportingTextModifier = supportingTextModifier,
                supportingTextStyle = supportingTextStyle,
            )
    val resolvedPlaceholder =
        buildLabeledFieldPlaceholder(
            placeholder = placeholder,
            placeholderContent = placeholderContent,
            textStyle = textStyle,
        )

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = fieldModifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = { Text(text = label) },
        placeholder = resolvedPlaceholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        supportingText = resolvedSupportingText,
        isError = effectiveIsError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        shape = shape,
        colors = colors,
    )
}

private fun resolveLabeledFieldSpokenError(
    effectiveIsError: Boolean,
    errorSpokenMessage: String?,
    normalizedErrorMessage: String?,
): String? =
    if (effectiveIsError) {
        errorSpokenMessage?.takeIf { it.isNotBlank() } ?: normalizedErrorMessage
    } else {
        null
    }

private fun buildLabeledFieldErrorText(
    normalizedErrorMessage: String?,
    errorContent: (@Composable (Modifier) -> Unit)?,
    errorTestTag: String?,
): (@Composable () -> Unit)? {
    if (errorContent == null && normalizedErrorMessage == null) return null
    return {
        val errorModifier =
            Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .let { base ->
                    if (errorTestTag != null) base.testTag(errorTestTag) else base
                }
        if (errorContent != null) {
            errorContent(errorModifier)
        } else {
            Text(
                text = requireNotNull(normalizedErrorMessage),
                modifier = errorModifier,
            )
        }
    }
}

private fun buildLabeledFieldHelperText(
    supportingText: String?,
    supportingTextModifier: Modifier,
    supportingTextStyle: TextStyle?,
): (@Composable () -> Unit)? {
    if (supportingText.isNullOrBlank()) return null
    return {
        Text(
            text = supportingText,
            modifier = supportingTextModifier,
            style = supportingTextStyle ?: LocalTextStyle.current,
        )
    }
}

private fun buildLabeledFieldPlaceholder(
    placeholder: String?,
    placeholderContent: (@Composable () -> Unit)?,
    textStyle: TextStyle,
): (@Composable () -> Unit)? =
    placeholderContent
        ?: placeholder?.let { hint ->
            {
                Text(
                    text = hint,
                    fontFamily = textStyle.fontFamily,
                )
            }
        }

@Composable
private fun resolveLabeledFieldErrorMessage(
    isError: Boolean,
    errorMessage: String?,
    supportingText: String?,
): String? {
    val explicitError = errorMessage?.takeIf { it.isNotBlank() }
    if (explicitError != null) return explicitError
    if (!isError) return null
    return supportingText?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.labeled_text_field_invalid_fallback_error)
}
