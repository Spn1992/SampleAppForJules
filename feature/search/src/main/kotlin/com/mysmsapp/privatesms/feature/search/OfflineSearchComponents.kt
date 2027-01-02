@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.search

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsActionChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsChipFlowRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Composable
internal fun OfflineSearchHeader() {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.offline_search_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Surface(
            color = colors.surfaceContainerLow,
            shape = CircleShape,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier.testTag("offline_search_local_badge"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.offline_search_local_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun OfflineSearchCompactFilterBar(
    filters: SearchFilterCriteria,
    callbacks: OfflineSearchFilterCallbacks,
    onOpenFiltersSheet: () -> Unit,
    canSaveCurrentSearch: Boolean = false,
    isCurrentSearchSaved: Boolean = false,
    onSaveCurrentSearch: (() -> Unit)? = null,
) {
    val activeCount = filters.activeFilterCount
    val triggerLabel =
        if (activeCount > 0) {
            stringResource(R.string.offline_search_filters_button_count, activeCount)
        } else {
            stringResource(R.string.offline_search_filters_button)
        }
    val triggerDescription =
        if (activeCount > 0) {
            stringResource(R.string.offline_search_filters_button_cd_count, triggerLabel)
        } else {
            stringResource(R.string.offline_search_filters_button_cd_none)
        }
    val summaryItems = buildActiveFilterSummaries(filters, callbacks)
    val showSaveChip = canSaveCurrentSearch && onSaveCurrentSearch != null
    val triggerContent: (@Composable () -> Unit)? =
        if (callbacks.hasAnyFilterCallback) {
            {
                FiltersTriggerChip(
                    activeCount = activeCount,
                    triggerLabel = triggerLabel,
                    triggerDescription = triggerDescription,
                    onOpenFiltersSheet = onOpenFiltersSheet,
                )
            }
        } else {
            null
        }
    val clearAction: (() -> Unit)? =
        if (filters.hasActiveFilters) callbacks.onClearFilters else null

    PrivateSmsChipFlowRow(
        modifier = Modifier.testTag("offline_search_filters_row"),
    ) {
        triggerContent?.invoke()
        if (showSaveChip) {
            SaveSearchPresetChip(isSaved = isCurrentSearchSaved, onClick = onSaveCurrentSearch)
        }
        for (item in summaryItems) {
            ActiveFilterSummaryChip(item = item, maxLines = 2)
        }
        clearAction?.let { ClearFiltersButton(onClearFilters = it) }
    }
}

@Composable
private fun SaveSearchPresetChip(
    isSaved: Boolean,
    onClick: () -> Unit,
) {
    val labelText =
        if (isSaved) {
            stringResource(R.string.offline_search_saved_preset_button)
        } else {
            stringResource(R.string.offline_search_save_preset_button)
        }
    val description =
        if (isSaved) {
            stringResource(R.string.offline_search_saved_preset_cd)
        } else {
            stringResource(R.string.offline_search_save_preset_cd)
        }
    val iconVector = if (isSaved) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder
    val chipIcon: @Composable () -> Unit = {
        Icon(
            imageVector = iconVector,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
    }
    PrivateSmsFilterChip(
        selected = isSaved,
        onClick = onClick,
        role = Role.Button,
        leadingIcon = chipIcon,
        selectedLeadingIcon = chipIcon,
        label = { Text(labelText) },
        modifier =
            Modifier
                .semantics { contentDescription = description }
                .testTag("search_save_preset_button"),
    )
}

@Composable
private fun FiltersTriggerChip(
    activeCount: Int,
    triggerLabel: String,
    triggerDescription: String,
    onOpenFiltersSheet: () -> Unit,
) {
    val triggerIcon: @Composable () -> Unit = {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
    }
    PrivateSmsFilterChip(
        selected = activeCount > 0,
        onClick = onOpenFiltersSheet,
        role = Role.Button,
        leadingIcon = triggerIcon,
        selectedLeadingIcon = triggerIcon,
        label = { Text(triggerLabel) },
        modifier =
            Modifier
                .semantics { contentDescription = triggerDescription }
                .testTag("search_filters_trigger"),
    )
}

@Composable
private fun ActiveFilterSummaryChip(
    item: ActiveFilterSummaryItem,
    maxLines: Int,
) {
    val colors = MaterialTheme.colorScheme
    val removeAction = stringResource(R.string.offline_search_remove_filter_action, item.label)
    PrivateSmsActionChip(
        onClick = item.onRemove,
        trailingIcon = {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        },
        label = {
            Text(
                text = item.label,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        colors =
            AssistChipDefaults.assistChipColors(
                containerColor = colors.secondaryContainer,
                labelColor = colors.onSecondaryContainer,
                trailingIconContentColor = colors.onSecondaryContainer,
            ),
        border =
            AssistChipDefaults.assistChipBorder(
                enabled = true,
                borderColor = colors.primary,
                borderWidth = 1.5.dp,
            ),
        modifier =
            Modifier
                .semantics {
                    onClick(label = removeAction, action = null)
                }.testTag(item.testTag),
    )
}

@Composable
private fun ClearFiltersButton(onClearFilters: () -> Unit) {
    TextButton(
        onClick = onClearFilters,
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag("search_clear_filters_button"),
    ) {
        Text(stringResource(R.string.offline_search_filter_reset))
    }
}

private data class ActiveFilterSummaryItem(
    val testTag: String,
    val label: String,
    val onRemove: () -> Unit,
)

@Suppress("CyclomaticComplexMethod")
@Composable
private fun buildActiveFilterSummaries(
    filters: SearchFilterCriteria,
    callbacks: OfflineSearchFilterCallbacks,
): List<ActiveFilterSummaryItem> {
    val items = mutableListOf<ActiveFilterSummaryItem>()
    if (filters.starredOnly) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_starred",
                label = stringResource(R.string.offline_search_filter_starred),
                onRemove = { callbacks.onToggleStarredOnly?.invoke() },
            )
    }
    val activeCustomFolder = filters.normalizedCustomFolderName
    if (activeCustomFolder != null) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_custom_folder",
                label = stringResource(R.string.offline_search_filter_custom_folder_value, activeCustomFolder),
                onRemove = {
                    if (filters.category != null) {
                        callbacks.onToggleCategoryFilter?.invoke(filters.category)
                    }
                    callbacks.onSetCustomFolderFilter?.invoke(null)
                },
            )
    } else {
        filters.category?.let { cat ->
            items +=
                ActiveFilterSummaryItem(
                    testTag = "search_active_filter_category",
                    label = stringResource(cat.badgeLabelRes),
                    onRemove = { callbacks.onToggleCategoryFilter?.invoke(cat) },
                )
        }
    }
    if (filters.archiveFilter != SearchArchiveFilter.ALL) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_archive",
                label = stringResource(filters.archiveFilter.labelRes),
                onRemove = { callbacks.onSetArchiveFilter?.invoke(SearchArchiveFilter.ALL) },
            )
    }
    if (filters.directionFilter != SearchDirectionFilter.ANY) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_direction",
                label = stringResource(filters.directionFilter.labelRes),
                onRemove = { callbacks.onSetDirectionFilter?.invoke(SearchDirectionFilter.ANY) },
            )
    }
    if (filters.mediaFilter != SearchMediaFilter.ANY) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_media",
                label = stringResource(filters.mediaFilter.labelRes),
                onRemove = {
                    callbacks.onSetMediaFilter?.invoke(SearchMediaFilter.ANY)
                        ?: callbacks.onCycleMediaFilter?.invoke()
                },
            )
    } else if (filters.attachmentsOnly) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_media",
                label = stringResource(R.string.offline_search_filter_attachments),
                onRemove = { callbacks.onClearFilters?.invoke() },
            )
    }
    if (filters.senderTypeFilter != SearchSenderTypeFilter.ANY) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_sender_type",
                label = stringResource(filters.senderTypeFilter.labelRes),
                onRemove = { callbacks.onSetSenderTypeFilter?.invoke(SearchSenderTypeFilter.ANY) },
            )
    }
    if (filters.hasCustomDateRange) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_date",
                label = formatCustomDateSummary(filters.customStartMillis, filters.customEndMillis),
                onRemove = { callbacks.onSetCustomDateRange?.invoke(null, null) },
            )
    } else if (filters.dateRange != SearchDateRange.ANY) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_date",
                label = stringResource(filters.dateRange.labelRes),
                onRemove = {
                    callbacks.onSetDateRange?.invoke(SearchDateRange.ANY)
                        ?: callbacks.onCycleDateRange?.invoke()
                },
            )
    }
    if (filters.simFilter != SearchSimFilter.ANY) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_sim",
                label = stringResource(filters.simFilter.labelRes),
                onRemove = {
                    callbacks.onSetSimFilter?.invoke(SearchSimFilter.ANY)
                        ?: callbacks.onCycleSimFilter?.invoke()
                },
            )
    }
    if (filters.unreadOnly) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_unread",
                label = stringResource(R.string.offline_search_filter_unread),
                onRemove = { callbacks.onToggleUnreadOnly?.invoke() },
            )
    }
    if (filters.draftsOnly) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_drafts",
                label = stringResource(R.string.offline_search_filter_drafts),
                onRemove = { callbacks.onToggleDraftsOnly?.invoke() },
            )
    }
    if (filters.failedOnly) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_failed",
                label = stringResource(R.string.offline_search_filter_failed),
                onRemove = { callbacks.onToggleFailedOnly?.invoke() },
            )
    }
    if (filters.linksOnly) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_links",
                label = stringResource(R.string.offline_search_filter_links),
                onRemove = { callbacks.onToggleLinksOnly?.invoke() },
            )
    }
    if (filters.hasAmountFilter) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_amounts",
                label = formatAmountFilterSummary(filters),
                onRemove = {
                    callbacks.onClearAmountFilter?.invoke()
                        ?: run {
                            if (filters.hasAmountRange) {
                                callbacks.onSetAmountRange?.invoke(null, null)
                            }
                            if (filters.normalizedCurrencyCode != null) {
                                callbacks.onSetAmountCurrency?.invoke(null)
                            }
                            if (filters.amountOnly) {
                                callbacks.onToggleAmountOnly?.invoke()
                            }
                        }
                },
            )
    }
    if (filters.contactFilter.isNotBlank()) {
        items +=
            ActiveFilterSummaryItem(
                testTag = "search_active_filter_contact",
                label = stringResource(R.string.offline_search_filter_sender_value, filters.contactFilter.trim()),
                onRemove = { callbacks.onContactFilterChange?.invoke("") },
            )
    }
    return items
}

