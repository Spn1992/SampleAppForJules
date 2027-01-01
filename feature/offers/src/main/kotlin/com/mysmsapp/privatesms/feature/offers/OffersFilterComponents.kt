package com.mysmsapp.privatesms.feature.offers

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
@Suppress("LongParameterList")
internal fun OffersEventEffect(
    events: Flow<OffersUiEvent>,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
    onReplaceSnackbarJob: (Job) -> Unit,
    onUndoStatusChange: (offerId: String, previousStatus: String) -> Unit,
    onUndoBookmarkRemoval: (offerId: String) -> Unit = {},
) {
    val dismissedSnackbarMessage = stringResource(R.string.offers_dismissed_snackbar)
    val markedUsedSnackbarMessage = stringResource(R.string.offers_marked_used_snackbar)
    val restoredActiveSnackbarMessage = stringResource(R.string.offers_restored_active_snackbar)
    val bookmarkRemovedSnackbarMessage = stringResource(R.string.offers_bookmark_removed_snackbar)
    val undoLabel = stringResource(R.string.offers_dismissed_undo)
    val accessibilityManager = LocalAccessibilityManager.current
    val latestUndoStatusChange by rememberUpdatedState(onUndoStatusChange)
    val latestUndoBookmarkRemoval by rememberUpdatedState(onUndoBookmarkRemoval)
    val latestReplaceJob by rememberUpdatedState(onReplaceSnackbarJob)

    LaunchedEffect(events) {
        events.collect { event ->
            when (event) {
                is OffersUiEvent.ShowStatusUndoSnackbar -> {
                    val message =
                        when (event.action) {
                            UndoableOfferAction.MARKED_USED -> markedUsedSnackbarMessage
                            UndoableOfferAction.RESTORED_ACTIVE -> restoredActiveSnackbarMessage
                            UndoableOfferAction.DISMISSED -> dismissedSnackbarMessage
                        }
                    snackbarHostState.currentSnackbarData?.dismiss()
                    val job =
                        scope.launch {
                            val result =
                                showAccessibleActionSnackbar(
                                    snackbarHostState = snackbarHostState,
                                    accessibilityManager = accessibilityManager,
                                    message = message,
                                    actionLabel = undoLabel,
                                )
                            if (result == SnackbarResult.ActionPerformed) {
                                latestUndoStatusChange(event.offerId, event.previousStatus)
                            }
                        }
                    latestReplaceJob(job)
                }

                is OffersUiEvent.ShowBookmarkRemovedUndoSnackbar -> {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    val job =
                        scope.launch {
                            val result =
                                showAccessibleActionSnackbar(
                                    snackbarHostState = snackbarHostState,
                                    accessibilityManager = accessibilityManager,
                                    message = bookmarkRemovedSnackbarMessage,
                                    actionLabel = undoLabel,
                                )
                            if (result == SnackbarResult.ActionPerformed) {
                                latestUndoBookmarkRemoval(event.offerId)
                            }
                        }
                    latestReplaceJob(job)
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
internal fun OffersSecondaryFiltersSection(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    brands: List<OfferBrandOption>,
    selectedBrand: String?,
    onOpenBrandPicker: () -> Unit,
    categories: List<OfferCategory>,
    selectedCategory: OfferCategory?,
    onSelectCategory: (OfferCategory?) -> Unit,
    modifier: Modifier = Modifier,
    selectedSort: OfferSortOption = OfferSortOption.EXPIRING_SOONEST,
    onOpenSortPicker: () -> Unit = {},
) {
    val activeFilterCount =
        (if (selectedBrand != null) 1 else 0) +
            (if (selectedCategory != null) 1 else 0) +
            (if (selectedSort != OfferSortOption.EXPIRING_SOONEST) 1 else 0)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OffersSecondaryFiltersToggleChip(
            expanded = expanded,
            activeFilterCount = activeFilterCount,
            onToggleExpanded = onToggleExpanded,
        )
        if (expanded) {
            OffersSecondaryFilterRow(
                brands = brands,
                selectedBrand = selectedBrand,
                onOpenBrandPicker = onOpenBrandPicker,
                categories = categories,
                selectedCategory = selectedCategory,
                onSelectCategory = onSelectCategory,
                selectedSort = selectedSort,
                onOpenSortPicker = onOpenSortPicker,
            )
        }
    }
}

@Composable
private fun OffersSecondaryFiltersToggleChip(
    expanded: Boolean,
    activeFilterCount: Int,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filtersLabel = stringResource(R.string.offers_filters_toggle_label)
    val stateLabel =
        if (expanded) {
            stringResource(R.string.offers_filters_toggle_expanded_state)
        } else {
            stringResource(R.string.offers_filters_toggle_collapsed_state)
        }
    val toggleActionLabel =
        if (expanded) {
            stringResource(R.string.offers_filters_toggle_collapse_action)
        } else {
            stringResource(R.string.offers_filters_toggle_expand_action)
        }
    val activeCountCd =
        if (activeFilterCount > 0) {
            pluralStringResource(
                R.plurals.offers_filters_toggle_active_cd,
                activeFilterCount,
                activeFilterCount,
            )
        } else {
            null
        }
    val filterIcon: @Composable () -> Unit = {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
    }
    PrivateSmsFilterChip(
        selected = expanded || activeFilterCount > 0,
        onClick = onToggleExpanded,
        role = Role.Button,
        shape = CircleShape,
        leadingIcon = filterIcon,
        selectedLeadingIcon = filterIcon,
        trailingIcon = {
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
        label = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = filtersLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                if (activeFilterCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                    ) {
                        Text(
                            text = activeFilterCount.toString(),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier =
                                Modifier
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                                    .testTag(OffersTestTags.SECONDARY_FILTERS_BADGE),
                        )
                    }
                }
            }
        },
        modifier =
            modifier
                .semantics {
                    stateDescription = stateLabel
                    if (activeCountCd != null) {
                        contentDescription = activeCountCd
                    }
                    onClick(label = toggleActionLabel, action = null)
                }.testTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE),
    )
}

@Composable
@Suppress("LongParameterList")
internal fun OffersSecondaryFilterRow(
    brands: List<OfferBrandOption>,
    selectedBrand: String?,
    onOpenBrandPicker: () -> Unit,
    categories: List<OfferCategory>,
    selectedCategory: OfferCategory?,
    onSelectCategory: (OfferCategory?) -> Unit,
    modifier: Modifier = Modifier,
    selectedSort: OfferSortOption = OfferSortOption.EXPIRING_SOONEST,
    onOpenSortPicker: () -> Unit = {},
) {
    val selectedBrandDisplayName =
        brands.firstOrNull { it.normalizedKey == selectedBrand }?.displayName
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        modifier = modifier.testTag(OffersTestTags.CATEGORY_FILTERS_ROW),
        leadingAccessory = {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                val sortChipLabel =
                    stringResource(
                        R.string.offers_sort_chip,
                        stringResource(selectedSort.labelRes),
                    )
                PrivateSmsFilterChip(
                    selected = selectedSort != OfferSortOption.EXPIRING_SOONEST,
                    onClick = onOpenSortPicker,
                    label = { Text(text = sortChipLabel) },
                    role = Role.Button,
                    modifier = Modifier.testTag(OffersTestTags.SORT_CHIP),
                )
                if (brands.isNotEmpty()) {
                    val brandChipLabel =
                        if (selectedBrandDisplayName != null) {
                            stringResource(R.string.offers_filter_brand_selected, selectedBrandDisplayName)
                        } else {
                            stringResource(R.string.offers_filter_brand_chip)
                        }
                    PrivateSmsFilterChip(
                        selected = selectedBrand != null,
                        onClick = onOpenBrandPicker,
                        label = { Text(text = brandChipLabel) },
                        role = Role.Button,
                        modifier = Modifier.testTag(OffersTestTags.BRAND_FILTER_CHIP),
                    )
                }
            }
        },
    ) {
        categories.forEach { category ->
            val isSelected = selectedCategory == category
            val label = offerCategoryLabel(category)
            RadioChip(
                selected = isSelected,
                onClick = { onSelectCategory(category) },
                label = { Text(text = label) },
                modifier = Modifier.testTag(OffersTestTags.categoryFilterChip(category)),
            )
        }
    }
}

