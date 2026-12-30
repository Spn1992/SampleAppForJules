package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

/**
 * State kinds for [AccessibleStatePlaceholder], mapping loading states to
 * [LiveRegionMode.Polite] and error states to [LiveRegionMode.Assertive].
 */
enum class AccessibleStatePlaceholderKind(
    val liveRegionMode: LiveRegionMode,
) {
    Loading(LiveRegionMode.Polite),
    Error(LiveRegionMode.Assertive),
    Empty(LiveRegionMode.Polite),
}

/**
 * Shared centered loading/error placeholder enforcing [liveRegion] semantics
 * ([LiveRegionMode.Polite] for loading, [LiveRegionMode.Assertive] for errors) while
 * keeping optional action controls independently focusable outside `mergeDescendants = true`.
 *
 * Optional [containerColor], [contentColor], [secondaryContentColor], and [iconTint]
 * parameters support custom surfaces such as dark full-screen media viewers.
 */
@Composable
fun AccessibleStatePlaceholder(
    kind: AccessibleStatePlaceholderKind,
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    icon: ImageVector? = null,
    iconContentDescription: String? = null,
    containerColor: Color = Color.Transparent,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    secondaryContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconTint: Color =
        if (kind == AccessibleStatePlaceholderKind.Error) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.primary
        },
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    actionTestTag: String? = null,
    titleIsHeading: Boolean = false,
    actionContent: (@Composable () -> Unit)? = null,
) {
    val hasDefaultAction = !actionLabel.isNullOrBlank() && onActionClick != null
    val hasAnyAction = actionContent != null || hasDefaultAction

    Surface(
        modifier =
            modifier.semantics(mergeDescendants = !hasAnyAction) {
                liveRegion = kind.liveRegionMode
            },
        color = containerColor,
        contentColor = contentColor,
    ) {
        BoxWithConstraints(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(24.dp),
        ) {
            Column(
                modifier = Modifier.verticalScrollIfBounded(constraints.hasBoundedHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier =
                        if (hasAnyAction) {
                            Modifier.semantics(mergeDescendants = true) {}
                        } else {
                            Modifier
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (kind) {
                        AccessibleStatePlaceholderKind.Loading -> {
                            AccessibleProgressIndicator(
                                contentDescription =
                                    resolvePlaceholderLoadingDescription(
                                        iconContentDescription = iconContentDescription,
                                        message = message,
                                        title = title,
                                    ),
                                variant = AccessibleProgressIndicatorVariant.Circular,
                                color = iconTint,
                                modifier =
                                    Modifier
                                        .size(36.dp)
                                        .clearAndSetSemantics {},
                            )
                        }

                        AccessibleStatePlaceholderKind.Error,
                        AccessibleStatePlaceholderKind.Empty,
                        -> {
                            if (icon != null) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = iconContentDescription,
                                    tint = iconTint,
                                    modifier = Modifier.size(36.dp),
                                )
                            }
                        }
                    }

                    if (!title.isNullOrBlank()) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = contentColor,
                            textAlign = TextAlign.Center,
                            modifier =
                                if (titleIsHeading) {
                                    Modifier.semantics { heading() }
                                } else {
                                    Modifier
                                },
                        )
                    }

                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (!title.isNullOrBlank()) secondaryContentColor else contentColor,
                        textAlign = TextAlign.Center,
                    )
                }

                if (actionContent != null) {
                    actionContent()
                } else if (hasDefaultAction) {
                    val buttonModifier =
                        if (actionTestTag != null) {
                            Modifier.testTag(actionTestTag)
                        } else {
                            Modifier
                        }
                    PrivateSmsPrimaryButton(
                        onClick = onActionClick!!,
                        modifier = buttonModifier,
                    ) {
                        Text(
                            text = actionLabel!!,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.verticalScrollIfBounded(hasBoundedHeight: Boolean): Modifier =
    if (hasBoundedHeight) {
        this.verticalScroll(rememberScrollState())
    } else {
        this
    }

/**
 * Shared accessible list empty-state primitive rendering a centered icon, optional [title]
 * (with [heading] semantics by default), and centered [message] inside a
 * [LiveRegionMode.Polite] merged column.
 *
 * Optional [actionContent] is rendered outside the merged semantics column so
 * recovery buttons and follow-up cards remain independently focusable in TalkBack.
 */
@Composable
fun AccessibleListEmptyState(
    icon: ImageVector,
    title: String? = null,
    message: String,
    modifier: Modifier = Modifier,
    iconContentDescription: String? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    iconSize: Dp = 42.dp,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleIsHeading: Boolean = true,
    messageStyle: TextStyle = MaterialTheme.typography.bodySmall,
    statusModifier: Modifier = Modifier,
    actionContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.verticalScrollIfBounded(constraints.hasBoundedHeight),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier =
                    statusModifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = iconContentDescription,
                    tint = iconTint,
                    modifier = Modifier.size(iconSize),
                )
                if (!title.isNullOrBlank()) {
                    Text(
                        text = title,
                        style = titleStyle,
                        color = colors.onSurface,
                        textAlign = TextAlign.Center,
                        modifier =
                            if (titleIsHeading) {
                                Modifier.semantics { heading() }
                            } else {
                                Modifier
                            },
                    )
                }
                Text(
                    text = message,
                    style = messageStyle,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (actionContent != null) {
                Spacer(modifier = Modifier.height(4.dp))
                actionContent()
            }
        }
    }
}

/**
 * Shared accessible search empty-state card rendering a left-aligned [FontWeight.SemiBold]
 * `titleMedium` heading with [heading] semantics and a `bodyMedium` message inside a merged
 * semantics column with [liveRegionMode] ([LiveRegionMode.Polite] by default).
 *
 * Optional [actionContent] is rendered outside the merged semantics column (and without
 * `mergeDescendants = true` on the outer [Surface]) so recovery buttons remain independently
 * focusable in TalkBack while focus stays in the search input.
 */
@Suppress("LongParameterList")
@Composable
fun AccessibleSearchEmptyStateCard(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    liveRegionMode: LiveRegionMode? = LiveRegionMode.Polite,
    shape: Shape = MaterialTheme.shapes.medium,
    containerColor: Color = LocalPrivateSmsExtendedColors.current.surfaceLowest,
    border: BorderStroke? = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.cardBorder),
    actionContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Surface(
        shape = shape,
        color = containerColor,
        border = border,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier =
                    Modifier.semantics(mergeDescendants = true) {
                        if (liveRegionMode != null) {
                            liveRegion = liveRegionMode
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (actionContent != null) {
                actionContent()
            }
        }
    }
}

/**
 * Visual tone for [AccessibleInlineStatusText], mapping neutral status notes to
 * `onSurfaceVariant` and error warnings to `error`.
 */
enum class AccessibleInlineStatusTone {
    Neutral,
    Error,
    ;

    internal fun defaultColor(colorScheme: ColorScheme): Color =
        when (this) {
            Neutral -> colorScheme.onSurfaceVariant
            Error -> colorScheme.error
        }
}

/**
 * Lightweight inline status text applying [LiveRegionMode.Polite] by default for compact
 * status notes and warnings inside dialogs, sheets, pickers, and inline lists without
 * shifting focus.
 */
@Composable
fun AccessibleInlineStatusText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = Color.Unspecified,
    liveRegionMode: LiveRegionMode? = LiveRegionMode.Polite,
    tone: AccessibleInlineStatusTone = AccessibleInlineStatusTone.Neutral,
) {
    val resolvedColor =
        if (color != Color.Unspecified) {
            color
        } else {
            tone.defaultColor(MaterialTheme.colorScheme)
        }
    Text(
        text = text,
        style = style,
        color = resolvedColor,
        modifier =
            modifier.semantics {
                if (liveRegionMode != null) {
                    liveRegion = liveRegionMode
                }
            },
    )
}

