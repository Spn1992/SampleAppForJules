package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

object ScheduleStatusTestTags {
    const val EXACT_TIMING_BANNER = "exact_timing_paused_banner"
    const val ALLOW_EXACT_TIMING_BUTTON = "allow_exact_timing_button"
    const val DIRECT_BOOT_STRIP = "locked_reboot_ready_strip"
    const val NEEDS_ATTENTION_CARD_PREFIX = "needs_attention_card_"
    const val RETRY_FAILED_PARTS_BUTTON_PREFIX = "retry_failed_parts_button_"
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

    val retryButtonLabel: String
        get() =
            when {
                failedPartCount == 1 -> "Retry 1 Failed Part"
                failedPartCount > 1 -> "Retry $failedPartCount Failed Parts"
                else -> "Retry Remaining Parts"
            }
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
        shape = RoundedCornerShape(16.dp),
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
                    contentDescription = "Exact timing warning",
                    tint = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .padding(top = 2.dp)
                            .size(22.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Exact timing paused",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text =
                            "Android turned off exact alarms. Reminders and scheduled texts use " +
                                "a 10-minute battery window until you restore exact timing.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.92f),
                    )
                }
            }

            Button(
                onClick = onAllowExactTimingClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(ScheduleStatusTestTags.ALLOW_EXACT_TIMING_BUTTON)
                        .semantics {
                            contentDescription = "Allow Exact Timing in Android Alarms and reminders settings"
                        },
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text = "Allow Exact Timing",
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
    messageText: String = "Locked-reboot ready: encrypted wake times active before first unlock (zero message text exposed)",
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(ScheduleStatusTestTags.DIRECT_BOOT_STRIP)
                .semantics(mergeDescendants = true) {
                    contentDescription = messageText
                },
        shape = RoundedCornerShape(12.dp),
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
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primaryContainer,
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
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("${ScheduleStatusTestTags.NEEDS_ATTENTION_CARD_PREFIX}${item.scheduleUuid}"),
        shape = RoundedCornerShape(16.dp),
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.recipientTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!item.simBadgeLabel.isNullOrBlank()) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = item.simBadgeLabel,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
                Text(
                    text = item.scheduleSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item.segments.forEach { segment ->
                        val isFailed = segment.state == ScheduledMessagePartState.FAILED
                        val isSent = segment.state == ScheduledMessagePartState.SENT
                        val lineText = "Part ${segment.partNumber} of ${segment.totalParts}: ${segment.statusDetail}"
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
                                        isSent -> MaterialTheme.colorScheme.primaryContainer
                                        isFailed -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { onRetryFailedPartsClick(item.scheduleUuid) },
                    enabled = item.failedPartCount > 0,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("${ScheduleStatusTestTags.RETRY_FAILED_PARTS_BUTTON_PREFIX}${item.scheduleUuid}")
                            .semantics {
                                contentDescription = "${item.retryButtonLabel} for ${item.recipientTitle}"
                            },
                    shape = CircleShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = item.retryButtonLabel,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                TextButton(
                    onClick = { onEditOrCancelClick(item.scheduleUuid) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("${ScheduleStatusTestTags.EDIT_OR_CANCEL_BUTTON_PREFIX}${item.scheduleUuid}")
                            .semantics {
                                contentDescription = "Edit or cancel scheduled message for ${item.recipientTitle}"
                            },
                    shape = CircleShape,
                ) {
                    Text(
                        text = "Edit or cancel",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    )
                }
            }
        }
    }
}

enum class PrimaryBottomNavTab(
    val label: String,
) {
    MESSAGES("Messages"),
    REMINDERS("Reminders"),
    FINANCE("Finance"),
    SEARCH("Search"),
}

@Composable
fun MySmsBottomNavBar(
    selectedTab: PrimaryBottomNavTab,
    onSelectTab: (PrimaryBottomNavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrimaryBottomNavTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                Column(
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 64.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectTab(tab) }
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                selected = isSelected
                                contentDescription = "${tab.label} tab"
                            },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .background(
                                    color =
                                        if (isSelected) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerLow
                                        },
                                    shape = CircleShape,
                                ).padding(horizontal = 16.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val icon =
                            when (tab) {
                                PrimaryBottomNavTab.MESSAGES ->
                                    if (isSelected) Icons.Filled.ChatBubble else Icons.Outlined.ChatBubbleOutline
                                PrimaryBottomNavTab.REMINDERS ->
                                    if (isSelected) Icons.Filled.Notifications else Icons.Outlined.NotificationsNone
                                PrimaryBottomNavTab.FINANCE -> Icons.Outlined.AccountBalanceWallet
                                PrimaryBottomNavTab.SEARCH -> Icons.Outlined.Search
                            }
                        Icon(
                            imageVector = icon,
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
                        text = tab.label,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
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