@Composable
internal fun OffersSortSheet(
    selectedSort: OfferSortOption,
    onSelectSort: (OfferSortOption) -> Unit,
    onDismiss: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = OffersTestTags.SORT_SHEET,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.offers_sort_sheet_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .testTag(OffersTestTags.SORT_OPTIONS_GROUP),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OfferSortOption.entries.forEach { option ->
                    PickerSheetOptionRow(
                        label = stringResource(option.labelRes),
                        selected = selectedSort == option,
                        onClick = { onSelectSort(option) },
                        testTag = OffersTestTags.sortOptionRow(option),
                    )
                }
            }
        }
    }
}

@Composable
internal fun OffersBrandFilterSheet(
    brands: List<OfferBrandOption>,
    selectedBrand: String?,
    onSelectBrand: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = OffersTestTags.BRAND_FILTER_SHEET,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.offers_filter_brand_sheet_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .testTag("offers_brand_filter_options_group"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PickerSheetOptionRow(
                    label = stringResource(R.string.offers_filter_all_brands),
                    selected = selectedBrand == null,
                    onClick = { onSelectBrand(null) },
                    testTag = OffersTestTags.brandFilterChip("all"),
                )
                brands.forEach { brand ->
                    PickerSheetOptionRow(
                        label = brand.displayName,
                        selected = selectedBrand == brand.normalizedKey,
                        onClick = { onSelectBrand(brand.normalizedKey) },
                        testTag = OffersTestTags.brandFilterChip(brand.normalizedKey),
                        offerCount = brand.offerCount,
                        countBadgeTestTag = OffersTestTags.brandFilterCountBadge(brand.normalizedKey),
                    )
                }
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun PickerSheetOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    offerCount: Int? = null,
    countBadgeTestTag: String? = null,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color =
            if (selected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLowest
            },
        border =
            BorderStroke(
                width = if (selected) 1.5.dp else 1.dp,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        LocalPrivateSmsExtendedColors.current.controlBorder
                    },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .clickable(role = Role.RadioButton, onClick = onClick)
                .semantics { this.selected = selected }
                .testTag(testTag),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                modifier = Modifier.weight(1f),
            )
            if (offerCount != null) {
                BrandOfferCountBadge(
                    offerCount = offerCount,
                    selected = selected,
                    testTag = countBadgeTestTag,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun BrandOfferCountBadge(
    offerCount: Int,
    selected: Boolean,
    testTag: String?,
) {
    val countCd = pluralStringResource(R.plurals.offers_merchant_group_offer_count, offerCount, offerCount)
    Surface(
        shape = CircleShape,
        color =
            if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
        modifier =
            Modifier
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .clearAndSetSemantics { contentDescription = countCd },
    ) {
        Text(
            text = offerCount.toString(),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun offerCategoryLabel(category: OfferCategory): String =
    when (category) {
        OfferCategory.FOOD_AND_DINING -> stringResource(R.string.offers_category_food)
        OfferCategory.SHOPPING -> stringResource(R.string.offers_category_shopping)
        OfferCategory.TRAVEL -> stringResource(R.string.offers_category_travel)
        OfferCategory.ELECTRONICS -> stringResource(R.string.offers_category_electronics)
        OfferCategory.ENTERTAINMENT -> stringResource(R.string.offers_category_entertainment)
        OfferCategory.OTHER -> stringResource(R.string.offers_category_other)
    }
