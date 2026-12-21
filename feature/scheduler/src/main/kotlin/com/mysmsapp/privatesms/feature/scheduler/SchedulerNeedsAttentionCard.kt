package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentTextButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleNeedsAttentionSectionKeys
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleStatusTestTags
import com.mysmsapp.privatesms.core.designsystem.component.SegmentStatusRowUiModel
import com.mysmsapp.privatesms.core.designsystem.component.scheduleSectionHeaderItem
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

internal const val RETRY_FAILED_PARTS_PROGRESS_TAG_PREFIX = "retry_failed_parts_progress_"

@Suppress("LongParameterList")
internal fun LazyListScope.schedulerNeedsAttentionSection(
    items: List<NeedsAttentionMessageCardUiModel>,
    headerTitle: String,
    keys: ScheduleNeedsAttentionSectionKeys,
    retryingScheduleUuids: Set<String>,
    onRetryFailedPartsClick: (String) -> Unit,
    onEditOrCancelClick: (String) -> Unit,
) {
    if (items.isEmpty()) return
    scheduleSectionHeaderItem(
        key = keys.headerKey,
        title = headerTitle,
    )
    items(
        items = items,
        key = { "${keys.itemKeyPrefix}${it.scheduleUuid}" },
    ) { item ->
        SchedulerNeedsAttentionCard(
            item = item,
            isRetrying = item.scheduleUuid in retryingScheduleUuids,
            onRetryFailedPartsClick = onRetryFailedPartsClick,
            onEditOrCancelClick = onEditOrCancelClick,
        )
    }
}

@Composable
internal fun SchedulerNeedsAttentionCard(
    item: NeedsAttentionMessageCardUiModel,
    isRetrying: Boolean,
    onRetryFailedPartsClick: (String) -> Unit,
    onEditOrCancelClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("${ScheduleStatusTestTags.NEEDS_ATTENTION_CARD_PREFIX}${item.scheduleUuid}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SchedulerNeedsAttentionCardHeader(
                    recipientTitle = item.recipientTitle,
                    simBadgeLabel = item.simBadgeLabel,
                )
                Text(
                    text = item.scheduleSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SchedulerNeedsAttentionSegmentsList(segments = item.segments)

            SchedulerNeedsAttentionActions(
                item = item,
                isRetrying = isRetrying,
                onRetryFailedPartsClick = onRetryFailedPartsClick,
                onEditOrCancelClick = onEditOrCancelClick,
            )
        }
    }
}

@Composable
private fun SchedulerNeedsAttentionSegmentsList(segments: List<SegmentStatusRowUiModel>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            segments.forEach { segment ->
                val isFailed = segment.state == ScheduledMessagePartState.FAILED
                val isSent = segment.state == ScheduledMessagePartState.SENT
                val lineText =
                    stringResource(
                        DesignSystemR.string.schedule_segment_status_format,
                        segment.partNumber,
                        segment.totalParts,
                        segment.statusDetail,
                    )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {
                                contentDescription = lineText
                            },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = lineText,
                        style =
                            MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isFailed) FontWeight.Medium else FontWeight.Normal,
                            ),
                        color =
                            if (isFailed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector =
                            when {
                                isSent -> Icons.Outlined.CheckCircle
                                isFailed -> Icons.Outlined.ErrorOutline
                                else -> Icons.Outlined.Schedule
                            },
                        contentDescription = null,
                        tint =
                            when {
                                isSent -> LocalPrivateSmsExtendedColors.current.accentForeground
                                isFailed -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SchedulerNeedsAttentionActions(
    item: NeedsAttentionMessageCardUiModel,
    isRetrying: Boolean,
    onRetryFailedPartsClick: (String) -> Unit,
    onEditOrCancelClick: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val localizedRetryLabel =
            when {
                isRetrying -> stringResource(R.string.scheduler_retrying_failed_parts_cta)
                item.failedPartCount == 1 -> stringResource(DesignSystemR.string.schedule_retry_one_failed_part)
                item.failedPartCount > 1 ->
                    stringResource(
                        DesignSystemR.string.schedule_retry_multiple_failed_parts_format,
                        item.failedPartCount,
                    )
                else -> stringResource(DesignSystemR.string.schedule_retry_remaining_parts)
            }
        val retryActionCd =
            stringResource(
                DesignSystemR.string.schedule_retry_action_cd_format,
                localizedRetryLabel,
                item.recipientTitle,
            )
        PrivateSmsPrimaryButton(
            onClick = { onRetryFailedPartsClick(item.scheduleUuid) },
            enabled = !isRetrying && item.failedPartCount > 0,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("${ScheduleStatusTestTags.RETRY_FAILED_PARTS_BUTTON_PREFIX}${item.scheduleUuid}")
                    .semantics {
                        contentDescription = retryActionCd
                    },
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isRetrying) {
                    CircularProgressIndicator(
                        modifier =
                            Modifier
                                .size(16.dp)
                                .testTag("$RETRY_FAILED_PARTS_PROGRESS_TAG_PREFIX${item.scheduleUuid}"),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                }
                Text(
                    text = localizedRetryLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        val editOrCancelCd =
            stringResource(
                DesignSystemR.string.schedule_edit_or_cancel_cd_format,
                item.recipientTitle,
            )
        PrivateSmsAccentTextButton(
            onClick = { onEditOrCancelClick(item.scheduleUuid) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("${ScheduleStatusTestTags.EDIT_OR_CANCEL_BUTTON_PREFIX}${item.scheduleUuid}")
                    .semantics {
                        contentDescription = editOrCancelCd
                    },
            shape = CircleShape,
        ) {
            Text(
                text = stringResource(DesignSystemR.string.schedule_edit_or_cancel_label),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun SchedulerNeedsAttentionCardHeader(
    recipientTitle: String,
    simBadgeLabel: String?,
) {
    val fontScale = LocalDensity.current.fontScale
    val trimmedSimBadge = simBadgeLabel?.trim()?.takeIf { it.isNotEmpty() }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val reflowHeader = trimmedSimBadge != null && (fontScale >= 1.5f || maxWidth < 360.dp)
        if (reflowHeader) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = recipientTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                SchedulerSimBadgePill(label = trimmedSimBadge)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = recipientTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (trimmedSimBadge != null) {
                    SchedulerSimBadgePill(label = trimmedSimBadge)
                }
            }
        }
    }
}

@Composable
internal fun SchedulerSimBadgePill(
    label: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}
