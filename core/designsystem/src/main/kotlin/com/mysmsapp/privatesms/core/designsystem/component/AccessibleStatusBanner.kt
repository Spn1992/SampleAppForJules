package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Severity levels for [AccessibleStatusBanner], mapping directly to WCAG 2.2 SC 4.1.3
 * live-region politeness modes and contrast-safe Material 3 color tokens.
 */
enum class AccessibleStatusBannerSeverity(
    val liveRegionMode: LiveRegionMode,
) {
    Info(LiveRegionMode.Polite),
    Progress(LiveRegionMode.Polite),
    Warning(LiveRegionMode.Polite),
    Error(LiveRegionMode.Assertive),
    SecurityAlert(LiveRegionMode.Assertive),
}

private data class AccessibleStatusBannerColors(
    val containerColor: Color,
    val contentColor: Color,
    val iconTint: Color,
    val border: BorderStroke?,
)

@Composable
private fun colorsFor(severity: AccessibleStatusBannerSeverity): AccessibleStatusBannerColors {
    val scheme = MaterialTheme.colorScheme
    return when (severity) {
        AccessibleStatusBannerSeverity.Info ->
            AccessibleStatusBannerColors(
                containerColor = scheme.secondaryContainer,
                contentColor = scheme.onSecondaryContainer,
                iconTint = scheme.onSecondaryContainer,
                border = null,
            )

        AccessibleStatusBannerSeverity.Progress ->
            AccessibleStatusBannerColors(
                containerColor = scheme.surfaceContainer,
                contentColor = scheme.onSurfaceVariant,
                iconTint = scheme.primary,
                border = null,
            )

        AccessibleStatusBannerSeverity.Warning ->
            AccessibleStatusBannerColors(
                containerColor = scheme.errorContainer,
                contentColor = scheme.onErrorContainer,
                iconTint = scheme.error,
                border = null,
            )

        AccessibleStatusBannerSeverity.Error ->
            AccessibleStatusBannerColors(
                containerColor = scheme.errorContainer,
                contentColor = scheme.onErrorContainer,
                iconTint = scheme.error,
                border = null,
            )

        AccessibleStatusBannerSeverity.SecurityAlert ->
            AccessibleStatusBannerColors(
                containerColor = scheme.errorContainer,
                contentColor = scheme.onErrorContainer,
                iconTint = scheme.error,
                border = BorderStroke(1.dp, scheme.error),
            )
    }
}

/**
 * Shared accessible status and alert banner enforcing Compose [liveRegion] semantics with
 * merged descendants so TalkBack automatically announces updates without moving focus.
 *
 * When [actionsContent] is provided or [trailingContent] is isolated
 * ([hasInteractiveTrailingContent] defaults to `trailingContent != null`), [liveRegion] and
 * `mergeDescendants = true` attach only to the status-text body container so interactive controls
 * remain independently focusable outside the live region (WCAG 2.2 SC 4.1.3 & SC 1.3.1).
 * Callers passing a purely decorative/non-interactive badge in [trailingContent] may explicitly
 * set `hasInteractiveTrailingContent = false` to merge it with the status announcement.
 */