@Composable
private fun formatAmountFilterSummary(filters: SearchFilterCriteria): String {
    val locale = LocalLocale.current.platformLocale
    val (minAmount, maxAmount) = normalizeAmountBounds(filters.minAmount, filters.maxAmount)
    val currencyCode = filters.normalizedCurrencyCode
    return if (currencyCode != null) {
        when {
            minAmount != null && maxAmount != null ->
                stringResource(
                    R.string.offline_search_filter_amount_currency_range_between,
                    currencyCode,
                    formatAmountFilterNumber(minAmount, locale),
                    formatAmountFilterNumber(maxAmount, locale),
                )
            minAmount != null ->
                stringResource(
                    R.string.offline_search_filter_amount_currency_range_min,
                    currencyCode,
                    formatAmountFilterNumber(minAmount, locale),
                )
            maxAmount != null ->
                stringResource(
                    R.string.offline_search_filter_amount_currency_range_max,
                    currencyCode,
                    formatAmountFilterNumber(maxAmount, locale),
                )
            else -> stringResource(R.string.offline_search_filter_amount_currency_only, currencyCode)
        }
    } else {
        when {
            minAmount != null && maxAmount != null ->
                stringResource(
                    R.string.offline_search_filter_amount_range_between,
                    formatAmountFilterNumber(minAmount, locale),
                    formatAmountFilterNumber(maxAmount, locale),
                )
            minAmount != null ->
                stringResource(
                    R.string.offline_search_filter_amount_range_min,
                    formatAmountFilterNumber(minAmount, locale),
                )
            maxAmount != null ->
                stringResource(
                    R.string.offline_search_filter_amount_range_max,
                    formatAmountFilterNumber(maxAmount, locale),
                )
            else -> stringResource(R.string.offline_search_filter_amounts)
        }
    }
}

