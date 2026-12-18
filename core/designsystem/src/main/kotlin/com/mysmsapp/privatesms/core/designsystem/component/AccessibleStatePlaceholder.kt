package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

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
                            CircularProgressIndicator(
                                color = iconTint,
                                modifier = Modifier.size(36.dp),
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
