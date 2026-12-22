package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.TabularDisplayStyle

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
}

object PassbookTabTestTags {
    const val TAB_BAR = "passbook_tab_bar"
    const val OVERVIEW_TAB = "passbook_tab_overview"
    const val ACTIVITY_TAB = "passbook_tab_activity"
    const val BUDGETS_BILLS_TAB = "passbook_tab_budgets_and_bills"
    const val ACTIVITY_FILTER_BADGE = "passbook_tab_activity_filter_badge"
    const val ACCOUNT_FILTER_INDICATOR = "passbook_account_filter_indicator"
}

@Composable
internal fun PassbookTabBar(
    selectedTab: PassbookTab,
    activeFilterCount: Int,
    onSelectTab: (PassbookTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val tabBarLabel = stringResource(R.string.passbook_tabs_cd)
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, extendedColors.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = tabBarLabel
                }.selectableGroup()
                .testTag(PassbookTabTestTags.TAB_BAR),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PassbookTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                val showBadge = tab == PassbookTab.ACTIVITY && !isSelected && activeFilterCount > 0
                PassbookTabSegment(
                    tab = tab,
                    isSelected = isSelected,
                    badgeCount = if (showBadge) activeFilterCount else 0,
                    onClick = { onSelectTab(tab) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PassbookTabSegment(
    tab: PassbookTab,
    isSelected: Boolean,
    badgeCount: Int,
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
                .clip(RoundedCornerShape(24.dp))
                .background(containerColor)
                .selectable(
                    selected = isSelected,
                    onClick = onClick,
                    role = Role.Tab,
                ).semantics(mergeDescendants = true) {
                    if (customContentDescription != null) {
                        contentDescription = customContentDescription
                    }
                }.padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag(tab.testTag),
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
                maxLines = 2,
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
                                .merge(TabularDisplayStyle)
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
    val clearCd = stringResource(R.string.passbook_clear_account_filter_cd, accountLabel)
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClearAccountFilter)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = clearCd
                    }.testTag(PassbookTabTestTags.ACCOUNT_FILTER_INDICATOR),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}
