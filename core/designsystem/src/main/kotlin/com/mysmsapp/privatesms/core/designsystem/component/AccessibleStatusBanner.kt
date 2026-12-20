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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
) {
    val bannerColors = colorsFor(severity)
    val hasTitle = !title.isNullOrBlank()
    val bannerShape =
        if (severity == AccessibleStatusBannerSeverity.SecurityAlert) {
            MaterialTheme.shapes.large
        } else {
            MaterialTheme.shapes.medium
        }
    val hasActions = actionsContent != null
    val fontScale = LocalDensity.current.fontScale

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = !hasActions) {
                    if (liveRegionMode != null) {
                        liveRegion = liveRegionMode
                    }
                },
        shape = bannerShape,
        color = bannerColors.containerColor,
        border = bannerColors.border,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackTrailing = trailingContent != null && (fontScale >= 1.5f || maxWidth < 300.dp)
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(
                    modifier =
                        if (hasActions) {
                            Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {}
                        } else {
                            Modifier.fillMaxWidth()
                        },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AccessibleStatusBannerBody(
                        title = title,
                        message = message,
                        bannerColors = bannerColors,
                        leadingIcon = leadingIcon,
                        leadingIconContentDescription = leadingIconContentDescription,
                        trailingContent = trailingContent,
                        stackTrailing = stackTrailing,
                    )

                    if (progressContent != null) {
                        progressContent()
                    }
                }

                if (actionsContent != null) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                        content = { actionsContent() },
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun AccessibleStatusBannerBody(
    title: String?,
    message: String,
    bannerColors: AccessibleStatusBannerColors,
    leadingIcon: ImageVector?,
    leadingIconContentDescription: String?,
    trailingContent: (@Composable () -> Unit)?,
    stackTrailing: Boolean,
) {
    val hasTitle = !title.isNullOrBlank()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = if (hasTitle) Alignment.Top else Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = leadingIconContentDescription,
                tint = bannerColors.iconTint,
                modifier =
                    Modifier
                        .size(if (hasTitle) 22.dp else 18.dp)
                        .padding(top = if (hasTitle) 1.dp else 0.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (hasTitle) {
                Text(
                    text = title.orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    color = bannerColors.contentColor,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = bannerColors.contentColor,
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
