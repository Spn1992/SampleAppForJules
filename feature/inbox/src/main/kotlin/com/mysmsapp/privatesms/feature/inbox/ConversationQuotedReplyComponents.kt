package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val SWIPE_REPLY_THRESHOLD = 56.dp
private val SWIPE_REPLY_MAX_DRAG = 84.dp

/**
 * Wraps a message bubble row with a horizontal swipe-to-reply gesture that snaps back with a
 * spring animation and triggers light haptic feedback once the reply threshold is crossed.
 *
 * Inbound bubbles swipe right; outbound bubbles swipe left.
 */
@Composable
internal fun SwipeToReplyBubbleContainer(
    messageId: String,
    isOutbound: Boolean,
    enabled: Boolean,
    onSwipeReply: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnSwipeReply by rememberUpdatedState(onSwipeReply)
    val thresholdPx = remember(density) { with(density) { SWIPE_REPLY_THRESHOLD.toPx() } }
    val maxDragPx = remember(density) { with(density) { SWIPE_REPLY_MAX_DRAG.toPx() } }
    val offsetX = remember(messageId) { Animatable(0f) }
    var hasTriggeredHaptic by remember(messageId) { mutableStateOf(false) }

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .pointerInput(messageId, isOutbound, enabled, thresholdPx, maxDragPx) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { hasTriggeredHaptic = false },
                        onHorizontalDrag = { _, dragAmount ->
                            val nextOffset =
                                if (isOutbound) {
                                    (offsetX.value + dragAmount).coerceIn(-maxDragPx, 0f)
                                } else {
                                    (offsetX.value + dragAmount).coerceIn(0f, maxDragPx)
                                }
                            if (!hasTriggeredHaptic && abs(nextOffset) >= thresholdPx) {
                                hasTriggeredHaptic = true
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            scope.launch { offsetX.snapTo(nextOffset) }
                        },
                        onDragEnd = {
                            val reachedThreshold = abs(offsetX.value) >= thresholdPx
                            hasTriggeredHaptic = false
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec =
                                        spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                )
                            }
                            if (reachedThreshold) {
                                currentOnSwipeReply()
                            }
                        },
                        onDragCancel = {
                            hasTriggeredHaptic = false
                            scope.launch {
                                offsetX.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                                )
                            }
                        },
                    )
                },
    ) {
        SwipeReplyIndicator(
            offsetX = offsetX,
            thresholdPx = thresholdPx,
            modifier = Modifier.align(if (isOutbound) Alignment.CenterEnd else Alignment.CenterStart),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) },
        ) {
            content()
        }
    }
}

@Composable
private fun SwipeReplyIndicator(
    offsetX: Animatable<Float, *>,
    thresholdPx: Float,
    modifier: Modifier = Modifier,
) {
    val showIndicator by remember(offsetX, thresholdPx) {
        derivedStateOf { thresholdPx > 0f && abs(offsetX.value) / thresholdPx > 0.05f }
    }
    if (!showIndicator) return

    val reachedThreshold by remember(offsetX, thresholdPx) {
        derivedStateOf { thresholdPx > 0f && abs(offsetX.value) >= thresholdPx }
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (reachedThreshold) colors.primaryContainer else colors.surfaceContainerHighest,
        shape = CircleShape,
        modifier =
            modifier
                .padding(horizontal = 8.dp)
                .size(32.dp)
                .graphicsLayer {
                    alpha =
                        if (thresholdPx > 0f) {
                            (abs(offsetX.value) / thresholdPx).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Reply,
                contentDescription = null,
                tint = if (reachedThreshold) colors.onPrimaryContainer else colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Dismissible quoted-reply preview banner displayed inside [ConversationReplyExtrasSection]
 * above the reply input bar.
 */
@Composable
internal fun QuotedReplyPreviewBanner(
    target: QuotedReplyTarget,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val headerText = stringResource(R.string.inbox_quote_replying_to_format, target.senderLabel)
    val dismissCd = stringResource(R.string.inbox_quote_dismiss_cd)

    Surface(
        color = colors.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("conversation_quoted_reply_banner"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(colors.primary),
            )
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = headerText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = target.previewText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("conversation_quoted_reply_dismiss_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = dismissCd,
                    tint = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Inset quote card rendered inside an incoming or outgoing message bubble when its body starts
 * with a formatted inline quote prefix.
 */
@Composable
internal fun QuotedMessageCard(
    messageId: String,
    quotedText: String,
    isOutbound: Boolean,
    contentColor: Color,
    chatFontScale: Float,
    onJumpToOriginal: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val containerColor =
        if (isOutbound) {
            contentColor.copy(alpha = 0.10f)
        } else {
            colors.surfaceContainerLowest.copy(alpha = 0.85f)
        }
    val accentColor = if (isOutbound) contentColor else colors.primary
    val quoteTextColor = if (isOutbound) contentColor else colors.onSurfaceVariant
    val cardDescription =
        if (onJumpToOriginal != null) {
            stringResource(R.string.inbox_quote_jump_to_original_cd, quotedText)
        } else {
            stringResource(R.string.inbox_quote_card_cd, quotedText)
        }
    val interactionModifier =
        if (onJumpToOriginal != null) {
            Modifier
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .clickable(
                    role = Role.Button,
                    onClick = onJumpToOriginal,
                )
        } else {
            Modifier
        }

    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.small,
        modifier =
            modifier
                .fillMaxWidth()
                .then(interactionModifier)
                .semantics(mergeDescendants = true) {
                    contentDescription = cardDescription
                }.testTag("quoted_message_card_$messageId"),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(accentColor),
            )
            val baseStyle = MaterialTheme.typography.bodySmall
            Text(
                text = quotedText,
                style =
                    baseStyle.copy(
                        fontSize = baseStyle.fontSize * chatFontScale,
                        lineHeight = 18.sp * chatFontScale,
                    ),
                color = quoteTextColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
