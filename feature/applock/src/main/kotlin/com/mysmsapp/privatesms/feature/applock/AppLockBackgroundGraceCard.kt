package com.mysmsapp.privatesms.feature.applock

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
internal fun BackgroundGraceSelectorCard(
    inactivityTimeoutMillis: Long,
    backgroundGraceTimeoutMillis: Long,
    onSelectBackgroundGraceTimeout: (Long) -> Unit,
) {
    val effectiveGraceMillis =
        VaultAuthSessionManager.effectiveBackgroundGraceTimeoutMillis(
            backgroundGraceTimeoutMillis = backgroundGraceTimeoutMillis,
            inactivityTimeoutMillis = inactivityTimeoutMillis,
        )
    val inactivityLabel =
        stringResource(
            R.string.applock_timeout_minutes_format,
            (inactivityTimeoutMillis / 60_000L).coerceAtLeast(1L),
        )
    val hasCappedPresets =
        VaultAuthSessionManager.SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS.any {
            it > inactivityTimeoutMillis
        }
    val capHelperText =
        if (hasCappedPresets) {
            stringResource(R.string.applock_background_grace_cap_helper_format, inactivityLabel)
        } else {
            null
        }
    AppLockPresetSelectorCard(
        cardTestTag = AppLockTestTags.BACKGROUND_GRACE_CARD,
        icon = Icons.Outlined.Lock,
        title = stringResource(R.string.applock_background_grace_title),
        helperText = stringResource(R.string.applock_background_grace_helper),
        presets = VaultAuthSessionManager.SUPPORTED_BACKGROUND_GRACE_TIMEOUTS_MILLIS,
        selectedPresetMillis = effectiveGraceMillis,
        formatPresetLabel = { presetMillis -> formatBackgroundGraceLabel(presetMillis) },
        selectedContentDescriptionRes = R.string.applock_background_grace_selected_cd_format,
        unselectedContentDescriptionRes = R.string.applock_background_grace_set_cd_format,
        optionTestTag = AppLockTestTags::backgroundGraceOption,
        onSelectPreset = onSelectBackgroundGraceTimeout,
        isPresetEnabled = { presetMillis -> presetMillis <= inactivityTimeoutMillis },
        disabledContentDescription = { label ->
            stringResource(R.string.applock_background_grace_disabled_cd_format, label, inactivityLabel)
        },
        capHelperText = capHelperText,
        capHelperTestTag = AppLockTestTags.BACKGROUND_GRACE_CAP_HELPER,
    )
}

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
    isPresetEnabled: (Long) -> Boolean = { true },
    disabledContentDescription: (@Composable (String) -> String)? = null,
    capHelperText: String? = null,
    capHelperTestTag: String? = null,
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
                    val label = formatPresetLabel(presetMillis)
                    val enabled = isPresetEnabled(presetMillis)
                    AppLockPresetChip(
                        label = label,
                        isSelected = selectedPresetMillis == presetMillis,
                        enabled = enabled,
                        selectedContentDescriptionRes = selectedContentDescriptionRes,
                        unselectedContentDescriptionRes = unselectedContentDescriptionRes,
                        disabledContentDescription =
                            if (!enabled) {
                                disabledContentDescription?.invoke(label)
                            } else {
                                null
                            },
                        testTag = optionTestTag(presetMillis),
                        onSelect = { onSelectPreset(presetMillis) },
                    )
                }
            }
            if (!capHelperText.isNullOrBlank()) {
                Text(
                    text = capHelperText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        if (capHelperTestTag != null) {
                            Modifier.testTag(capHelperTestTag)
                        } else {
                            Modifier
                        },
                )
            }
            Text(
                text = helperText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class PresetChipVisuals(
    val containerColor: Color,
    val border: BorderStroke,
    val contentColor: Color,
)

@Composable
private fun resolvePresetChipVisuals(
    enabled: Boolean,
    selected: Boolean,
): PresetChipVisuals =
    when {
        !enabled ->
            PresetChipVisuals(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
        selected ->
            PresetChipVisuals(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                border = PrivateSmsInteractiveSurfaceDefaults.prominentBorder(),
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        else ->
            PresetChipVisuals(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                border = PrivateSmsInteractiveSurfaceDefaults.border(),
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }

@Composable
private fun AppLockPresetChip(
    label: String,
    isSelected: Boolean,
    enabled: Boolean,
    @StringRes selectedContentDescriptionRes: Int,
    @StringRes unselectedContentDescriptionRes: Int,
    disabledContentDescription: String?,
    testTag: String,
    onSelect: () -> Unit,
) {
    val effectiveSelected = isSelected && enabled
    val visuals = resolvePresetChipVisuals(enabled = enabled, selected = effectiveSelected)
    val optionContentDescription =
        when {
            !enabled && disabledContentDescription != null -> disabledContentDescription
            effectiveSelected -> stringResource(selectedContentDescriptionRes, label)
            else -> stringResource(unselectedContentDescriptionRes, label)
        }
    Surface(
        shape = CircleShape,
        color = visuals.containerColor,
        border = visuals.border,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .selectable(
                    selected = effectiveSelected,
                    enabled = enabled,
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
            if (effectiveSelected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = visuals.contentColor,
                    modifier = Modifier.size(16.dp),
                )
            }
            val relaxLineCaps =
                LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = visuals.contentColor,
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
    val effectiveGraceMillis =
        VaultAuthSessionManager.effectiveBackgroundGraceTimeoutMillis(
            backgroundGraceTimeoutMillis = backgroundGraceTimeoutMillis,
            inactivityTimeoutMillis = inactivityTimeoutMillis,
        )
    return if (effectiveGraceMillis <= VaultAuthSessionManager.BACKGROUND_GRACE_IMMEDIATE_MILLIS) {
        stringResource(R.string.applock_status_active_format, inactivityLabel)
    } else {
        stringResource(
            R.string.applock_status_active_with_grace_format,
            inactivityLabel,
            formatBackgroundGraceLabel(effectiveGraceMillis),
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
