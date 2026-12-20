package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader

object SettingsWaveV8TestTags {
    const val LONG_SMS_TO_MMS_CARD = "settings_long_sms_to_mms_card"
    const val LONG_SMS_TO_MMS_THRESHOLD_GROUP = "settings_long_sms_to_mms_threshold_group"

    fun longSmsToMmsModeOption(mode: LongSmsToMmsModeOption): String = "settings_long_sms_to_mms_mode_${mode.storageValue.lowercase()}"

    fun longSmsToMmsThresholdOption(threshold: Int): String = "settings_long_sms_to_mms_threshold_$threshold"
}

@Composable
internal fun SettingsLongSmsToMmsCard(
    selectedMode: LongSmsToMmsModeOption,
    customThreshold: Int,
    onSelectMode: (LongSmsToMmsModeOption) -> Unit,
    onSelectCustomThreshold: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modeGroupCd = stringResource(R.string.settings_long_sms_to_mms_mode_group_cd)
    val thresholdGroupCd = stringResource(R.string.settings_long_sms_to_mms_threshold_group_cd)

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveV8TestTags.LONG_SMS_TO_MMS_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.settings_long_sms_to_mms_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_long_sms_to_mms_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .semantics { contentDescription = modeGroupCd },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LongSmsToMmsModeOption.entries.forEach { mode ->
                    SettingsSelectablePill(
                        label = longSmsToMmsModeLabel(mode),
                        selected = mode == selectedMode,
                        onClick = { onSelectMode(mode) },
                        testTag = SettingsWaveV8TestTags.longSmsToMmsModeOption(mode),
                    )
                }
            }
            Text(
                text = longSmsToMmsModeDescription(selectedMode, customThreshold),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (selectedMode == LongSmsToMmsModeOption.CUSTOM_THRESHOLD) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.settings_long_sms_to_mms_threshold_label),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    FlowRow(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(SettingsWaveV8TestTags.LONG_SMS_TO_MMS_THRESHOLD_GROUP)
                                .selectableGroup()
                                .semantics { contentDescription = thresholdGroupCd },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SettingsExperiencePreferencesStore.LONG_SMS_TO_MMS_PRESET_THRESHOLDS.forEach { threshold ->
                            SettingsSelectablePill(
                                label =
                                    pluralStringResource(
                                        R.plurals.settings_long_sms_to_mms_threshold_option,
                                        threshold,
                                        threshold,
                                    ),
                                selected = customThreshold == threshold,
                                onClick = { onSelectCustomThreshold(threshold) },
                                testTag = SettingsWaveV8TestTags.longSmsToMmsThresholdOption(threshold),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun longSmsToMmsModeLabel(mode: LongSmsToMmsModeOption): String =
    when (mode) {
        LongSmsToMmsModeOption.CARRIER_DEFAULT ->
            stringResource(R.string.settings_long_sms_to_mms_mode_carrier_default)

        LongSmsToMmsModeOption.CUSTOM_THRESHOLD ->
            stringResource(R.string.settings_long_sms_to_mms_mode_custom_threshold)

        LongSmsToMmsModeOption.ALWAYS_SMS ->
            stringResource(R.string.settings_long_sms_to_mms_mode_always_sms)
    }

@Composable
private fun longSmsToMmsModeDescription(
    mode: LongSmsToMmsModeOption,
    customThreshold: Int,
): String =
    when (mode) {
        LongSmsToMmsModeOption.CARRIER_DEFAULT ->
            stringResource(R.string.settings_long_sms_to_mms_desc_carrier_default)

        LongSmsToMmsModeOption.CUSTOM_THRESHOLD ->
            pluralStringResource(
                R.plurals.settings_long_sms_to_mms_desc_custom_threshold,
                customThreshold,
                customThreshold,
            )

        LongSmsToMmsModeOption.ALWAYS_SMS ->
            stringResource(R.string.settings_long_sms_to_mms_desc_always_sms)
    }
