package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Non-interactive `0.dp` sibling status node that announces [announcement] via
 * [LiveRegionMode.Polite] without attaching live-region semantics to adjacent interactive controls
 * (WCAG 2.2 SC 4.1.3 Technique ARIA22 and SC 4.1.2 Technique G135).
 */
@Composable
fun PoliteStatusAnnouncement(
    announcement: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .size(0.dp)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announcement
                },
    )
}
