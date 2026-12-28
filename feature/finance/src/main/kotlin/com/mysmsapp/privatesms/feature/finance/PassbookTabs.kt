package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.withTabularNumbers

enum class PassbookTab(
    @StringRes val labelResId: Int,
    val testTag: String,
) {
    OVERVIEW(
        labelResId = R.string.passbook_tab_overview,
        testTag = PassbookTabTestTags.OVERVIEW_TAB,
    ),
    ACTIVITY(
        labelResId = R.string.passbook_tab_activity,
        testTag = PassbookTabTestTags.ACTIVITY_TAB,
    ),
    BUDGETS_AND_BILLS(
        labelResId = R.string.passbook_tab_budgets_and_bills,
        testTag = PassbookTabTestTags.BUDGETS_BILLS_TAB,
    ),
    TRACKERS(
        labelResId = R.string.passbook_tab_trackers,
        testTag = PassbookTabTestTags.TRACKERS_TAB,
    ),
}

object PassbookTabTestTags {
    const val TAB_BAR = "passbook_tab_bar"
    const val OVERVIEW_TAB = "passbook_tab_overview"
    const val ACTIVITY_TAB = "passbook_tab_activity"
    const val BUDGETS_BILLS_TAB = "passbook_tab_budgets_and_bills"
    const val TRACKERS_TAB = "passbook_tab_trackers"
    const val ACTIVITY_FILTER_BADGE = "passbook_tab_activity_filter_badge"
    const val ACCOUNT_FILTER_INDICATOR = "passbook_account_filter_indicator"
    const val TRACKERS_SCOPE_CAPTION = "passbook_trackers_scope_caption"
}

private val PASSBOOK_SINGLE_ROW_MIN_WIDTH = 280.dp

@Composable
internal fun PassbookTabBar(
    selectedTab: PassbookTab,
    activeFilterCount: Int,
    onSelectTab: (PassbookTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val tabBarLabel = stringResource(R.string.passbook_tabs_cd)
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val useTwoRows = maxWidth < PASSBOOK_SINGLE_ROW_MIN_WIDTH * fontScale
        val containerCornerRadius = if (useTwoRows) 20.dp else 28.dp
        val segmentCornerRadius = if (useTwoRows) 16.dp else 24.dp
        Surface(
            shape = RoundedCornerShape(containerCornerRadius),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, extendedColors.controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = tabBarLabel
                    }.selectableGroup()
                    .testTag(PassbookTabTestTags.TAB_BAR),
        ) {
            val tabRows =
                if (useTwoRows) {
                    PassbookTab.entries.chunked(2)
                } else {
                    listOf(PassbookTab.entries)
                }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tabRows.forEach { rowTabs ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        rowTabs.forEach { tab ->
                            val isSelected = tab == selectedTab
                            val showBadge = tab == PassbookTab.ACTIVITY && !isSelected && activeFilterCount > 0
                            PassbookTabSegment(
                                tab = tab,
                                isSelected = isSelected,
                                badgeCount = if (showBadge) activeFilterCount else 0,
                                cornerRadius = segmentCornerRadius,
                                onClick = { onSelectTab(tab) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PassbookTabSegment(
    tab: PassbookTab,
    isSelected: Boolean,
    badgeCount: Int,
    cornerRadius: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val label = stringResource(tab.labelResId)
    val customContentDescription =
        if (badgeCount > 0) {
            pluralStringResource(
                R.plurals.passbook_tab_activity_with_filters_cd,
                badgeCount,
                label,
                badgeCount,
            )
        } else {
            null
        }
    val containerColor =
        if (isSelected) {
            extendedColors.primaryContainerSolid
        } else {
            Color.Transparent
        }
    val contentColor =
        if (isSelected) {
            extendedColors.onPrimaryContainerSolid
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(cornerRadius))
                .background(containerColor)
                .testTag(tab.testTag)
                .selectable(
                    selected = isSelected,
                    onClick = onClick,
                    role = Role.Tab,
                ).then(
                    if (customContentDescription != null) {
                        Modifier.passbookMaskedContainerSemantics(
                            contentDescription = customContentDescription,
                            role = Role.Tab,
                            selected = isSelected,
                        )
                    } else {
                        Modifier.semantics(mergeDescendants = true) {}
                    },
                ).padding(horizontal = 6.dp, vertical = 6.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color = contentColor,
                textAlign = TextAlign.Center,
                maxLines = Int.MAX_VALUE,
                softWrap = true,
            )
            if (badgeCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.testTag(PassbookTabTestTags.ACTIVITY_FILTER_BADGE),
                ) {
                    Text(
                        text = badgeCount.toString(),
                        style =
                            MaterialTheme.typography.labelSmall
                                .withTabularNumbers()
                                .copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PassbookAccountFilterIndicator(
    accountLabel: String,
    onClearAccountFilter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.passbook_account_filter_indicator, accountLabel)
    val clearContext = stringResource(R.string.passbook_clear_account_filter_context)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PrivateSmsFilterChip(
            selected = true,
            onClick = onClearAccountFilter,
            label = {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            },
            role = Role.Button,
            shape = CircleShape,
            modifier =
                Modifier
                    .accessibleLabelWithContext(
                        visibleLabel = label,
                        supplementalContext = clearContext,
                        mergeDescendants = true,
                    ).testTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR),
        )
    }
}

@Composable
internal fun PassbookTrackersScopeCaption(modifier: Modifier = Modifier) {
    val caption = stringResource(R.string.passbook_trackers_scope_caption)
    val captionCd = stringResource(R.string.passbook_trackers_scope_caption_cd)
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentDescription = captionCd
                }.testTag(PassbookTabTestTags.TRACKERS_SCOPE_CAPTION),
    ) {
        Text(
            text = caption,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            softWrap = true,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}
