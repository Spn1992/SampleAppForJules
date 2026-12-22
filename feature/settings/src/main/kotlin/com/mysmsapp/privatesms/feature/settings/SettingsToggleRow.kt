package com.mysmsapp.privatesms.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow

/**
 * Thin delegating wrapper around [PrivateSmsToggleRow] for `:feature:settings` call sites.
 */
@Composable
internal fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    PrivateSmsToggleRow(
        title = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        subtitle = subtitle,
        enabled = enabled,
    )
}
