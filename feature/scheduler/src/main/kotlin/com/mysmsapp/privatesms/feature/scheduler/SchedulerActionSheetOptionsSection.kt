package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendAskBeforeSendingRow
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceEndSelector
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendRecurrenceOption
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.RecurrenceRuleParser
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot

private data class ActionSheetRowPalette(
    val containerColor: Color,
    val borderColor: Color,
    val iconTint: Color,
    val titleColor: Color,
    val subtitleColor: Color,
)

private fun resolveActionSheetRowPalette(
    tone: ActionSheetRowTone,
    colors: ColorScheme,
    extendedColors: PrivateSmsExtendedColors,
): ActionSheetRowPalette =
    when (tone) {
        ActionSheetRowTone.Primary ->
            ActionSheetRowPalette(
                containerColor = colors.primaryContainer,
                borderColor = colors.primary,
                iconTint = colors.onPrimaryContainer,
                titleColor = colors.onPrimaryContainer,
                subtitleColor = colors.onPrimaryContainer.copy(alpha = 0.90f),
            )
        ActionSheetRowTone.Secondary ->
            ActionSheetRowPalette(
                containerColor = colors.surfaceContainerLow,
                borderColor = extendedColors.controlBorder,
                iconTint = colors.onSurfaceVariant,
                titleColor = colors.onSurface,
                subtitleColor = colors.onSurfaceVariant,
            )
        ActionSheetRowTone.Destructive ->
            ActionSheetRowPalette(
                containerColor = colors.errorContainer.copy(alpha = 0.45f),
                borderColor = extendedColors.destructiveControlBorder,
                iconTint = colors.error,
                titleColor = colors.error,
                subtitleColor = colors.onErrorContainer,
            )
    }

@Composable
internal fun ActionSheetRowCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    testTag: String,
    tone: ActionSheetRowTone,
    onClick: () -> Unit,
) {
    val palette =
        resolveActionSheetRowPalette(
            tone = tone,
            colors = MaterialTheme.colorScheme,
            extendedColors = LocalPrivateSmsExtendedColors.current,
        )
    val rowCd = stringResource(R.string.scheduler_content_description_pair_format, title, subtitle)

    PrivateSmsInteractiveRowSurface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = palette.containerColor,
        border = BorderStroke(1.dp, palette.borderColor),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .testTag(testTag)
                .semantics(mergeDescendants = true) {
                    contentDescription = rowCd
                },
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.iconTint,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.titleColor,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.subtitleColor,
                )
            }
        }
    }
}

@Composable
internal fun resolveOptionsDisclosureSummary(
    availableSims: List<ActiveSimSlot>,
    selectedSubId: Int?,
    fallbackSimLabel: String?,
    selectedOption: ScheduleSendRecurrenceOption,
    selectedRecurrenceEndEpochMillis: Long?,
    selectedRecurrenceMaxOccurrences: Int?,
    baseRepeatLabel: String,
    askBeforeSending: Boolean = false,
): String {
    val repeatSummary =
        when {
            selectedOption == ScheduleSendRecurrenceOption.NEVER -> baseRepeatLabel
            selectedRecurrenceMaxOccurrences != null && selectedRecurrenceMaxOccurrences > 0 ->
                stringResource(
                    R.string.scheduler_sheet_edit_options_repeat_max_format,
                    baseRepeatLabel,
                    selectedRecurrenceMaxOccurrences,
                )
            selectedRecurrenceEndEpochMillis != null && selectedRecurrenceEndEpochMillis > 0L ->
                stringResource(
                    R.string.scheduler_sheet_edit_options_repeat_end_format,
                    baseRepeatLabel,
                    ScheduleSendTimeCalculator.formatDateOnly(selectedRecurrenceEndEpochMillis),
                )
            else -> baseRepeatLabel
        }
    val withAskSummary =
        if (askBeforeSending) {
            stringResource(
                R.string.scheduler_sheet_edit_options_summary_pair_format,
                repeatSummary,
                stringResource(R.string.scheduler_sheet_edit_options_ask_before_sending),
            )
        } else {
            repeatSummary
        }
    if (availableSims.isEmpty()) return withAskSummary
    val simSummary =
        selectedSubId?.let { id ->
            availableSims.firstOrNull { it.subscriptionId == id }?.chipLabel ?: fallbackSimLabel
        } ?: stringResource(R.string.scheduler_edit_default_sim)
    return stringResource(R.string.scheduler_sheet_edit_options_summary_pair_format, simSummary, withAskSummary)
}

@Composable
@Suppress("LongParameterList")
internal fun SchedulerOptionsDisclosureSection(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    availableSims: List<ActiveSimSlot>,
    selectedSubId: Int?,
    fallbackSimLabel: String?,
    selectedRecurrenceRule: String?,
    selectedRecurrenceEndEpochMillis: Long?,
    selectedRecurrenceMaxOccurrences: Int?,
    onSelectRecurrenceEndEpochMillis: (Long?) -> Unit,
    onSelectRecurrenceMaxOccurrences: (Int?) -> Unit,
    effectiveEpochMillis: Long,
    simSelectorContent: @Composable () -> Unit,
    recurrenceSelectorContent: @Composable () -> Unit,
    baseRepeatLabel: String,
    askBeforeSending: Boolean = false,
    onAskBeforeSendingChange: (Boolean) -> Unit = {},
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val normalizedRule = RecurrenceRuleParser.normalize(selectedRecurrenceRule)
    val selectedOption = ScheduleSendRecurrenceOption.fromRule(normalizedRule)
    val summaryText =
        resolveOptionsDisclosureSummary(
            availableSims = availableSims,
            selectedSubId = selectedSubId,
            fallbackSimLabel = fallbackSimLabel,
            selectedOption = selectedOption,
            selectedRecurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
            selectedRecurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
            baseRepeatLabel = baseRepeatLabel,
            askBeforeSending = askBeforeSending,
        )
    val disclosureTitle =
        stringResource(
            if (availableSims.isNotEmpty()) {
                R.string.scheduler_sheet_edit_options_title
            } else {
                R.string.scheduler_sheet_edit_repeat_options_title
            },
        )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            onClick = onToggleExpanded,
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, extendedColors.controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.Button }
                    .disclosureState(expanded = expanded)
                    .testTag(ScheduledMessageActionSheetTestTags.OPTIONS_DISCLOSURE_TOGGLE),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = disclosureTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(ScheduledMessageActionSheetTestTags.OPTIONS_DISCLOSURE_SUMMARY),
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (expanded) {
            if (availableSims.isNotEmpty()) {
                simSelectorContent()
            }
            recurrenceSelectorContent()
            if (normalizedRule != null) {
                ScheduleSendRecurrenceEndSelector(
                    recurrenceEndEpochMillis = selectedRecurrenceEndEpochMillis,
                    recurrenceMaxOccurrences = selectedRecurrenceMaxOccurrences,
                    onSelectRecurrenceEndEpochMillis = onSelectRecurrenceEndEpochMillis,
                    onSelectRecurrenceMaxOccurrences = onSelectRecurrenceMaxOccurrences,
                    referenceEpochMillis = effectiveEpochMillis,
                )
            }
            ScheduleSendAskBeforeSendingRow(
                checked = askBeforeSending,
                onCheckedChange = onAskBeforeSendingChange,
            )
        }
    }
}
