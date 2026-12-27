package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader

@Composable
internal fun SettingsSmsDeliveryReportsCard(
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier = modifier.testTag(SettingsTestTags.SETTINGS_DELIVERY_REPORTS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.settings_delivery_reports_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_delivery_reports_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_delivery_reports_switch_label),
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_DELIVERY_REPORTS_SWITCH),
            )
        }
    }
}

@Composable
internal fun SettingsSimpleCharactersCard(
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier = modifier.testTag(SettingsTestTags.SETTINGS_SIMPLE_CHARACTERS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.settings_simple_characters_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_simple_characters_switch_label),
                subtitle = stringResource(R.string.settings_simple_characters_subtitle),
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_SIMPLE_CHARACTERS_SWITCH),
            )
        }
    }
}

@Composable
internal fun SettingsEnterKeySendsCard(
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCardSurface(
        modifier = modifier.testTag(SettingsTestTags.SETTINGS_ENTER_KEY_SENDS_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.settings_enter_key_sends_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_enter_key_sends_switch_label),
                subtitle = stringResource(R.string.settings_enter_key_sends_subtitle),
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag(SettingsTestTags.SETTINGS_ENTER_KEY_SENDS_SWITCH),
            )
        }
    }
}
