package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

/**
 * Shared top bar for Android Compose screens that enforces programmatic heading semantics
 * (`Modifier.semantics { heading() }`) on its rendered screen title for WCAG 2.2 SC 1.3.1
 * (Info and Relationships) and SC 2.4.6 (Headings and Labels).
 *
 * Subtitles, leading controls, and trailing actions are intentionally not marked as headings.
 */
@Composable
fun ScreenTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleContent: (@Composable () -> Unit)? = null,
    onNavigateBack: (() -> Unit)? = null,
    backIcon: ImageVector = Icons.AutoMirrored.Filled.ArrowBack,
    backContentDescription: String = stringResource(R.string.screen_top_bar_back_cd),
    backButtonTestTag: String? = null,
    leadingContent: (@Composable RowScope.() -> Unit)? = null,
    leadingSpacing: Dp = 4.dp,
    trailingActions: (@Composable RowScope.() -> Unit)? = null,
    trailingActionsSpacing: Dp = 0.dp,
    titleStyle: TextStyle = MaterialTheme.typography.headlineSmall,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    titleMaxLines: Int = Int.MAX_VALUE,
    titleOverflow: TextOverflow = TextOverflow.Clip,
    titleTestTag: String? = null,
    subtitleStyle: TextStyle = MaterialTheme.typography.bodySmall,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    subtitleMaxLines: Int = Int.MAX_VALUE,
    subtitleOverflow: TextOverflow = TextOverflow.Clip,
    subtitleTestTag: String? = null,
    titleSubtitleSpacing: Dp = 0.dp,
    onTitleClick: (() -> Unit)? = null,
    titleClickLabel: String? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val hasLeading = leadingContent != null || onNavigateBack != null
        if (leadingContent != null) {
            leadingContent()
        } else if (onNavigateBack != null) {
            val buttonModifier =
                if (backButtonTestTag != null) {
                    Modifier
                        .size(48.dp)
                        .testTag(backButtonTestTag)
                } else {
                    Modifier.size(48.dp)
                }
            IconButton(
                onClick = onNavigateBack,
                modifier = buttonModifier,
            ) {
                Icon(
                    imageVector = backIcon,
                    contentDescription = backContentDescription,
                    tint = titleColor,
                )
            }
        }

        if (hasLeading && leadingSpacing > 0.dp) {
            Spacer(modifier = Modifier.width(leadingSpacing))
        }

        ScreenTopBarHeader(
            title = title,
            subtitle = subtitle,
            subtitleContent = subtitleContent,
            titleStyle = titleStyle,
            titleColor = titleColor,
            titleMaxLines = titleMaxLines,
            titleOverflow = titleOverflow,
            titleTestTag = titleTestTag,
            subtitleStyle = subtitleStyle,
            subtitleColor = subtitleColor,
            subtitleMaxLines = subtitleMaxLines,
            subtitleOverflow = subtitleOverflow,
            subtitleTestTag = subtitleTestTag,
            titleSubtitleSpacing = titleSubtitleSpacing,
            onTitleClick = onTitleClick,
            titleClickLabel = titleClickLabel,
            modifier = Modifier.weight(1f),
        )

        if (trailingActions != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(trailingActionsSpacing),
                content = trailingActions,
            )
        }
    }
}

@Composable
private fun ScreenTopBarHeader(
    title: String,
    subtitle: String?,
    subtitleContent: (@Composable () -> Unit)?,
    titleStyle: TextStyle,
    titleColor: Color,
    titleMaxLines: Int,
    titleOverflow: TextOverflow,
    titleTestTag: String?,
    subtitleStyle: TextStyle,
    subtitleColor: Color,
    subtitleMaxLines: Int,
    subtitleOverflow: TextOverflow,
    subtitleTestTag: String?,
    titleSubtitleSpacing: Dp,
    onTitleClick: (() -> Unit)?,
    titleClickLabel: String?,
    modifier: Modifier = Modifier,
) {
    val unifiedClickableHeader = onTitleClick != null && subtitleContent == null
    val headerColumnModifier =
        if (unifiedClickableHeader) {
            modifier
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .clickable(
                    role = Role.Button,
                    onClickLabel = titleClickLabel,
                    onClick = onTitleClick,
                )
        } else {
            modifier
        }
    val headerVerticalArrangement =
        if (unifiedClickableHeader) {
            Arrangement.spacedBy(titleSubtitleSpacing, Alignment.CenterVertically)
        } else {
            Arrangement.spacedBy(titleSubtitleSpacing)
        }

    Column(
        modifier = headerColumnModifier,
        verticalArrangement = headerVerticalArrangement,
    ) {
        val baseTitleModifier =
            if (titleTestTag != null) {
                Modifier
                    .testTag(titleTestTag)
                    .semantics { heading() }
            } else {
                Modifier.semantics { heading() }
            }
        val titleModifier =
            if (onTitleClick != null && subtitleContent != null) {
                baseTitleModifier
                    .clip(MaterialTheme.shapes.extraSmall)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = titleClickLabel,
                        onClick = onTitleClick,
                    ).minimumInteractiveComponentSize()
            } else {
                baseTitleModifier
            }
        Text(
            text = title,
            style = titleStyle,
            color = titleColor,
            maxLines = titleMaxLines,
            overflow = titleOverflow,
            modifier = titleModifier,
        )
        if (subtitleContent != null) {
            subtitleContent()
        } else if (subtitle != null) {
            val subtitleModifier =
                if (subtitleTestTag != null) {
                    Modifier.testTag(subtitleTestTag)
                } else {
                    Modifier
                }
            Text(
                text = subtitle,
                style = subtitleStyle,
                color = subtitleColor,
                maxLines = subtitleMaxLines,
                overflow = subtitleOverflow,
                modifier = subtitleModifier,
            )
        }
    }
}
