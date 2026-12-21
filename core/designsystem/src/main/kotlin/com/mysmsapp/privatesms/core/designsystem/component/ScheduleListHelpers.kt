package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState

/**
 * Shared preview fixtures for schedule-related screens (`:feature:reminders` and `:feature:scheduler`).
 */
object SchedulePreviewFixtures {
    fun threePartHindiNeedsAttentionMessage(): NeedsAttentionMessageCardUiModel =
        NeedsAttentionMessageCardUiModel(
            scheduleUuid = "11111111-2222-4333-8444-555555555555",
            recipientTitle = "Maa (+91 98201 44120)",
            simBadgeLabel = "Airtel SIM 1",
            scheduleSubtitle = "Today, 6:00 AM · Hindi (3 SMS parts)",
            segments =
                listOf(
                    SegmentStatusRowUiModel(
                        partNumber = 1,
                        totalParts = 3,
                        state = ScheduledMessagePartState.SENT,
                        statusDetail = "Sent at 6:00 AM",
                    ),
                    SegmentStatusRowUiModel(
                        partNumber = 2,
                        totalParts = 3,
                        state = ScheduledMessagePartState.SENT,
                        statusDetail = "Sent at 6:00 AM",
                    ),
                    SegmentStatusRowUiModel(
                        partNumber = 3,
                        totalParts = 3,
                        state = ScheduledMessagePartState.FAILED,
                        statusDetail = "Failed (No mobile service)",
                    ),
                ),
        )
}

/**
 * Parameterized `LazyColumn` keys for [scheduleNeedsAttentionSection].
 */
data class ScheduleNeedsAttentionSectionKeys(
    val headerKey: Any,
    val itemKeyPrefix: String,
)

/**
 * Shared muted section header used in schedule `LazyColumn` feeds with TalkBack heading semantics.
 */
@Composable
fun ScheduleSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    SectionHeader(
        title = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 2.dp),
    )
}

/**
 * Shared empty-state card used in `:feature:reminders` and `:feature:scheduler`.
 */
@Composable
fun ScheduleEmptyStateCard(
    title: String,
    body: String,
    cardTestTag: String,
    modifier: Modifier = Modifier,
    titleIsHeading: Boolean = false,
    actionContent: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(cardTestTag)
                .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            ),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (titleIsHeading) {
                SectionHeader(
                    title = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionContent != null) {
                actionContent()
            }
        }
    }
}

fun LazyListScope.scheduleStatusBanners(
    canScheduleExactAlarms: Boolean,
    isDirectBootReady: Boolean,
    exactAlarmBannerKey: Any,
    directBootStripKey: Any,
    onAllowExactTimingClick: () -> Unit,
) {
    if (!canScheduleExactAlarms) {
        item(key = exactAlarmBannerKey) {
            ExactTimingPausedBanner(
                onAllowExactTimingClick = onAllowExactTimingClick,
            )
        }
    }

    if (isDirectBootReady) {
        item(key = directBootStripKey) {
            LockedRebootReadyStrip()
        }
    }
}

fun LazyListScope.scheduleSectionHeaderItem(
    key: Any,
    title: String,
) {
    item(key = key) {
        ScheduleSectionHeader(title = title)
    }
}

@Suppress("LongParameterList")
fun LazyListScope.scheduleNeedsAttentionSection(
    items: List<NeedsAttentionMessageCardUiModel>,
    headerTitle: String,
    keys: ScheduleNeedsAttentionSectionKeys,
    onRetryFailedPartsClick: (String) -> Unit,
    onEditOrCancelClick: (String) -> Unit,
    retryingScheduleUuids: Set<String> = emptySet(),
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
        PerSegmentNeedsAttentionCard(
            item = item,
            onRetryFailedPartsClick = onRetryFailedPartsClick,
            onEditOrCancelClick = onEditOrCancelClick,
            isRetrying = item.scheduleUuid in retryingScheduleUuids,
        )
    }
}

fun LazyListScope.scheduleEmptyStateItem(
    key: Any,
    title: String,
    body: String,
    cardTestTag: String,
    titleIsHeading: Boolean = false,
) {
    item(key = key) {
        ScheduleEmptyStateCard(
            title = title,
            body = body,
            cardTestTag = cardTestTag,
            titleIsHeading = titleIsHeading,
        )
    }
}
