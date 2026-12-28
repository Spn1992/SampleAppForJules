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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

const val JUMP_TO_LATEST_BADGE_MAX_COUNT = 999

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
 */
@Composable
fun JumpToLatestButton(
    unreadCount: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    buttonTestTag: String? = null,
    badgeTestTag: String? = null,
) {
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

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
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
            val badgeModifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = JUMP_TO_LATEST_BADGE_OFFSET_Y)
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
    }
}