@Suppress("LongParameterList")
@Composable
fun AccessibleStatusBanner(
    message: String,
    severity: AccessibleStatusBannerSeverity,
    modifier: Modifier = Modifier,
    title: String? = null,
    leadingIcon: ImageVector? = null,
    leadingIconContentDescription: String? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    progressContent: (@Composable () -> Unit)? = null,
    actionsContent: (@Composable RowScope.() -> Unit)? = null,
    liveRegionMode: LiveRegionMode? = severity.liveRegionMode,
    statusTextModifier: Modifier = Modifier,
    statusTextTestTag: String? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
    iconTint: Color? = null,
    shape: Shape? = null,
    border: BorderStroke? = null,
    leadingIconTestTag: String? = null,
    actionsHorizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    hasInteractiveTrailingContent: Boolean = trailingContent != null,
    titleTextStyle: TextStyle? = null,
    messageTextStyle: TextStyle? = null,
) {
    val bannerColors =
        resolveBannerColors(
            severity = severity,
            containerColor = containerColor,
            contentColor = contentColor,
            iconTint = iconTint,
            border = border,
        )
    val bannerShape = resolveBannerShape(severity = severity, shape = shape)
    val isolateTrailingContent = trailingContent != null && hasInteractiveTrailingContent
    val hasInteractiveSlots = actionsContent != null || isolateTrailingContent
    val fontScale = LocalDensity.current.fontScale
    val resolvedStatusTextModifier = statusTextModifier.withOptionalTestTag(statusTextTestTag)
    val bodyLiveRegionModifier =
        if (hasInteractiveSlots) {
            resolvedStatusTextModifier.withMergedLiveRegion(liveRegionMode)
        } else {
            resolvedStatusTextModifier
        }
    val surfaceModifier =
        if (hasInteractiveSlots) {
            modifier.fillMaxWidth()
        } else {
            modifier.fillMaxWidth().withMergedLiveRegion(liveRegionMode)
        }

    Surface(
        modifier = surfaceModifier,
        shape = bannerShape,
        color = bannerColors.containerColor,
        border = bannerColors.border,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackTrailing = trailingContent != null && (fontScale >= 1.5f || maxWidth <= 320.dp)
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(
                    modifier =
                        if (isolateTrailingContent) {
                            Modifier.fillMaxWidth()
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .then(bodyLiveRegionModifier)
                        },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AccessibleStatusBannerBody(
                        title = title,
                        message = message,
                        bannerColors = bannerColors,
                        leadingIcon = leadingIcon,
                        leadingIconContentDescription = leadingIconContentDescription,
                        leadingIconTestTag = leadingIconTestTag,
                        trailingContent = trailingContent,
                        stackTrailing = stackTrailing,
                        interactiveTrailingStatusModifier =
                            bodyLiveRegionModifier.takeIf { isolateTrailingContent },
                        titleTextStyle = titleTextStyle,
                        messageTextStyle = messageTextStyle,
                    )

                    progressContent?.invoke()
                }

                if (actionsContent != null) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = actionsHorizontalArrangement,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                        content = { actionsContent() },
                    )
                }
            }
        }
    }
}

private fun Modifier.withOptionalTestTag(tag: String?): Modifier =
    if (tag != null) {
        testTag(tag)
    } else {
        this
    }

private fun Modifier.withMergedLiveRegion(liveRegionMode: LiveRegionMode?): Modifier =
    semantics(mergeDescendants = true) {
        if (liveRegionMode != null) {
            liveRegion = liveRegionMode
        }
    }

/**
 * Shared recoverable error banner wrapping [AccessibleStatusBanner] with
 * [AccessibleStatusBannerSeverity.Error], an optional bold Retry action, and a Dismiss action,
 * enforcing 48.dp x 48.dp minimum touch targets on both buttons.
 */