/**
 * Shared compact inline empty-state block for card sections, rendering a left-aligned [title] and
 * [message] inside a non-interactive merged [LiveRegionMode.Polite] status region while keeping any
 * optional [actionContent] outside both `mergeDescendants = true` and `liveRegion` so interactive
 * controls remain independently focusable in TalkBack (WCAG 2.2 SC 4.1.3 / SC 4.1.2).
 */
@Composable
fun AccessibleInlineEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    statusModifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    textSpacing: Dp = spacing,
    titleStyle: TextStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
    messageStyle: TextStyle = MaterialTheme.typography.bodySmall,
    actionContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    if (actionContent == null) {
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    }.then(statusModifier),
            verticalArrangement = Arrangement.spacedBy(textSpacing),
        ) {
            Text(
                text = title,
                style = titleStyle,
                color = MaterialTheme.colorScheme.onSurface,
            )
            AccessibleInlineStatusText(
                text = message,
                style = messageStyle,
                liveRegionMode = null,
            )
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            Column(
                modifier =
                    statusModifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                verticalArrangement = Arrangement.spacedBy(textSpacing),
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                AccessibleInlineStatusText(
                    text = message,
                    style = messageStyle,
                    liveRegionMode = null,
                )
            }
            actionContent()
        }
    }
}

@Composable
private fun resolvePlaceholderLoadingDescription(
    iconContentDescription: String?,
    message: String,
    title: String?,
): String =
    iconContentDescription?.takeIf { it.isNotBlank() }
        ?: message.takeIf { it.isNotBlank() }
        ?: title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.state_placeholder_loading_cd)
