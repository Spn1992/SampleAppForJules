package com.mysmsapp.privatesms.feature.applock

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager

@Composable
internal fun AppLockPresetSelectorCard(
    cardTestTag: String,
    icon: ImageVector,
    title: String,
    helperText: String,
    presets: List<Long>,
    selectedPresetMillis: Long,
    formatPresetLabel: @Composable (Long) -> String,
    @StringRes selectedContentDescriptionRes: Int,
    @StringRes unselectedContentDescriptionRes: Int,
    optionTestTag: (Long) -> String,
    onSelectPreset: (Long) -> Unit,
) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(cardTestTag),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { presetMillis ->
                    AppLockPresetChip(
                        label = formatPresetLabel(presetMillis),
                        isSelected = selectedPresetMillis == presetMillis,
                        selectedContentDescriptionRes = selectedContentDescriptionRes,
                        unselectedContentDescriptionRes = unselectedContentDescriptionRes,
                        testTag = optionTestTag(presetMillis),
                        onSelect = { onSelectPreset(presetMillis) },
                    )
                }
            }
            Text(
                text = helperText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AppLockPresetChip(
    label: String,
    isSelected: Boolean,
    @StringRes selectedContentDescriptionRes: Int,
    @StringRes unselectedContentDescriptionRes: Int,
    testTag: String,
    onSelect: () -> Unit,
) {
    val optionContentDescription =
        if (isSelected) {
            stringResource(selectedContentDescriptionRes, label)
        } else {
            stringResource(unselectedContentDescriptionRes, label)
        }
    Surface(
        shape = CircleShape,
        color =
            if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        border =
            if (isSelected) {
                PrivateSmsInteractiveSurfaceDefaults.prominentBorder()
            } else {
                PrivateSmsInteractiveSurfaceDefaults.border()
            },
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onSelect,
                ).semantics {
                    contentDescription = optionContentDescription
                }.testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(16.dp),
                )
            }
            val relaxLineCaps =
                LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color =
                    if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
            )
        }
    }
}

@Composable
internal fun formatAppLockStatusText(
    isAppLockEnabled: Boolean,
    inactivityTimeoutMillis: Long,
    backgroundGraceTimeoutMillis: Long,
): String {
    if (!isAppLockEnabled) {
        return stringResource(R.string.applock_status_off)
    }
    val inactivityLabel =
        stringResource(
            R.string.applock_timeout_minutes_format,
            (inactivityTimeoutMillis / 60_000L).coerceAtLeast(1L),
        )
    return if (backgroundGraceTimeoutMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
        stringResource(R.string.applock_status_active_format, inactivityLabel)
    } else {
        stringResource(
            R.string.applock_status_active_with_grace_format,
            inactivityLabel,
            formatBackgroundGraceLabel(backgroundGraceTimeoutMillis),
        )
    }
}

@Composable
internal fun formatBackgroundGraceLabel(graceMillis: Long): String =
    when {
        graceMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS ->
            stringResource(R.string.applock_background_grace_immediate)
        graceMillis < 60_000L ->
            stringResource(R.string.applock_background_grace_seconds_format, (graceMillis / 1_000L).coerceAtLeast(1L))
        else ->
            stringResource(R.string.applock_timeout_minutes_format, (graceMillis / 60_000L).coerceAtLeast(1L))
    }

internal fun formatBackgroundGraceLabel(
    resources: Resources,
    graceMillis: Long,
): String =
    when {
        graceMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS ->
            resources.getString(R.string.applock_background_grace_immediate)
        graceMillis < 60_000L ->
            resources.getString(
                R.string.applock_background_grace_seconds_format,
                (graceMillis / 1_000L).coerceAtLeast(1L),
            )
        else ->
            resources.getString(
                R.string.applock_timeout_minutes_format,
                (graceMillis / 60_000L).coerceAtLeast(1L),
            )
    }
