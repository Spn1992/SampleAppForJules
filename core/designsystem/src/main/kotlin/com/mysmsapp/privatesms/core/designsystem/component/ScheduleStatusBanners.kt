package com.mysmsapp.privatesms.core.designsystem.component

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

object ScheduleStatusTestTags {
    const val EXACT_TIMING_BANNER = "exact_timing_paused_banner"
    const val ALLOW_EXACT_TIMING_BUTTON = "allow_exact_timing_button"
    const val DIRECT_BOOT_STRIP = "locked_reboot_ready_strip"
    const val NEEDS_ATTENTION_CARD_PREFIX = "needs_attention_card_"
    const val RETRY_FAILED_PARTS_BUTTON_PREFIX = "retry_failed_parts_button_"
    const val RETRY_FAILED_PARTS_PROGRESS_TAG_PREFIX = "retry_failed_parts_progress_"
    const val EDIT_OR_CANCEL_BUTTON_PREFIX = "edit_or_cancel_button_"
}

data class SegmentStatusRowUiModel(
    val partNumber: Int,
    val totalParts: Int,
    val state: ScheduledMessagePartState,
    val statusDetail: String,
)

data class NeedsAttentionMessageCardUiModel(
    val scheduleUuid: String,
    val recipientTitle: String,
    val simBadgeLabel: String?,
    val scheduleSubtitle: String,
    val segments: List<SegmentStatusRowUiModel>,
) {
    val failedPartCount: Int
        get() = segments.count { it.state == ScheduledMessagePartState.FAILED }
}

/**
 * Inline warning banner shown on `reminders` and `messages/scheduler` whenever
 * `AlarmManager.canScheduleExactAlarms()` is revoked or denied on Android 12–15+.
 *
 * Matches approved Stitch mockup (`1cb61b2633d94232adf242f3ee809dce`).
 */
