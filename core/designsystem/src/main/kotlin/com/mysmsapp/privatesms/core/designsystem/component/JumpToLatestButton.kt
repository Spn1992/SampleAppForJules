package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.delay

const val JUMP_TO_LATEST_BADGE_MAX_COUNT = 999
const val JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS = 1_500L

private val JUMP_TO_LATEST_BUTTON_SIZE = 48.dp
private val JUMP_TO_LATEST_BADGE_MIN_SIZE = 20.dp
private val JUMP_TO_LATEST_BADGE_OFFSET_Y = (-8).dp

/**
 * Formats the numeric unread badge label for [JumpToLatestButton], capping counts above
 * [JUMP_TO_LATEST_BADGE_MAX_COUNT] at `999+`.
 */
fun formatJumpToLatestBadgeCount(unreadCount: Int): String =
    if (unreadCount > JUMP_TO_LATEST_BADGE_MAX_COUNT) {
        "$JUMP_TO_LATEST_BADGE_MAX_COUNT+"
    } else {
        unreadCount.toString()
    }

/**
 * Shared floating jump-to-latest button for conversation viewports.
 *
 * Preserves a `48.dp` circular [Surface] touch target with [Role.Button] semantics and overlays a
 * high-contrast `primary`/`onPrimary` unread counter badge when [unreadCount] is positive. The
 * badge text is hidden from accessibility traversal via [clearAndSetSemantics] so TalkBack
 * announces only the combined [contentDescription] on the button.
 *
 * A non-interactive `0.dp` [PoliteStatusAnnouncement] sibling announces unread message arrivals
 * via `LiveRegionMode.Polite` when [visible] is `true` and [unreadCount] increases, throttling
 * rapid bursts and clearing silently when unread messages clear or the button hides.
 */
@Suppress("LongParameterList")
@Composable
fun JumpToLatestButton(
    unreadCount: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    buttonTestTag: String? = null,
    badgeTestTag: String? = null,
    visible: Boolean = true,
    unreadAnnouncement: String? = null,
    statusAnnouncementTestTag: String? = null,
    announcementThrottleMs: Long = JUMP_TO_LATEST_ANNOUNCEMENT_THROTTLE_MS,
) {
    val resolvedAnnouncement =
        if (unreadCount > 0) {
            unreadAnnouncement
                ?: pluralStringResource(
                    id = R.plurals.jump_to_latest_unread_announcement,
                    count = unreadCount,
                    unreadCount,
                )
        } else {
            ""
        }
    val announcedText =
        rememberJumpToLatestUnreadAnnouncement(
            visible = visible,
            unreadCount = unreadCount,
            resolvedAnnouncement = resolvedAnnouncement,
            throttleMs = announcementThrottleMs,
        )
    val statusModifier =
        if (statusAnnouncementTestTag != null) {
            Modifier.testTag(statusAnnouncementTestTag)
        } else {
            Modifier
        }

    Box(
        modifier = if (visible) modifier else Modifier,
        contentAlignment = Alignment.Center,
    ) {
        PoliteStatusAnnouncement(
            announcement = announcedText,
            modifier = statusModifier,
        )

        if (visible) {
            val colors = MaterialTheme.colorScheme
            val extended = LocalPrivateSmsExtendedColors.current
            val surfaceModifier =
                Modifier
                    .sizeIn(minWidth = JUMP_TO_LATEST_BUTTON_SIZE, minHeight = JUMP_TO_LATEST_BUTTON_SIZE)
                    .semantics {
                        role = Role.Button
                        this.contentDescription = contentDescription
                    }.let { base ->
                        if (buttonTestTag != null) base.testTag(buttonTestTag) else base
                    }

            Surface(
                onClick = onClick,
                shape = CircleShape,
                color = colors.surfaceContainerHigh,
                contentColor = colors.onSurface,
                border = BorderStroke(1.dp, extended.controlBorder),
                shadowElevation = 4.dp,
                modifier = surfaceModifier,
            ) {
                Box(
                    modifier = Modifier.size(JUMP_TO_LATEST_BUTTON_SIZE),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.onSurface,
                    )
                }
            }

            if (unreadCount > 0) {
                JumpToLatestUnreadBadge(
                    unreadCount = unreadCount,
                    badgeTestTag = badgeTestTag,
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .offset(y = JUMP_TO_LATEST_BADGE_OFFSET_Y),
                )
            }
        }
    }
}

@Composable
private fun rememberJumpToLatestUnreadAnnouncement(
    visible: Boolean,
    unreadCount: Int,
    resolvedAnnouncement: String,
    throttleMs: Long,
): String {
    var announcedText by remember { mutableStateOf("") }
    var lastAnnouncedCount by remember { mutableIntStateOf(0) }
    var cooldownActive by remember { mutableStateOf(false) }
    var cooldownGeneration by remember { mutableIntStateOf(0) }
    val latestVisible by rememberUpdatedState(visible)
    val latestUnreadCount by rememberUpdatedState(unreadCount)
    val latestResolvedAnnouncement by rememberUpdatedState(resolvedAnnouncement)

    LaunchedEffect(visible, unreadCount) {
        if (!visible || unreadCount <= 0) {
            announcedText = ""
            lastAnnouncedCount = 0
            cooldownActive = false
            return@LaunchedEffect
        }
        if (unreadCount > lastAnnouncedCount && !cooldownActive) {
            announcedText = latestResolvedAnnouncement
            lastAnnouncedCount = unreadCount
            if (throttleMs > 0L) {
                cooldownActive = true
                cooldownGeneration += 1
            }
        }
    }

    LaunchedEffect(cooldownGeneration, cooldownActive) {
        if (!cooldownActive) return@LaunchedEffect
        delay(throttleMs)
        if (!latestVisible || latestUnreadCount <= 0) {
            announcedText = ""
            lastAnnouncedCount = 0
            cooldownActive = false
        } else if (latestUnreadCount > lastAnnouncedCount) {
            announcedText = latestResolvedAnnouncement
            lastAnnouncedCount = latestUnreadCount
            cooldownGeneration += 1
        } else {
            cooldownActive = false
        }
    }

    return announcedText
}

@Composable
private fun JumpToLatestUnreadBadge(
    unreadCount: Int,
    badgeTestTag: String?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val badgeModifier =
        modifier
            .defaultMinSize(
                minWidth = JUMP_TO_LATEST_BADGE_MIN_SIZE,
                minHeight = JUMP_TO_LATEST_BADGE_MIN_SIZE,
            ).let { base ->
                if (badgeTestTag != null) base.testTag(badgeTestTag) else base
            }.clearAndSetSemantics {}

    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = colors.primary,
        contentColor = colors.onPrimary,
        shadowElevation = 2.dp,
        modifier = badgeModifier,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = formatJumpToLatestBadgeCount(unreadCount),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
