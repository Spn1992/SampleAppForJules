package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R

object ExportMatchCountBannerTestTags {
    const val LOADING = "export_match_count_loading"
    const val ZERO_MATCH = "export_match_count_zero_notice"
    const val MATCH_COUNT = "export_match_count_preview"
}

/**
 * Shared accessible export match-count status banner for backup and chat export dialogs.
 *
 * Enforces WCAG 2.2 SC 4.1.3 (Status Messages), SC 1.1.1 (Non-text Content), and SC 1.3.1
 * (Info and Relationships) across all three active states:
 * - Counting: single polite live-region [Row] with merged descendants and a decorative spinner
 *   ([Modifier.decorativeSemantics]) so TalkBack announces [countingText] once without nested
 *   live regions.
 * - Zero matches: delegates to [AccessibleStatusBanner] with
 *   [AccessibleStatusBannerSeverity.Warning] and a decorative warning icon so [zeroMatchText]
 *   merges into a single polite live region.
 * - Positive match count: renders [matchCountText] (or the default pluralized match count) with
 *   [LiveRegionMode.Polite].
 */
@Suppress("LongParameterList")
@Composable
fun ExportMatchCountBanner(
    matchedMessageCount: Int?,
    isCountingMatches: Boolean,
    modifier: Modifier = Modifier,
    countingText: String = stringResource(R.string.export_match_count_counting),
    zeroMatchText: String = stringResource(R.string.export_match_count_zero_notice),
    matchCountText: String? = null,
    loadingTestTag: String? = ExportMatchCountBannerTestTags.LOADING,
    zeroMatchTestTag: String? = ExportMatchCountBannerTestTags.ZERO_MATCH,
    matchCountTestTag: String? = ExportMatchCountBannerTestTags.MATCH_COUNT,
) {
    if (!isCountingMatches && matchedMessageCount == null) {
        return
    }
    val colors = MaterialTheme.colorScheme
    when {
        isCountingMatches -> {
            Row(
                modifier =
                    modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        }.optionalTestTag(loadingTestTag),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccessibleProgressIndicator(
                    contentDescription = countingText,
                    variant = AccessibleProgressIndicatorVariant.Circular,
                    modifier =
                        Modifier
                            .size(16.dp)
                            .decorativeSemantics(),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = countingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        matchedMessageCount == 0 -> {
            AccessibleStatusBanner(
                message = zeroMatchText,
                severity = AccessibleStatusBannerSeverity.Warning,
                leadingIcon = Icons.Outlined.WarningAmber,
                leadingIconContentDescription = null,
                modifier = modifier.optionalTestTag(zeroMatchTestTag),
            )
        }

        matchedMessageCount != null && matchedMessageCount > 0 -> {
            val resolvedMatchCountText =
                matchCountText
                    ?: pluralStringResource(
                        R.plurals.export_match_count_matches,
                        matchedMessageCount,
                        matchedMessageCount,
                    )
            Text(
                text = resolvedMatchCountText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier =
                    modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .optionalTestTag(matchCountTestTag),
            )
        }
    }
}

private fun Modifier.optionalTestTag(tag: String?): Modifier =
    if (tag != null) {
        testTag(tag)
    } else {
        this
    }
