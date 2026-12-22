package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared adaptive footer action row backed by [FlowRow] with end-aligned horizontal spacing,
 * vertical wrap spacing, and a 48dp minimum target height so dialog and sheet footer buttons
 * reflow cleanly on narrow 320dp screens and at 200% font scale (WCAG 2.2 SC 1.4.4 & SC 1.4.10).
 */
@Composable
fun AdaptiveActionRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        itemVerticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