@Composable
fun ExactTimingPausedBanner(
    onAllowExactTimingClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(ScheduleStatusTestTags.EXACT_TIMING_BANNER)
                .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .padding(top = 2.dp)
                            .size(22.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.schedule_exact_timing_paused_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.schedule_exact_timing_paused_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.92f),
                    )
                }
            }

            val allowExactTimingCd = stringResource(R.string.schedule_allow_exact_timing_cd)
            PrivateSmsPrimaryButton(
                onClick = onAllowExactTimingClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ScheduleStatusTestTags.ALLOW_EXACT_TIMING_BUTTON)
                        .semantics {
                            contentDescription = allowExactTimingCd
                        },
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text = stringResource(R.string.schedule_allow_exact_timing_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/**
 * Direct Boot privacy-safe readiness strip confirming Tink-encrypted wake times are armed in
 * device-protected storage without exposing any message text, phone numbers, or PNRs.
 */
@Composable
fun LockedRebootReadyStrip(
    modifier: Modifier = Modifier,
    messageText: String = stringResource(R.string.schedule_locked_reboot_ready_default),
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(ScheduleStatusTestTags.DIRECT_BOOT_STRIP)
                .semantics(mergeDescendants = true) {
                    contentDescription = messageText
                    liveRegion = LiveRegionMode.Polite
                },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrivateSmsAccentIcon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = messageText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Per-segment `Needs attention` scheduled SMS card matching the Stitch mockup
 * (`Part 1 of 3: Sent at 6:00 AM`, `Part 3 of 3: Failed (No mobile service)`, `Retry 1 Failed Part`).
 */
@Composable
fun PerSegmentNeedsAttentionCard(
    item: NeedsAttentionMessageCardUiModel,
    onRetryFailedPartsClick: (String) -> Unit,
    onEditOrCancelClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    isRetrying: Boolean = false,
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
                NeedsAttentionCardHeader(
                    recipientTitle = item.recipientTitle,
                    simBadgeLabel = item.simBadgeLabel,
                )
                Text(
                    text = item.scheduleSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item.segments.forEach { segment ->
                        val isFailed = segment.state == ScheduledMessagePartState.FAILED
                        val isSent = segment.state == ScheduledMessagePartState.SENT
                        val lineText =
                            stringResource(
                                R.string.schedule_segment_status_format,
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

            NeedsAttentionActions(
                item = item,
                isRetrying = isRetrying,
                onRetryFailedPartsClick = onRetryFailedPartsClick,
                onEditOrCancelClick = onEditOrCancelClick,
            )
        }
    }
}

@Composable
private fun NeedsAttentionActions(
    item: NeedsAttentionMessageCardUiModel,
    isRetrying: Boolean,
    onRetryFailedPartsClick: (String) -> Unit,
    onEditOrCancelClick: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val localizedRetryLabel =
            when {
                isRetrying -> stringResource(R.string.schedule_retrying_failed_parts_cta)
                item.failedPartCount == 1 -> stringResource(R.string.schedule_retry_one_failed_part)
                item.failedPartCount > 1 ->
                    stringResource(R.string.schedule_retry_multiple_failed_parts_format, item.failedPartCount)
                else -> stringResource(R.string.schedule_retry_remaining_parts)
            }
        val retryActionCd =
            stringResource(
                R.string.schedule_retry_action_cd_format,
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
                    val progressTag =
                        "${ScheduleStatusTestTags.RETRY_FAILED_PARTS_PROGRESS_TAG_PREFIX}${item.scheduleUuid}"
                    Box(
                        modifier =
                            Modifier
                                .size(16.dp)
                                .semantics(mergeDescendants = true) {
                                    testTag = progressTag
                                },
                    ) {
                        AccessibleProgressIndicator(
                            contentDescription = localizedRetryLabel,
                            variant = AccessibleProgressIndicatorVariant.Circular,
                            modifier =
                                Modifier
                                    .size(16.dp)
                                    .clearAndSetSemantics {},
                            strokeWidth = 2.dp,
                            color = LocalContentColor.current,
                        )
                    }
                }
                Text(
                    text = localizedRetryLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        val editOrCancelCd =
            stringResource(
                R.string.schedule_edit_or_cancel_cd_format,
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
                text = stringResource(R.string.schedule_edit_or_cancel_label),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

enum class PrimaryBottomNavTab(
    val label: String,
    @StringRes val labelRes: Int,
) {
    MESSAGES("Messages", R.string.bottom_nav_messages),
    REMINDERS("Reminders", R.string.bottom_nav_reminders),
    FINANCE("Finance", R.string.bottom_nav_finance),
    SEARCH("Search", R.string.bottom_nav_search),
}

@Composable
fun MySmsBottomNavBar(
    selectedTab: PrimaryBottomNavTab,
    onSelectTab: (PrimaryBottomNavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .selectableGroup(),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrimaryBottomNavTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                Column(
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 64.dp, minHeight = 48.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .selectable(
                                selected = isSelected,
                                role = Role.Tab,
                                onClick = { onSelectTab(tab) },
                            ).testTag("nav_tab_${tab.name}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    val pillModifier =
                        Modifier
                            .background(
                                color =
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                shape = CircleShape,
                            ).let { base ->
                                if (isSelected) {
                                    base.border(
                                        width = 1.dp,
                                        color = extended.activeNavIndicatorBorder,
                                        shape = CircleShape,
                                    )
                                } else {
                                    base
                                }
                            }.padding(horizontal = 16.dp, vertical = 4.dp)
                    Box(
                        modifier = pillModifier,
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = bottomNavTabIcon(tab = tab, isSelected = isSelected),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint =
                                if (isSelected) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                    Text(
                        text = stringResource(tab.labelRes),
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            ),
                        color =
                            if (isSelected) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun NeedsAttentionCardHeader(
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
                SimBadgePill(label = trimmedSimBadge)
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
                    SimBadgePill(label = trimmedSimBadge)
                }
            }
        }
    }
}

@Composable
fun SimBadgePill(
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

private fun bottomNavTabIcon(
    tab: PrimaryBottomNavTab,
    isSelected: Boolean,
) = when (tab) {
    PrimaryBottomNavTab.MESSAGES ->
        if (isSelected) Icons.Filled.ChatBubble else Icons.Outlined.ChatBubbleOutline
    PrimaryBottomNavTab.REMINDERS ->
        if (isSelected) Icons.Filled.Notifications else Icons.Outlined.NotificationsNone
    PrimaryBottomNavTab.FINANCE ->
        if (isSelected) Icons.Filled.AccountBalanceWallet else Icons.Outlined.AccountBalanceWallet
    PrimaryBottomNavTab.SEARCH -> Icons.Outlined.Search
}
