package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Shared accessible Material 3 [OutlinedTextField] requiring a persistent non-blank [label]
 * (WCAG 2.2 SC 3.3.2 / Technique G131) so field identity remains visible both when empty and
 * when populated. When [errorMessage] is non-blank, attaches `semantics { error(errorMessage) }`
 * (WCAG 2.2 SC 4.1.2) and renders it inside `supportingText` with `LiveRegionMode.Polite`
 * (WCAG 2.2 SC 3.3.1), taking precedence over non-error [supportingText].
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
    shape: Shape = RoundedCornerShape(12.dp),
    colors: TextFieldColors = PrivateSmsTextFieldDefaults.outlinedColors(),
    errorMessage: String? = null,
    textStyle: TextStyle = LocalTextStyle.current,
    errorTestTag: String? = null,
) {
    require(label.isNotBlank()) {
        "PrivateSmsLabeledTextField requires a non-blank label."
    }

    val normalizedErrorMessage = errorMessage?.takeIf { it.isNotBlank() }
    val effectiveIsError = isError || normalizedErrorMessage != null
    val fieldModifier =
        if (normalizedErrorMessage != null) {
            modifier.semantics { error(normalizedErrorMessage) }
        } else {
            modifier
        }
    val resolvedSupportingText: (@Composable () -> Unit)? =
        when {
            normalizedErrorMessage != null -> {
                {
                    val errorModifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .let { base ->
                                if (errorTestTag != null) base.testTag(errorTestTag) else base
                            }
                    Text(
                        text = normalizedErrorMessage,
                        modifier = errorModifier,
                    )
                }
            }
            !supportingText.isNullOrBlank() -> {
                { Text(text = supportingText) }
            }
            else -> null
        }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = fieldModifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = { Text(text = label) },
        placeholder = placeholder?.let { hint -> { Text(text = hint) } },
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
