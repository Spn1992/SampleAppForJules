package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Shared accessible switch setting row built on [PrivateSmsSwitch] with a single [Role.Switch]
 * toggleable semantics node, optional [thumbContent], and guaranteed 48.dp minimum touch target
 * height (WCAG 2.2 SC 4.1.2 & SC 1.3.1).
 */
@Suppress("LongParameterList")
@Composable
fun PrivateSmsToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    thumbContent: (@Composable () -> Unit)? = null,
    subtitleContentDescription: String? = null,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val hasSpokenSubtitleOverride = !subtitle.isNullOrBlank() && subtitleContentDescription != null
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color =
                    if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier =
                    if (hasSpokenSubtitleOverride) {
                        Modifier.clearAndSetSemantics {
                            contentDescription = title
                        }
                    } else {
                        Modifier
                    },
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        if (subtitleContentDescription != null) {
                            Modifier.clearAndSetSemantics {
                                contentDescription = subtitleContentDescription
                            }
                        } else {
                            Modifier
                        },
                )
            }
        }
        PrivateSmsSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            thumbContent = thumbContent,
        )
    }
}
