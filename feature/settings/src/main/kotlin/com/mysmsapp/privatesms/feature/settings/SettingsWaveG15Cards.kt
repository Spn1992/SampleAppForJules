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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import java.util.Locale

object SettingsWaveG15TestTags {
    const val INBOX_EXPERIENCE_CARD = "settings_inbox_experience_card"
    const val SHOW_IPHONE_REACTIONS_SWITCH = "settings_show_iphone_reactions_switch"
    const val UNANSWERED_NUDGES_SWITCH = "settings_unanswered_nudges_switch"

    fun inboxPreviewDensityOption(option: InboxPreviewLineDensityOption): String =
        "settings_inbox_preview_density_${option.name.lowercase(Locale.ROOT)}"
}

@Composable
internal fun SettingsInboxExperienceCard(
    selectedPreviewDensity: InboxPreviewLineDensityOption,
    showIphoneReactionsAsEmoji: Boolean,
    unansweredNudgesEnabled: Boolean,
    onSelectPreviewDensity: (InboxPreviewLineDensityOption) -> Unit,
    onToggleShowIphoneReactionsAsEmoji: (Boolean) -> Unit,
    onToggleUnansweredNudges: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val previewDensityGroupCd = stringResource(R.string.settings_inbox_preview_density_group_cd)

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveG15TestTags.INBOX_EXPERIENCE_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionHeader(
                    title = stringResource(R.string.settings_inbox_experience_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_inbox_experience_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.settings_inbox_preview_density_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_inbox_preview_density_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup()
                            .semantics { contentDescription = previewDensityGroupCd },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    InboxPreviewLineDensityOption.entries.forEach { option ->
                        val label =
                            when (option) {
                                InboxPreviewLineDensityOption.COMPACT ->
                                    stringResource(R.string.settings_inbox_preview_density_compact)
                                InboxPreviewLineDensityOption.BALANCED ->
                                    stringResource(R.string.settings_inbox_preview_density_balanced)
                                InboxPreviewLineDensityOption.COMFORTABLE ->
                                    stringResource(R.string.settings_inbox_preview_density_comfortable)
                            }
                        SettingsSelectablePill(
                            label = label,
                            selected = option == selectedPreviewDensity,
                            onClick = { onSelectPreviewDensity(option) },
                            testTag = SettingsWaveG15TestTags.inboxPreviewDensityOption(option),
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SettingsToggleRow(
                title = stringResource(R.string.settings_iphone_reactions_title),
                subtitle = stringResource(R.string.settings_iphone_reactions_subtitle),
                checked = showIphoneReactionsAsEmoji,
                onCheckedChange = onToggleShowIphoneReactionsAsEmoji,
                modifier = Modifier.testTag(SettingsWaveG15TestTags.SHOW_IPHONE_REACTIONS_SWITCH),
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SettingsToggleRow(
                title = stringResource(R.string.settings_unanswered_nudges_title),
                subtitle = stringResource(R.string.settings_unanswered_nudges_subtitle),
                checked = unansweredNudgesEnabled,
                onCheckedChange = onToggleUnansweredNudges,
                modifier = Modifier.testTag(SettingsWaveG15TestTags.UNANSWERED_NUDGES_SWITCH),
            )
        }
    }
}
