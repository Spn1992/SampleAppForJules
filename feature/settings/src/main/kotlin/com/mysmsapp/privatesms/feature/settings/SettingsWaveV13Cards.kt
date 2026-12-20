package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader

object SettingsWaveV13TestTags {
    const val SMS_SEND_DELAY_CARD = "settings_sms_send_delay_card"

    fun smsSendDelayOption(option: SmsSendDelayOption): String = "settings_sms_send_delay_${option.delaySeconds}s"
}

@Composable
internal fun SettingsSmsSendDelayCard(
    selectedDelay: SmsSendDelayOption,
    onSelectDelay: (SmsSendDelayOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val groupCd = stringResource(R.string.settings_sms_send_delay_group_cd)

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveV13TestTags.SMS_SEND_DELAY_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.settings_sms_send_delay_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_sms_send_delay_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .semantics { contentDescription = groupCd },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SmsSendDelayOption.entries.forEach { option ->
                    SettingsSelectablePill(
                        label = smsSendDelayOptionLabel(option),
                        selected = option == selectedDelay,
                        onClick = { onSelectDelay(option) },
                        testTag = SettingsWaveV13TestTags.smsSendDelayOption(option),
                    )
                }
            }
            Text(
                text = smsSendDelayDescription(selectedDelay),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun smsSendDelayOptionLabel(option: SmsSendDelayOption): String =
    if (option == SmsSendDelayOption.OFF) {
        stringResource(R.string.settings_sms_send_delay_off)
    } else {
        pluralStringResource(
            R.plurals.settings_sms_send_delay_seconds_option,
            option.delaySeconds,
            option.delaySeconds,
        )
    }

@Composable
private fun smsSendDelayDescription(option: SmsSendDelayOption): String =
    if (option == SmsSendDelayOption.OFF) {
        stringResource(R.string.settings_sms_send_delay_desc_off)
    } else {
        pluralStringResource(
            R.plurals.settings_sms_send_delay_desc_seconds,
            option.delaySeconds,
            option.delaySeconds,
        )
    }
