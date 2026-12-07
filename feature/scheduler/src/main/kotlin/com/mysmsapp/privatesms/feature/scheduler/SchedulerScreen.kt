package com.mysmsapp.privatesms.feature.scheduler

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.ScheduledSmsPartItem
import com.mysmsapp.privatesms.core.model.ScheduledSmsWithParts

@Composable
fun SchedulerScreen(
    scheduledMessages: List<ScheduledSmsWithParts>,
    canScheduleExactAlarms: Boolean,
    reviewingMessage: ScheduledSmsWithParts?,
    onSelectMessageForReview: (ScheduledSmsWithParts) -> Unit,
    onConfirmRetryFailedParts: (String) -> Unit,
    onKeepPausedInQueue: () -> Unit,
    onNavigateBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color(0xFFFBF9F4),
            topBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (onNavigateBack != null) {
                            IconButton(
                                onClick = onNavigateBack,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("scheduler_back_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Navigate back",
                                    tint = Color(0xFF1B1C19),
                                )
                            }
                        }
                        Text(
                            text = "Scheduled SMS",
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF1B1C19),
                            modifier = Modifier.semantics { heading() },
                        )
                        OfflinePrivateBadge()
                    }
                }
            },
        ) { innerPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!canScheduleExactAlarms) {
                    item(key = "exact_alarm_warning") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFFFFDAD5),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("scheduler_exact_alarm_banner")
                                .semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Schedule,
                                    contentDescription = null,
                                    tint = Color(0xFF910809),
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = "Exact alarms off: standard scheduled SMS may shift by up to 10 min",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF410001),
                                )
                            }
                        }
                    }
                }

                if (scheduledMessages.isEmpty()) {
                    item(key = "empty_queue") {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "No scheduled messages in queue",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color(0xFF1B1C19),
                                )
                                Text(
                                    text = "Scheduled texts stay encrypted on-device and pause for your confirmation if the phone restarts past their window.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF3F4947),
                                )
                            }
                        }
                    }
                } else {
                    items(scheduledMessages, key = { it.scheduleUuid }) { item ->
                        ScheduledSmsQueueCard(
                            item = item,
                            onClick = { onSelectMessageForReview(item) },
                        )
                    }
                }

                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }

        if (reviewingMessage != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF1B1C19).copy(alpha = 0.35f))
                    .clickable(
                        onClickLabel = "Dismiss review sheet",
                        onClick = onKeepPausedInQueue,
                    ),
            )
            ScheduledMessageReviewSheet(
                item = reviewingMessage,
                onConfirmRetryFailedParts = { onConfirmRetryFailedParts(reviewingMessage.scheduleUuid) },
                onKeepPausedInQueue = onKeepPausedInQueue,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun ScheduledSmsQueueCard(
    item: ScheduledSmsWithParts,
    onClick: () -> Unit,
) {
    val isInteractive = item.state == ScheduledMessageState.NEEDS_ATTENTION ||
        item.state == ScheduledMessageState.FAILED
    val (badgeBg, badgeFg, badgeText) = when (item.state) {
        ScheduledMessageState.NEEDS_ATTENTION -> Triple(
            Color(0xFFFFDAD5),
            Color(0xFF910809),
            "Needs attention",
        )
        ScheduledMessageState.FAILED -> Triple(
            Color(0xFFFFDAD6),
            Color(0xFF93000A),
            "Failed",
        )
        ScheduledMessageState.SENT -> Triple(
            Color(0xFFD2E7E3),
            Color(0xFF005048),
            "Sent",
        )
        ScheduledMessageState.SENDING -> Triple(
            Color(0xFFD2E7E3),
            Color(0xFF005048),
            "Sending",
        )
        ScheduledMessageState.SCHEDULED -> Triple(
            Color(0xFFEAE8E3),
            Color(0xFF3F4947),
            "Scheduled",
        )
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color.White,
        border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .testTag("scheduled_sms_item_${item.scheduleUuid}")
            .then(
                if (isInteractive) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClickLabel = "Review paused scheduled SMS to ${item.recipientDisplayName}",
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFFD2E7E3),
                        modifier = Modifier.size(38.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Sms,
                                contentDescription = null,
                                tint = Color(0xFF00433C),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "${item.recipientDisplayName} (${item.recipientAddress}) · ${item.simLabel}",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFF1B1C19),
                        )
                        Text(
                            text = "${item.formattedScheduledTime} · ${item.sentPartsCount} of ${item.totalParts} parts sent",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF3F4947),
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = badgeBg,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelMedium,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            if (isInteractive) {
                Text(
                    text = "Tap to inspect per-part status and retry only unsent segments.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF0F5C53),
                )
            }
        }
    }
}