@Suppress("LongParameterList")
@Composable
fun RetryDismissErrorBanner(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    retryLabel: String,
    dismissLabel: String,
    modifier: Modifier = Modifier,
    bannerTestTag: String? = null,
    retryButtonTestTag: String? = null,
    dismissButtonTestTag: String? = null,
) {
    val bannerModifier =
        if (bannerTestTag != null) {
            modifier.testTag(bannerTestTag)
        } else {
            modifier
        }
    AccessibleStatusBanner(
        message = message,
        severity = AccessibleStatusBannerSeverity.Error,
        modifier = bannerModifier,
        actionsContent = {
            if (canRetry) {
                val retryModifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .let { base ->
                            if (retryButtonTestTag != null) {
                                base.testTag(retryButtonTestTag)
                            } else {
                                base
                            }
                        }
                TextButton(
                    onClick = onRetry,
                    modifier = retryModifier,
                ) {
                    Text(
                        text = retryLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
            val dismissModifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .let { base ->
                        if (dismissButtonTestTag != null) {
                            base.testTag(dismissButtonTestTag)
                        } else {
                            base
                        }
                    }
            TextButton(
                onClick = onDismiss,
                modifier = dismissModifier,
            ) {
                Text(
                    text = dismissLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        },
    )
}

@Suppress("LongParameterList")
@Composable
private fun AccessibleStatusBannerBody(
    title: String?,
    message: String,
    bannerColors: AccessibleStatusBannerColors,
    leadingIcon: ImageVector?,
    leadingIconContentDescription: String?,
    leadingIconTestTag: String?,
    trailingContent: (@Composable () -> Unit)?,
    stackTrailing: Boolean,
    interactiveTrailingStatusModifier: Modifier? = null,
    titleTextStyle: TextStyle? = null,
    messageTextStyle: TextStyle? = null,
) {
    val hasTitle = !title.isNullOrBlank()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = if (hasTitle) Alignment.Top else Alignment.CenterVertically,
    ) {
        if (interactiveTrailingStatusModifier != null) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .then(interactiveTrailingStatusModifier),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = if (hasTitle) Alignment.Top else Alignment.CenterVertically,
            ) {
                AccessibleStatusBannerTextContent(
                    title = title,
                    message = message,
                    hasTitle = hasTitle,
                    bannerColors = bannerColors,
                    leadingIcon = leadingIcon,
                    leadingIconContentDescription = leadingIconContentDescription,
                    leadingIconTestTag = leadingIconTestTag,
                    titleTextStyle = titleTextStyle,
                    messageTextStyle = messageTextStyle,
                )
            }
        } else {
            AccessibleStatusBannerTextContent(
                title = title,
                message = message,
                hasTitle = hasTitle,
                bannerColors = bannerColors,
                leadingIcon = leadingIcon,
                leadingIconContentDescription = leadingIconContentDescription,
                leadingIconTestTag = leadingIconTestTag,
                titleTextStyle = titleTextStyle,
                messageTextStyle = messageTextStyle,
            )
        }

        if (trailingContent != null && !stackTrailing) {
            trailingContent()
        }
    }

    if (trailingContent != null && stackTrailing) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            trailingContent()
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun RowScope.AccessibleStatusBannerTextContent(
    title: String?,
    message: String,
    hasTitle: Boolean,
    bannerColors: AccessibleStatusBannerColors,
    leadingIcon: ImageVector?,
    leadingIconContentDescription: String?,
    leadingIconTestTag: String?,
    titleTextStyle: TextStyle? = null,
    messageTextStyle: TextStyle? = null,
) {
    if (leadingIcon != null) {
        Icon(
            imageVector = leadingIcon,
            contentDescription = leadingIconContentDescription,
            tint = bannerColors.iconTint,
            modifier =
                Modifier
                    .size(if (hasTitle) 22.dp else 18.dp)
                    .padding(top = if (hasTitle) 1.dp else 0.dp)
                    .withOptionalTestTag(leadingIconTestTag),
        )
    }

    Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (hasTitle) {
            Text(
                text = title.orEmpty(),
                style = titleTextStyle ?: MaterialTheme.typography.titleSmall,
                color = bannerColors.contentColor,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = message,
            style = messageTextStyle ?: MaterialTheme.typography.bodySmall,
            color = bannerColors.contentColor,
        )
    }
}

@Composable
private fun resolveBannerColors(
    severity: AccessibleStatusBannerSeverity,
    containerColor: Color?,
    contentColor: Color?,
    iconTint: Color?,
    border: BorderStroke?,
): AccessibleStatusBannerColors {
    val defaultColors = colorsFor(severity)
    return defaultColors.copy(
        containerColor = containerColor ?: defaultColors.containerColor,
        contentColor = contentColor ?: defaultColors.contentColor,
        iconTint = iconTint ?: defaultColors.iconTint,
        border = border ?: defaultColors.border,
    )
}

@Composable
private fun resolveBannerShape(
    severity: AccessibleStatusBannerSeverity,
    shape: Shape?,
): Shape =
    shape
        ?: if (severity == AccessibleStatusBannerSeverity.SecurityAlert) {
            MaterialTheme.shapes.large
        } else {
            MaterialTheme.shapes.medium
        }
