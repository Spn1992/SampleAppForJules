package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared wrapping chip container backed by [FlowRow] so chip groups reflow vertically
 * at 320dp width and 200% font scale without nested horizontal scrolling (WCAG 2.2 SC 1.4.10).
 *
 * Set [selectableGroup] to `true` for mutually exclusive chip groups so TalkBack announces
 * them as a single selectable group.
 */
@Composable
fun PrivateSmsChipFlowRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    selectableGroup: Boolean = false,
    content: @Composable FlowRowScope.() -> Unit,
) {
    val rowModifier =
        modifier
            .fillMaxWidth()
            .let { base -> if (selectableGroup) base.selectableGroup() else base }
    FlowRow(
        modifier = rowModifier,
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        itemVerticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
