package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp

enum class AccessibleProgressIndicatorVariant {
    Linear,
    Circular,
}

/**
 * Shared accessible progress indicator wrapping Material 3 [LinearProgressIndicator] and
 * [CircularProgressIndicator] with [LiveRegionMode.Polite] semantics and a required
 * non-blank [contentDescription] (WCAG 2.2 SC 4.1.3).
 *
 * Optional [color] and [trackColor] allow callers (such as dark media viewers) to supply
 * custom high-contrast foreground and track colors.
 */
@Composable
fun AccessibleProgressIndicator(
    contentDescription: String,
    modifier: Modifier = Modifier,
    variant: AccessibleProgressIndicatorVariant = AccessibleProgressIndicatorVariant.Linear,
    progress: (() -> Float)? = null,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
    strokeWidth: Dp = ProgressIndicatorDefaults.CircularStrokeWidth,
) {
    require(contentDescription.isNotBlank()) {
        "AccessibleProgressIndicator requires a non-blank contentDescription."
    }

    val semanticModifier =
        modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            this.contentDescription = contentDescription
        }

    when (variant) {
        AccessibleProgressIndicatorVariant.Linear -> {
            val resolvedColor = if (color == Color.Unspecified) ProgressIndicatorDefaults.linearColor else color
            val resolvedTrackColor =
                if (trackColor == Color.Unspecified) ProgressIndicatorDefaults.linearTrackColor else trackColor
            if (progress != null) {
                LinearProgressIndicator(
                    progress = progress,
                    modifier = semanticModifier,
                    color = resolvedColor,
                    trackColor = resolvedTrackColor,
                )
            } else {
                LinearProgressIndicator(
                    modifier = semanticModifier,
                    color = resolvedColor,
                    trackColor = resolvedTrackColor,
                )
            }
        }

        AccessibleProgressIndicatorVariant.Circular -> {
            val resolvedColor = if (color == Color.Unspecified) ProgressIndicatorDefaults.circularColor else color
            val resolvedTrackColor =
                when {
                    trackColor != Color.Unspecified -> trackColor
                    progress != null -> ProgressIndicatorDefaults.circularDeterminateTrackColor
                    else -> ProgressIndicatorDefaults.circularIndeterminateTrackColor
                }
            if (progress != null) {
                CircularProgressIndicator(
                    progress = progress,
                    modifier = semanticModifier,
                    color = resolvedColor,
                    strokeWidth = strokeWidth,
                    trackColor = resolvedTrackColor,
                )
            } else {
                CircularProgressIndicator(
                    modifier = semanticModifier,
                    color = resolvedColor,
                    strokeWidth = strokeWidth,
                    trackColor = resolvedTrackColor,
                )
            }
        }
    }
}
