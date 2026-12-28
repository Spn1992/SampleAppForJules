package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Shared accessible search field wrapping [OutlinedTextField] with a required persistent
 * [label] (WCAG 2.2 SC 3.3.2 / G131), a decorative leading search icon (`contentDescription = null`
 * to prevent TalkBack double-announcement), a >=48dp clear [IconButton] when [value] is
 * non-empty, and optional loading / trailing content slots.
 */
@Composable
fun PrivateSmsSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    loadingContentDescription: String = stringResource(R.string.search_field_loading_cd),
    clearButtonContentDescription: String = stringResource(R.string.search_field_clear_cd),
    clearButtonTestTag: String? = null,
    onClear: () -> Unit = { onValueChange("") },
    keyboardOptions: KeyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingContent: (@Composable () -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    colors: TextFieldColors = PrivateSmsTextFieldDefaults.outlinedColors(),
    leadingIcon: ImageVector = Icons.Outlined.Search,
    clearIcon: ImageVector = Icons.Outlined.Close,
    singleLineLabelAndPlaceholder: Boolean = false,
) {
    require(label.isNotBlank()) {
        "PrivateSmsSearchField requires a non-blank label."
    }

    val hasTrailing = isLoading || value.isNotEmpty() || trailingContent != null
    val enforceSingleLine =
        singleLineLabelAndPlaceholder &&
            LocalDensity.current.fontScale < AdaptiveLayoutDefaults.REFLOW_FONT_SCALE

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        singleLine = true,
        label = {
            if (enforceSingleLine) {
                Text(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(text = label)
            }
        },
        placeholder =
            placeholder?.let { hint ->
                {
                    if (enforceSingleLine) {
                        Text(
                            text = hint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(text = hint)
                    }
                }
            },
        leadingIcon = {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
            )
        },
        trailingIcon =
            if (hasTrailing) {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isLoading) {
                            AccessibleProgressIndicator(
                                contentDescription = loadingContentDescription,
                                variant = AccessibleProgressIndicatorVariant.Circular,
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        if (value.isNotEmpty()) {
                            val clearModifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .let { base ->
                                        if (clearButtonTestTag != null) base.testTag(clearButtonTestTag) else base
                                    }
                            IconButton(
                                onClick = onClear,
                                enabled = enabled,
                                modifier = clearModifier,
                            ) {
                                Icon(
                                    imageVector = clearIcon,
                                    contentDescription = clearButtonContentDescription,
                                )
                            }
                        }
                        trailingContent?.invoke()
                    }
                }
            } else {
                null
            },
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        shape = shape,
        colors = colors,
    )
}