@Composable
private fun formatCustomDateSummary(
    startMillis: Long?,
    endMillis: Long?,
): String {
    val locale = LocalLocale.current.platformLocale
    val (normalizedStart, normalizedEnd) = normalizeDateBounds(startMillis, endMillis)
    val startText = normalizedStart?.let { formatLocalizedDate(it, locale = locale) }
    val endText = normalizedEnd?.let { formatLocalizedDate(it, locale = locale) }
    return when {
        startText != null && endText != null ->
            stringResource(R.string.offline_search_custom_date_summary_range, startText, endText)
        startText != null ->
            stringResource(R.string.offline_search_custom_date_summary_from, startText)
        endText != null ->
            stringResource(R.string.offline_search_custom_date_summary_until, endText)
        else -> stringResource(R.string.offline_search_filter_date_any)
    }
}

@Composable
internal fun OfflineSearchContactFilterField(
    contactFilter: String,
    onContactFilterChange: (String) -> Unit,
    onClose: (() -> Unit)? = null,
) {
    val clearCd = stringResource(R.string.offline_search_contact_filter_clear_cd)
    PrivateSmsSearchField(
        value = contactFilter,
        onValueChange = onContactFilterChange,
        label = stringResource(R.string.offline_search_contact_filter_label),
        placeholder = stringResource(R.string.offline_search_contact_filter_placeholder),
        leadingIcon = Icons.Outlined.Person,
        clearButtonContentDescription = clearCd,
        clearButtonTestTag = "search_contact_filter_clear",
        onClear = {
            onContactFilterChange("")
            onClose?.invoke()
        },
        trailingContent =
            if (contactFilter.isEmpty() && onClose != null) {
                {
                    IconButton(
                        onClick = {
                            onContactFilterChange("")
                            onClose()
                        },
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("search_contact_filter_clear"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = clearCd,
                        )
                    }
                }
            } else {
                null
            },
        shape = MaterialTheme.shapes.large,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("search_contact_filter_input"),
    )
}

