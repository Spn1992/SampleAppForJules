package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Shared accessible bulk-selection bar for list-management screens.
 *
 * Renders a [MaterialTheme.colorScheme.secondaryContainer] [Surface] with
 * [MaterialTheme.shapes.medium], `12.dp` inner padding, a [LiveRegionMode.Polite]
 * selection count header, `>= 48.dp` Select All and Clear [TextButton] controls
 * that reflow cleanly at large font scales, and a [FlowRowScope] slot for
 * screen-specific bulk action buttons.
 */
@Composable
fun PrivateSmsBulkSelectionBar(
    selectedCountText: String,
    selectAllLabel: String,
    clearSelectionLabel: String,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier,
    barTestTag: String? = null,
    selectedCountTestTag: String? = null,
    selectAllTestTag: String? = null,
    clearSelectionTestTag: String? = null,
    actions: @Composable FlowRowScope.() -> Unit,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .let { base -> if (barTestTag != null) base.testTag(barTestTag) else base },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = selectedCountText,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier =
                        Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .let { base ->
                                if (selectedCountTestTag != null) base.testTag(selectedCountTestTag) else base
                            },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = onSelectAll,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .let { base ->
                                    if (selectAllTestTag != null) base.testTag(selectAllTestTag) else base
                                },
                    ) {
                        Text(text = selectAllLabel)
                    }
                    TextButton(
                        onClick = onClearSelection,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .let { base ->
                                    if (clearSelectionTestTag != null) base.testTag(clearSelectionTestTag) else base
                                },
                    ) {
                        Text(text = clearSelectionLabel)
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = actions,
            )
        }
    }
}
