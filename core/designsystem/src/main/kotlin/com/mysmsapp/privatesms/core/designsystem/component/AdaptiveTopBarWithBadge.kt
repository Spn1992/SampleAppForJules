package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Shared top bar with a back navigation control, semantic [heading] title, and trailing badge
 * slot. Renders in a horizontal [Row] with [Arrangement.SpaceBetween] on wide viewports and
 * switches to a wrapping [FlowRow] when `fontScale >= 1.5f` or `maxWidth < 360.dp`, matching
 * [GuidedStepTopBar] for WCAG 2.2 SC 1.4.4 (Resize Text) and SC 1.4.10 (Reflow).
 */
@Composable
fun AdaptiveTopBarWithBadge(
    title: String,
    onNavigateBack: (() -> Unit)?,
    badge: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    backIcon: ImageVector = Icons.AutoMirrored.Filled.ArrowBack,
    backContentDescription: String = stringResource(R.string.screen_top_bar_back_cd),
    backIconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    backButtonTestTag: String? = null,
    titleStyle: TextStyle = MaterialTheme.typography.titleLarge,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    titleTestTag: String? = null,
    minWidthForInline: Dp = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH,
    maxFontScaleForInline: Float = AdaptiveLayoutDefaults.REFLOW_FONT_SCALE,
) {
    val fontScale = LocalDensity.current.fontScale
    val titleModifier =
        if (titleTestTag != null) {
            Modifier
                .testTag(titleTestTag)
                .semantics { heading() }
        } else {
            Modifier.semantics { heading() }
        }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val reflowTopBar =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = minWidthForInline,
                maxFontScaleForInline = maxFontScaleForInline,
            )
        if (reflowTopBar) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (onNavigateBack != null) {
                    AdaptiveTopBarBackButton(
                        onClick = onNavigateBack,
                        icon = backIcon,
                        contentDescription = backContentDescription,
                        tint = backIconTint,
                        testTag = backButtonTestTag,
                    )
                }
                Text(
                    text = title,
                    modifier = titleModifier,
                    style = titleStyle,
                    color = titleColor,
                )
                badge()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onNavigateBack != null) {
                        AdaptiveTopBarBackButton(
                            onClick = onNavigateBack,
                            icon = backIcon,
                            contentDescription = backContentDescription,
                            tint = backIconTint,
                            testTag = backButtonTestTag,
                        )
                    }
                    Text(
                        text = title,
                        modifier = titleModifier,
                        style = titleStyle,
                        color = titleColor,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                badge()
            }
        }
    }
}

@Composable
private fun AdaptiveTopBarBackButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    testTag: String?,
) {
    val buttonModifier =
        if (testTag != null) {
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag(testTag)
        } else {
            Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        }
    IconButton(
        onClick = onClick,
        modifier = buttonModifier,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
        )
    }
}