@Composable
internal fun OfflineSearchResultsControlRow(
    resultGrouping: SearchResultGrouping,
    sortOrder: SearchSortOrder,
    onSetResultGrouping: ((SearchResultGrouping) -> Unit)?,
    onToggleSortOrder: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (onSetResultGrouping == null && onToggleSortOrder == null) return
    val sortLabel =
        stringResource(
            if (sortOrder == SearchSortOrder.NEWEST_FIRST) {
                R.string.offline_search_sort_newest_first
            } else {
                R.string.offline_search_sort_oldest_first
            },
        )
    val sortDescription = stringResource(R.string.offline_search_sort_order_cd, sortLabel)
    val sortIcon: @Composable () -> Unit = {
        Icon(
            imageVector = Icons.Outlined.SwapVert,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
    }
    val sortChip: (@Composable () -> Unit)? =
        onToggleSortOrder?.let { toggleSortOrder ->
            {
                PrivateSmsActionChip(
                    onClick = toggleSortOrder,
                    leadingIcon = sortIcon,
                    label = { Text(sortLabel) },
                    modifier =
                        Modifier
                            .semantics { contentDescription = sortDescription }
                            .testTag("offline_search_sort_order_chip"),
                )
            }
        }
    if (onSetResultGrouping != null) {
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag("offline_search_results_controls"),
            horizontalSpacing = 8.dp,
            verticalSpacing = 6.dp,
            trailingAccessory = sortChip,
        ) {
            RadioChip(
                selected = resultGrouping == SearchResultGrouping.MESSAGES,
                onClick = { onSetResultGrouping(SearchResultGrouping.MESSAGES) },
                label = { Text(stringResource(R.string.offline_search_grouping_messages)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("offline_search_grouping_messages"),
            )
            RadioChip(
                selected = resultGrouping == SearchResultGrouping.CONVERSATIONS,
                onClick = { onSetResultGrouping(SearchResultGrouping.CONVERSATIONS) },
                label = { Text(stringResource(R.string.offline_search_grouping_conversations)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("offline_search_grouping_conversations"),
            )
        }
    } else if (sortChip != null) {
        FlowRow(
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag("offline_search_results_controls"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            sortChip()
        }
    }
}

internal data class SearchCardSelectionState(
    val isSelected: Boolean = false,
    val isSelectionMode: Boolean = false,
    val onLongClick: (() -> Unit)? = null,
)

@Composable
internal fun OfflineSearchConversationGroupCard(
    group: ConversationSearchGroup,
    query: String,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onOpenThread: () -> Unit,
    selectionState: SearchCardSelectionState = SearchCardSelectionState(),
    onToggleSelect: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val item = group.representative
    val effectiveOnClick: (() -> Unit)? =
        if (selectionState.isSelectionMode && onToggleSelect != null) {
            onToggleSelect
        } else {
            null
        }
    val effectiveSelectionState =
        if (selectionState.onLongClick != null || onToggleSelect == null) {
            selectionState
        } else {
            selectionState.copy(onLongClick = onToggleSelect)
        }

    OfflineSearchCardShell(
        item = item,
        query = query,
        cardTestTag = "offline_search_group_${group.threadId}",
        addressTestTag = "offline_search_group_address_${group.threadId}",
        onClick = effectiveOnClick,
        selectionState = effectiveSelectionState,
        hasInteractiveFooter = true,
        footer = { titleText ->
            val expandActionCd =
                stringResource(
                    if (isExpanded) {
                        R.string.offline_search_group_collapse_cd
                    } else {
                        R.string.offline_search_group_expand_cd
                    },
                    titleText,
                )
            val openThreadLabel = stringResource(R.string.offline_search_group_open_thread)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                SearchMetadataBadge(
                    label = pluralStringResource(R.plurals.offline_search_group_match_count, group.matchCount, group.matchCount),
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                    borderColor = null,
                    testTag = "offline_search_group_match_count_${group.threadId}",
                )
                item.simSlot?.let { slot ->
                    SearchMetadataBadge(
                        label = stringResource(R.string.offline_search_sim_badge, slot),
                        containerColor = colors.surface,
                        contentColor = colors.onSurfaceVariant,
                        borderColor = colors.outline,
                        testTag = "offline_search_group_sim_${group.threadId}",
                    )
                }
                group.representativeCategory?.let { cat ->
                    SearchMetadataBadge(
                        label = stringResource(cat.badgeLabelRes),
                        containerColor = colors.secondaryContainer,
                        contentColor = colors.onSecondaryContainer,
                        borderColor = null,
                        testTag = "offline_search_group_category_${group.threadId}",
                    )
                }
                if (group.isArchived) {
                    SearchMetadataBadge(
                        label = stringResource(R.string.offline_search_archived_badge),
                        containerColor = colors.tertiaryContainer,
                        contentColor = colors.onTertiaryContainer,
                        borderColor = null,
                        testTag = "offline_search_group_archived_${group.threadId}",
                    )
                }
                if (!effectiveSelectionState.isSelectionMode) {
                    TextButton(
                        onClick = onOpenThread,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .accessibleLabelWithContext(
                                    visibleLabel = openThreadLabel,
                                    supplementalContext = titleText,
                                ).testTag("offline_search_group_open_thread_${group.threadId}"),
                    ) {
                        Text(openThreadLabel)
                    }
                }
                IconButton(
                    onClick = onToggleExpand,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .disclosureState(isExpanded)
                            .testTag("offline_search_group_expand_${group.threadId}"),
                ) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = expandActionCd,
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

@Composable
private fun OfflineSearchExpandedGroupRowContainer(
    containerTestTag: String? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp)
                .let { base ->
                    if (containerTestTag != null) base.testTag(containerTestTag) else base
                },
    ) {
        content()
    }
}

@Composable
internal fun OfflineSearchExpandedGroupMatchItem(
    item: MessageMetaRecord,
    query: String,
    category: SmsCategory?,
    isArchived: Boolean,
    onClick: () -> Unit,
    containerTestTag: String? = null,
    selectionState: SearchCardSelectionState = SearchCardSelectionState(),
) {
    OfflineSearchExpandedGroupRowContainer(containerTestTag = containerTestTag) {
        OfflineSearchResultCard(
            item = item,
            query = query,
            category = category,
            isArchived = isArchived,
            onClick = onClick,
            selectionState = selectionState,
        )
    }
}

@Composable
internal fun OfflineSearchExpandedGroupLoadingIndicator(
    threadId: Long,
    containerTestTag: String? = null,
) {
    OfflineSearchExpandedGroupRowContainer(containerTestTag = containerTestTag) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.offline_search_group_loading_cd),
            variant = AccessibleProgressIndicatorVariant.Circular,
            modifier =
                Modifier
                    .padding(vertical = 8.dp)
                    .testTag("offline_search_group_loading_$threadId"),
        )
    }
}

@Composable
internal fun OfflineSearchExpandedGroupErrorItem(
    threadId: Long,
    @StringRes errorMessageRes: Int?,
    errorMessage: String?,
    onRetry: (() -> Unit)?,
    containerTestTag: String? = null,
) {
    val resolvedMessage = errorMessageRes?.let { stringResource(it) } ?: errorMessage ?: return
    OfflineSearchExpandedGroupRowContainer(containerTestTag = containerTestTag) {
        OfflineSearchExpandedGroupErrorBanner(
            threadId = threadId,
            errorMessage = resolvedMessage,
            onRetry = onRetry,
        )
    }
}

@Composable
internal fun OfflineSearchExpandedGroupLoadMoreFooter(
    threadId: Long,
    isLoading: Boolean,
    onLoadMore: () -> Unit,
    containerTestTag: String? = null,
) {
    OfflineSearchExpandedGroupRowContainer(containerTestTag = containerTestTag) {
        if (isLoading) {
            AccessibleProgressIndicator(
                contentDescription = stringResource(R.string.offline_search_group_loading_cd),
                variant = AccessibleProgressIndicatorVariant.Circular,
                modifier =
                    Modifier
                        .padding(vertical = 4.dp)
                        .testTag("offline_search_group_loading_more_$threadId"),
            )
        } else {
            TextButton(
                onClick = onLoadMore,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("offline_search_group_load_more_$threadId"),
            ) {
                Text(stringResource(R.string.offline_search_group_load_more))
            }
        }
    }
}

@Composable
private fun OfflineSearchExpandedGroupErrorBanner(
    threadId: Long,
    errorMessage: String,
    onRetry: (() -> Unit)?,
) {
    val stackActions = LocalDensity.current.fontScale >= LARGE_FONT_SCALE_THRESHOLD
    val retryButton: (@Composable () -> Unit)? =
        onRetry?.let { retry ->
            {
                Button(
                    onClick = retry,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("offline_search_group_retry_$threadId"),
                ) {
                    Text(stringResource(R.string.offline_search_retry_cta))
                }
            }
        }
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        leadingIcon = Icons.Outlined.ErrorOutline,
        modifier = Modifier.testTag("offline_search_group_error_$threadId"),
        statusTextTestTag = "offline_search_group_error_text_$threadId",
        hasInteractiveTrailingContent = !stackActions && retryButton != null,
        trailingContent = if (stackActions) null else retryButton,
        actionsContent = if (stackActions && retryButton != null) ({ retryButton() }) else null,
    )
}

@Composable
internal fun OfflineSearchResultCard(
    item: MessageMetaRecord,
    query: String,
    category: SmsCategory?,
    onClick: () -> Unit,
    isArchived: Boolean = false,
    selectionState: SearchCardSelectionState = SearchCardSelectionState(),
) {
    val colors = MaterialTheme.colorScheme
    val hasBadges = item.simSlot != null || category != null || isArchived
    OfflineSearchCardShell(
        item = item,
        query = query,
        cardTestTag = "offline_search_result_${item.messageMetaId}",
        addressTestTag = "offline_search_result_address_${item.messageMetaId}",
        onClick = onClick,
        selectionState = selectionState,
        hasInteractiveFooter = false,
        footer =
            if (hasBadges) {
                { _ ->
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        item.simSlot?.let { slot ->
                            SearchMetadataBadge(
                                label = stringResource(R.string.offline_search_sim_badge, slot),
                                containerColor = colors.surface,
                                contentColor = colors.onSurfaceVariant,
                                borderColor = colors.outline,
                                testTag = "offline_search_result_sim_${item.messageMetaId}",
                            )
                        }
                        category?.let { cat ->
                            SearchMetadataBadge(
                                label = stringResource(cat.badgeLabelRes),
                                containerColor = colors.secondaryContainer,
                                contentColor = colors.onSecondaryContainer,
                                borderColor = null,
                                testTag = "offline_search_result_category_${item.messageMetaId}",
                            )
                        }
                        if (isArchived) {
                            SearchMetadataBadge(
                                label = stringResource(R.string.offline_search_archived_badge),
                                containerColor = colors.tertiaryContainer,
                                contentColor = colors.onTertiaryContainer,
                                borderColor = null,
                                testTag = "offline_search_result_archived_${item.messageMetaId}",
                            )
                        }
                    }
                }
            } else {
                null
            },
    )
}

@Composable
private fun searchCardInteractionModifier(
    titleText: String,
    onClick: (() -> Unit)?,
    selectionState: SearchCardSelectionState,
): Modifier {
    val onLongClick = selectionState.onLongClick
    if (onClick == null && onLongClick == null) return Modifier
    val isSelected = selectionState.isSelected
    val actionLabelRes =
        if (isSelected) R.string.offline_search_card_deselect_cd else R.string.offline_search_card_select_cd
    val selectionClickLabel =
        if (selectionState.isSelectionMode) stringResource(actionLabelRes, titleText) else null
    val longClickLabel = onLongClick?.let { stringResource(actionLabelRes, titleText) }
    return Modifier
        .combinedClickable(
            role = Role.Button,
            onClickLabel = selectionClickLabel,
            onLongClickLabel = longClickLabel,
            onClick = onClick ?: {},
            onLongClick = onLongClick,
        ).semantics {
            selected = isSelected
        }
}

@Composable
private fun OfflineSearchCardShell(
    item: MessageMetaRecord,
    query: String,
    cardTestTag: String,
    addressTestTag: String,
    onClick: (() -> Unit)? = null,
    selectionState: SearchCardSelectionState = SearchCardSelectionState(),
    hasInteractiveFooter: Boolean = false,
    footer: (@Composable (titleText: String) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val titleText = item.displayTitle.ifBlank { item.address }
    val showAddressSubtitle =
        item.address.isNotBlank() &&
            !titleText.equals(item.address.trim(), ignoreCase = true)
    val highlightedTitle =
        remember(titleText, query, colors.secondaryContainer, colors.onSecondaryContainer, locale) {
            buildHighlightedPreview(
                text = titleText,
                query = query,
                highlightBg = colors.secondaryContainer,
                highlightFg = colors.onSecondaryContainer,
                locale = locale,
            )
        }
    val highlightedPreview =
        remember(item.previewSummary, query, colors.secondaryContainer, colors.onSecondaryContainer, locale) {
            buildHighlightedPreview(
                text = item.previewSummary,
                query = query,
                highlightBg = colors.secondaryContainer,
                highlightFg = colors.onSecondaryContainer,
                locale = locale,
            )
        }
    val formattedTimestamp =
        remember(item.timestampMillis, locale) {
            formatSearchTimestamp(item.timestampMillis, locale = locale)
        }
    val stackHeader = LocalDensity.current.fontScale >= LARGE_FONT_SCALE_THRESHOLD
    val isSelected = selectionState.isSelected
    val showSelectionIndicator = selectionState.isSelectionMode || isSelected
    val containerColor =
        if (isSelected) extendedColors.selectedSurface.container else colors.surfaceContainerLow
    val borderStroke =
        if (isSelected) {
            BorderStroke(2.dp, colors.primary)
        } else {
            BorderStroke(1.dp, extendedColors.controlBorder)
        }
    val interactionModifier =
        searchCardInteractionModifier(
            titleText = titleText,
            onClick = onClick,
            selectionState = selectionState,
        )
    val surfaceModifier =
        if (hasInteractiveFooter) {
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(interactionModifier)
                .testTag(cardTestTag)
        }
    val primaryContentModifier =
        if (hasInteractiveFooter) {
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(interactionModifier)
                .testTag(cardTestTag)
        } else {
            Modifier.fillMaxWidth()
        }

    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.medium,
        border = borderStroke,
        modifier = surfaceModifier,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = primaryContentModifier,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (showSelectionIndicator) {
                    SearchCardSelectionIndicator(
                        isSelected = isSelected,
                        testTag = "${cardTestTag}_selection_indicator",
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (stackHeader) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = highlightedTitle,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = formattedTimestamp,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = highlightedTitle,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = formattedTimestamp,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                        if (showAddressSubtitle) {
                            val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
                            Text(
                                text = item.address,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag(addressTestTag),
                            )
                        }
                    }
                    Text(
                        text = highlightedPreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            footer?.invoke(titleText)
        }
    }
}

@Composable
private fun SearchCardSelectionIndicator(
    isSelected: Boolean,
    testTag: String,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val selectedColors = extendedColors.prominentContainer
    val circleModifier =
        if (isSelected) {
            Modifier
                .padding(top = 2.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(selectedColors.container, CircleShape)
                .testTag(testTag)
        } else {
            Modifier
                .padding(top = 2.dp)
                .size(24.dp)
                .clip(CircleShape)
                .border(2.dp, extendedColors.controlBorder, CircleShape)
                .testTag(testTag)
        }
    Box(
        modifier = circleModifier,
        contentAlignment = Alignment.Center,
    ) {
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = selectedColors.content,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun SearchMetadataBadge(
    label: String,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color?,
    testTag: String,
) {
    Surface(
        color = containerColor,
        shape = CircleShape,
        border = borderColor?.let { BorderStroke(1.dp, it) },
        modifier = Modifier.testTag(testTag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

private const val LARGE_FONT_SCALE_THRESHOLD = 1.3f
private val SEARCH_WHITESPACE_REGEX = Regex("\\s+")
private const val SEARCH_TIME_PATTERN = "h:mm a"
private const val SEARCH_DATE_PATTERN = "MMM d"
private val SEARCH_TIME_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()
private val SEARCH_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun searchTimestampFormatter(
    isSameDay: Boolean,
    locale: Locale = Locale.getDefault(),
): DateTimeFormatter =
    if (isSameDay) {
        SEARCH_TIME_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofPattern(SEARCH_TIME_PATTERN, targetLocale)
        }
    } else {
        SEARCH_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofPattern(SEARCH_DATE_PATTERN, targetLocale)
        }
    }

internal fun buildHighlightedPreview(
    text: String,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
    locale: Locale = Locale.getDefault(),
): AnnotatedString {
    val tokens =
        query
            .trim()
            .split(SEARCH_WHITESPACE_REGEX)
            .filter { it.isNotBlank() }
    if (tokens.isEmpty() || text.isEmpty()) {
        return AnnotatedString(text)
    }
    val lowerText = text.lowercase(locale)
    val style =
        SpanStyle(
            background = highlightBg,
            color = highlightFg,
            fontWeight = FontWeight.SemiBold,
        )
    return buildAnnotatedString {
        append(text)
        for (token in tokens) {
            val lowerToken = token.lowercase(locale)
            var startIndex = lowerText.indexOf(lowerToken)
            while (startIndex >= 0) {
                val endIndex = (startIndex + lowerToken.length).coerceAtMost(text.length)
                addStyle(style = style, start = startIndex, end = endIndex)
                startIndex = lowerText.indexOf(lowerToken, startIndex = endIndex)
            }
        }
    }
}

internal fun formatSearchTimestamp(
    timestampMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    if (timestampMillis <= 0L) return ""
    val nowDate = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
    val messageTime = Instant.ofEpochMilli(timestampMillis).atZone(zoneId)
    val isSameDay = nowDate == messageTime.toLocalDate()
    return messageTime.format(searchTimestampFormatter(isSameDay = isSameDay, locale = locale))
}

internal val SmsCategory.badgeLabelRes: Int
    get() =
        when (this) {
            SmsCategory.TRANSACTIONS -> R.string.offline_search_category_transactions
            SmsCategory.PROMOTIONS -> R.string.offline_search_category_promotions
            SmsCategory.PERSONAL -> R.string.offline_search_category_personal
            SmsCategory.SPAM -> R.string.offline_search_category_spam
            SmsCategory.GENERAL -> R.string.offline_search_category_general
            SmsCategory.CUSTOM_FOLDER -> R.string.offline_search_category_custom
        }

internal val SearchArchiveFilter.labelRes: Int
    get() =
        when (this) {
            SearchArchiveFilter.ALL -> R.string.offline_search_filter_archive_all
            SearchArchiveFilter.ACTIVE_ONLY -> R.string.offline_search_filter_archive_active
            SearchArchiveFilter.ARCHIVED_ONLY -> R.string.offline_search_filter_archive_archived
        }

internal val SearchDirectionFilter.labelRes: Int
    get() =
        when (this) {
            SearchDirectionFilter.ANY -> R.string.offline_search_filter_direction_any
            SearchDirectionFilter.SENT -> R.string.offline_search_filter_direction_sent
            SearchDirectionFilter.RECEIVED -> R.string.offline_search_filter_direction_received
        }

internal val SearchMediaFilter.labelRes: Int
    get() =
        when (this) {
            SearchMediaFilter.ANY -> R.string.offline_search_filter_media_any
            SearchMediaFilter.IMAGES -> R.string.offline_search_filter_media_images
            SearchMediaFilter.VIDEOS -> R.string.offline_search_filter_media_videos
            SearchMediaFilter.ATTACHMENTS -> R.string.offline_search_filter_media_files
        }

internal val SearchSenderTypeFilter.labelRes: Int
    get() =
        when (this) {
            SearchSenderTypeFilter.ANY -> R.string.offline_search_filter_sender_type_any
            SearchSenderTypeFilter.KNOWN -> R.string.offline_search_filter_sender_type_known
            SearchSenderTypeFilter.UNKNOWN -> R.string.offline_search_filter_sender_type_unknown
        }

internal val SearchSimFilter.labelRes: Int
    get() =
        when (this) {
            SearchSimFilter.ANY -> R.string.offline_search_filter_sim_any
            SearchSimFilter.SIM_1 -> R.string.offline_search_filter_sim_1
            SearchSimFilter.SIM_2 -> R.string.offline_search_filter_sim_2
        }

internal val SearchDateRange.labelRes: Int
    get() =
        when (this) {
            SearchDateRange.ANY -> R.string.offline_search_filter_date_any
            SearchDateRange.LAST_7_DAYS -> R.string.offline_search_filter_date_7d
            SearchDateRange.LAST_30_DAYS -> R.string.offline_search_filter_date_30d
            SearchDateRange.LAST_90_DAYS -> R.string.offline_search_filter_date_90d
        }