@Composable
fun ScheduledMessageReviewSheet(
    item: ScheduledSmsWithParts,
    onConfirmRetryFailedParts: () -> Unit,
    onKeepPausedInQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sentCount = item.sentPartsCount
    val totalCount = item.totalParts
    val unsentCount = item.unsentPartsCount
    val primaryActionLabel = when {
        sentCount > 0 && unsentCount == 1 -> "Send Remaining Part"
        sentCount > 0 && unsentCount > 1 -> "Send Remaining $unsentCount Parts"
        else -> "Confirm & Send Unsent SMS"
    }

    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = Color.White,
        shadowElevation = 16.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag(SchedulerDestination.REVIEW_SHEET_TAG)
            .semantics {
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(32.dp)
                    .height(4.dp)
                    .background(Color(0xFFBEC9C6), RoundedCornerShape(50))
                    .align(Alignment.CenterHorizontally),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Review scheduled SMS segments",
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color(0xFF1B1C19),
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = buildReviewSheetSubtitle(item),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF3F4947),
                )
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFFF5F3EE),
                border = BorderStroke(1.dp, Color(0xFFBEC9C6).copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "${item.recipientDisplayName} (${item.recipientAddress}) · ${item.simLabel}",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFF1B1C19),
                    )

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color(0xFFD2E7E3),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = Color(0xFF005048),
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "$sentCount of $totalCount parts already sent",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF005048),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item.parts.forEach { part ->
                            SegmentLedgerRow(part = part)
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onConfirmRetryFailedParts,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF0F5C53),
                        contentColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SchedulerDestination.CONFIRM_RETRY_BUTTON_TAG)
                        .semantics {
                            contentDescription = "$primaryActionLabel for ${item.recipientDisplayName}"
                        },
                ) {
                    Text(
                        text = primaryActionLabel,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                TextButton(
                    onClick = onKeepPausedInQueue,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = Color(0xFF00433C),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SchedulerDestination.KEEP_PAUSED_BUTTON_TAG),
                ) {
                    Text(
                        text = "Keep Paused in Queue",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun SegmentLedgerRow(part: ScheduledSmsPartItem) {
    val oneBased = part.partIndex + 1
    val (icon, tint, label) = when (part.state) {
        ScheduledMessagePartState.SENT -> Triple(
            Icons.Filled.CheckCircle,
            Color(0xFF005048),
            "Part $oneBased: Sent (preserved — will not resend)",
        )
        ScheduledMessagePartState.FAILED -> Triple(
            Icons.Filled.ErrorOutline,
            Color(0xFFBA1A1A),
            "Part $oneBased: Failed — queued for retry",
        )
        ScheduledMessagePartState.DISPATCHED_TO_RADIO -> Triple(
            Icons.Outlined.Schedule,
            Color(0xFF0F5C53),
            "Part $oneBased: Dispatched to cellular radio",
        )
        ScheduledMessagePartState.QUEUED -> Triple(
            Icons.Outlined.Schedule,
            Color(0xFF3F4947),
            "Part $oneBased: Queued — awaiting confirmation",
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.testTag("segment_row_${part.partIndex}"),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF3F4947),
        )
    }
}

private fun buildReviewSheetSubtitle(item: ScheduledSmsWithParts): String {
    val sent = item.sentPartsCount
    val failedOneBased = item.firstUnsentOneBasedPartNumber
    return when {
        sent > 0 && failedOneBased != null ->
            "Transmission paused on Part $failedOneBased. Sent parts stay locked so confirming retries only unsent segments."
        else ->
            "Held in Needs attention so overdue messages never send silently without your confirmation."
    }
}
