@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialog
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialogCopy
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateRangeDialogTags
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderOptionChip
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.resolveCustomFolderPresentations
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.launch
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal data class OfflineSearchFilterCallbacks(
    val onToggleCategoryFilter: ((SmsCategory) -> Unit)? = null,
    val onSetDirectionFilter: ((SearchDirectionFilter) -> Unit)? = null,
    val onSetArchiveFilter: ((SearchArchiveFilter) -> Unit)? = null,
    val onSetCustomFolderFilter: ((String?) -> Unit)? = null,
    val onSetMediaFilter: ((SearchMediaFilter) -> Unit)? = null,
    val onCycleMediaFilter: (() -> Unit)? = null,
    val onSetSenderTypeFilter: ((SearchSenderTypeFilter) -> Unit)? = null,
    val onSetDateRange: ((SearchDateRange) -> Unit)? = null,
    val onCycleDateRange: (() -> Unit)? = null,
    val onSetCustomDateRange: ((Long?, Long?) -> Unit)? = null,
    val onSetSimFilter: ((SearchSimFilter) -> Unit)? = null,
    val onCycleSimFilter: (() -> Unit)? = null,
    val onToggleStarredOnly: (() -> Unit)? = null,
    val onToggleUnreadOnly: (() -> Unit)? = null,
    val onToggleDraftsOnly: (() -> Unit)? = null,
    val onToggleFailedOnly: (() -> Unit)? = null,
    val onToggleLinksOnly: (() -> Unit)? = null,
    val onToggleAmountOnly: (() -> Unit)? = null,
    val onSetAmountRange: ((Double?, Double?) -> Unit)? = null,
    val onSetAmountCurrency: ((String?) -> Unit)? = null,
    val onClearAmountFilter: (() -> Unit)? = null,
    val onContactFilterChange: ((String) -> Unit)? = null,
    val onSelectContactSuggestion: ((SearchContactSuggestion) -> Unit)? = null,
    val onClearFilters: (() -> Unit)? = null,
) {
    val hasAnyFilterCallback: Boolean
        get() =
            onToggleCategoryFilter != null ||
                onSetDirectionFilter != null ||
                onSetArchiveFilter != null ||
                onSetCustomFolderFilter != null ||
                onSetMediaFilter != null ||
                onCycleMediaFilter != null ||
                onSetSenderTypeFilter != null ||
                onSetDateRange != null ||
                onCycleDateRange != null ||
                onSetCustomDateRange != null ||
                onSetSimFilter != null ||
                onCycleSimFilter != null ||
                onToggleStarredOnly != null ||
                onToggleUnreadOnly != null ||
                onToggleDraftsOnly != null ||
                onToggleFailedOnly != null ||
                onToggleLinksOnly != null ||
                onToggleAmountOnly != null ||
                onSetAmountRange != null ||
                onSetAmountCurrency != null ||
                onClearAmountFilter != null ||
                onContactFilterChange != null ||
                onSelectContactSuggestion != null ||
                onClearFilters != null
}

@Suppress("LongParameterList")
@Composable
internal fun OfflineSearchFiltersBottomSheet(
    filters: SearchFilterCriteria,
    isDualSimAvailable: Boolean,
    isContactsPermissionGranted: Boolean,
    isContactsPermissionPermanentlyDenied: Boolean = false,
    onRequestContactsPermission: (() -> Unit)? = null,
    availableCustomFolders: List<String> = emptyList(),
    availableCustomFolderOptions: List<CustomFolderPresentation> = emptyList(),
    suggestedContacts: List<SearchContactSuggestion> = emptyList(),
    filterSheetContactSuggestions: List<SearchContactSuggestion> = emptyList(),
    filterSheetContactSuggestionsScopeHint: ContactSuggestionScopeHint? = null,
    callbacks: OfflineSearchFilterCallbacks,
    onDismissRequest: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val (normalizedMin, normalizedMax) = normalizeAmountBounds(filters.minAmount, filters.maxAmount)
    var minText by rememberSaveable { mutableStateOf(formatEditableAmountBound(normalizedMin, locale)) }
    var maxText by rememberSaveable { mutableStateOf(formatEditableAmountBound(normalizedMax, locale)) }

    LaunchedEffect(normalizedMin, normalizedMax, locale) {
        if (resolveLocalDraftAmountBounds(minText, maxText, locale) != (normalizedMin to normalizedMax)) {
            minText = formatEditableAmountBound(normalizedMin, locale)
            maxText = formatEditableAmountBound(normalizedMax, locale)
        }
    }

    val invalidError = stringResource(R.string.offline_search_filter_amount_invalid_error)
    val amountDraftEvaluation =
        evaluateAmountRangeDraft(
            minText = minText,
            maxText = maxText,
            appliedBounds = normalizedMin to normalizedMax,
            locale = locale,
            invalidError = invalidError,
        )
    val amountInputsBringIntoViewRequester = remember { BringIntoViewRequester() }
    val coroutineScope = rememberCoroutineScope()
    val commitValidAmountDraftIfChanged: () -> Unit = {
        val onSetAmountRange = callbacks.onSetAmountRange
        if (onSetAmountRange != null && amountDraftEvaluation.isApplyEnabled) {
            amountDraftEvaluation.validDraftBounds?.let { (minVal, maxVal) ->
                onSetAmountRange(minVal, maxVal)
            }
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = {
            commitValidAmountDraftIfChanged()
            onDismissRequest()
        },
        testTag = "offline_search_filters_sheet",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FilterSheetHeader(
                hasActiveFilters = filters.hasActiveFilters,
                onClearFilters = callbacks.onClearFilters,
            )

            DestinationFilterSection(
                selectedCategory = filters.category,
                selectedCustomFolderName = filters.customFolderName,
                availableCustomFolders = availableCustomFolders,
                availableCustomFolderOptions = availableCustomFolderOptions,
                onToggleCategoryFilter = callbacks.onToggleCategoryFilter,
                onSetCustomFolderFilter = callbacks.onSetCustomFolderFilter,
            )

            ArchiveFilterSection(
                selectedArchiveFilter = filters.archiveFilter,
                onSetArchiveFilter = callbacks.onSetArchiveFilter,
            )

            DirectionFilterSection(
                selectedDirection = filters.directionFilter,
                onSetDirectionFilter = callbacks.onSetDirectionFilter,
            )

            MediaFilterSection(
                selectedMedia = filters.mediaFilter,
                onSetMediaFilter = callbacks.onSetMediaFilter,
                onCycleMediaFilter = callbacks.onCycleMediaFilter,
            )

            SenderTypeFilterSection(
                selectedSenderType = filters.senderTypeFilter,
                isContactsPermissionGranted = isContactsPermissionGranted,
                isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
                onRequestContactsPermission = onRequestContactsPermission,
                onSetSenderTypeFilter = callbacks.onSetSenderTypeFilter,
            )

            DateRangeFilterSection(
                selectedDateRange = filters.dateRange,
                customStartMillis = filters.customStartMillis,
                customEndMillis = filters.customEndMillis,
                onSetDateRange = callbacks.onSetDateRange,
                onCycleDateRange = callbacks.onCycleDateRange,
                onSetCustomDateRange = callbacks.onSetCustomDateRange,
            )

            if (isDualSimAvailable) {
                SimFilterSection(
                    selectedSim = filters.simFilter,
                    onSetSimFilter = callbacks.onSetSimFilter,
                    onCycleSimFilter = callbacks.onCycleSimFilter,
                )
            }

            StatusAndContentFilterSection(
                filters = filters,
                callbacks = callbacks,
            )

            AmountFilterSection(
                filters = filters,
                normalizedMin = normalizedMin,
                normalizedMax = normalizedMax,
                minText = minText,
                maxText = maxText,
                onMinTextChange = { minText = it },
                onMaxTextChange = { maxText = it },
                evaluation = amountDraftEvaluation,
                amountInputsBringIntoViewRequester = amountInputsBringIntoViewRequester,
                callbacks = callbacks,
            )

            SenderTextFilterSection(
                contactFilter = filters.contactFilter,
                suggestedContacts = suggestedContacts,
                filterSheetContactSuggestions = filterSheetContactSuggestions,
                filterSheetContactSuggestionsScopeHint = filterSheetContactSuggestionsScopeHint,
                isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
                onRequestContactsPermission = onRequestContactsPermission,
                onContactFilterChange = callbacks.onContactFilterChange,
                onSelectContactSuggestion = callbacks.onSelectContactSuggestion,
            )

            HorizontalDivider()

            Button(
                onClick = {
                    if (callbacks.onSetAmountRange != null && amountDraftEvaluation.hasError) {
                        coroutineScope.launch {
                            amountInputsBringIntoViewRequester.bringIntoView()
                        }
                    } else {
                        commitValidAmountDraftIfChanged()
                        onDismissRequest()
                    }
                },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("search_sheet_done_button"),
            ) {
                Text(stringResource(R.string.offline_search_filters_sheet_done))
            }
        }
    }
}

@Composable
private fun FilterSheetHeader(
    hasActiveFilters: Boolean,
    onClearFilters: (() -> Unit)?,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.offline_search_filters_sheet_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        if (hasActiveFilters && onClearFilters != null) {
            TextButton(
                onClick = onClearFilters,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_sheet_reset_filters"),
            ) {
                Text(stringResource(R.string.offline_search_filter_reset))
            }
        }
    }
}

@Composable
private fun FilterSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() },
    )
}

private data class BuiltInCategoryOption(
    val category: SmsCategory,
    val labelRes: Int,
    val testTag: String,
)

private val BUILT_IN_CATEGORY_OPTIONS =
    listOf(
        BuiltInCategoryOption(
            category = SmsCategory.TRANSACTIONS,
            labelRes = R.string.offline_search_filter_transactions,
            testTag = "search_filter_transactions",
        ),
        BuiltInCategoryOption(
            category = SmsCategory.PROMOTIONS,
            labelRes = R.string.offline_search_filter_promotions,
            testTag = "search_filter_promotions",
        ),
        BuiltInCategoryOption(
            category = SmsCategory.PERSONAL,
            labelRes = R.string.offline_search_filter_personal,
            testTag = "search_filter_personal",
        ),
    )

@Composable
private fun DestinationFilterSection(
    selectedCategory: SmsCategory?,
    selectedCustomFolderName: String?,
    availableCustomFolders: List<String>,
    availableCustomFolderOptions: List<CustomFolderPresentation>,
    onToggleCategoryFilter: ((SmsCategory) -> Unit)?,
    onSetCustomFolderFilter: ((String?) -> Unit)?,
) {
    val normalizedFolders =
        remember(availableCustomFolderOptions, availableCustomFolders) {
            resolveCustomFolderPresentations(
                styledFolders = availableCustomFolderOptions,
                fallbackNames = availableCustomFolders,
            )
        }
    val trimmedSelectedFolder = selectedCustomFolderName?.trim()?.takeIf { it.isNotEmpty() }
    val effectiveCategory = if (trimmedSelectedFolder != null) null else selectedCategory
    val isAnySelected = effectiveCategory == null && trimmedSelectedFolder == null
    val sectionTitleRes =
        if (normalizedFolders.isNotEmpty()) {
            R.string.offline_search_filters_section_destination
        } else {
            R.string.offline_search_filters_section_category
        }

    Column(
        modifier = Modifier.testTag("search_filter_destination_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterSectionTitle(stringResource(sectionTitleRes))
        FlowRow(
            modifier =
                Modifier
                    .selectableGroup()
                    .testTag("search_filter_destination_group"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsFilterChip(
                selected = isAnySelected,
                onClick = {
                    if (selectedCategory != null) {
                        onToggleCategoryFilter?.invoke(selectedCategory)
                    }
                    if (trimmedSelectedFolder != null) {
                        onSetCustomFolderFilter?.invoke(null)
                    }
                },
                enabled = onToggleCategoryFilter != null || onSetCustomFolderFilter != null,
                role = Role.RadioButton,
                label = { Text(stringResource(R.string.offline_search_filter_destination_any)) },
                modifier = Modifier.testTag("search_filter_destination_any"),
            )
            for (option in BUILT_IN_CATEGORY_OPTIONS) {
                PrivateSmsFilterChip(
                    selected = effectiveCategory == option.category,
                    onClick = { onToggleCategoryFilter?.invoke(option.category) },
                    enabled = onToggleCategoryFilter != null,
                    role = Role.RadioButton,
                    label = { Text(stringResource(option.labelRes)) },
                    modifier = Modifier.testTag(option.testTag),
                )
            }
            for (folder in normalizedFolders) {
                val isSelected =
                    trimmedSelectedFolder != null &&
                        trimmedSelectedFolder.equals(folder.displayName, ignoreCase = true)
                CustomFolderOptionChip(
                    folder = folder,
                    selected = isSelected,
                    onClick = {
                        onSetCustomFolderFilter?.invoke(if (isSelected) null else folder.displayName)
                    },
                    enabled = onSetCustomFolderFilter != null,
                    modifier =
                        Modifier.testTag(
                            "search_filter_custom_folder_${folder.displayName.lowercase(Locale.ROOT)}",
                        ),
                )
            }
        }
    }
}

@Composable
private fun ArchiveFilterSection(
    selectedArchiveFilter: SearchArchiveFilter,
    onSetArchiveFilter: ((SearchArchiveFilter) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_archive))
        FlowRow(
            modifier =
                Modifier
                    .selectableGroup()
                    .testTag("search_filter_archive_group"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in SearchArchiveFilter.entries) {
                val isSelected = selectedArchiveFilter == option
                val stateDesc =
                    stringResource(
                        if (isSelected) {
                            R.string.offline_search_filter_archive_selected_state
                        } else {
                            R.string.offline_search_filter_archive_unselected_state
                        },
                    )
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onSetArchiveFilter?.invoke(option) },
                    enabled = onSetArchiveFilter != null,
                    role = Role.RadioButton,
                    label = { Text(stringResource(option.labelRes)) },
                    modifier =
                        Modifier
                            .semantics { stateDescription = stateDesc }
                            .testTag(option.testTag),
                )
            }
        }
    }
}

@Composable
private fun DirectionFilterSection(
    selectedDirection: SearchDirectionFilter,
    onSetDirectionFilter: ((SearchDirectionFilter) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_direction))
        FlowRow(
            modifier =
                Modifier
                    .selectableGroup()
                    .testTag("search_filter_direction_group"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in SearchDirectionFilter.entries) {
                PrivateSmsFilterChip(
                    selected = selectedDirection == option,
                    onClick = { onSetDirectionFilter?.invoke(option) },
                    enabled = onSetDirectionFilter != null,
                    role = Role.RadioButton,
                    label = { Text(stringResource(option.labelRes)) },
                    modifier = Modifier.testTag(option.testTag),
                )
            }
        }
    }
}

@Composable
private fun MediaFilterSection(
    selectedMedia: SearchMediaFilter,
    onSetMediaFilter: ((SearchMediaFilter) -> Unit)?,
    onCycleMediaFilter: (() -> Unit)?,
) {
    val enabled = onSetMediaFilter != null || onCycleMediaFilter != null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_media))
        FlowRow(
            modifier =
                Modifier
                    .selectableGroup()
                    .testTag("search_filter_media_group"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in SearchMediaFilter.entries) {
                PrivateSmsFilterChip(
                    selected = selectedMedia == option,
                    onClick = {
                        if (onSetMediaFilter != null) {
                            onSetMediaFilter(option)
                        } else {
                            onCycleMediaFilter?.invoke()
                        }
                    },
                    enabled = enabled,
                    role = Role.RadioButton,
                    label = { Text(stringResource(option.labelRes)) },
                    modifier = Modifier.testTag(option.testTag),
                )
            }
        }
    }
}

@Composable
private fun SenderTypeFilterSection(
    selectedSenderType: SearchSenderTypeFilter,
    isContactsPermissionGranted: Boolean,
    isContactsPermissionPermanentlyDenied: Boolean,
    onRequestContactsPermission: (() -> Unit)?,
    onSetSenderTypeFilter: ((SearchSenderTypeFilter) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_sender_type))
        FlowRow(
            modifier =
                Modifier
                    .selectableGroup()
                    .testTag("search_filter_sender_type_group"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in SearchSenderTypeFilter.entries) {
                PrivateSmsFilterChip(
                    selected = selectedSenderType == option,
                    onClick = { onSetSenderTypeFilter?.invoke(option) },
                    enabled = onSetSenderTypeFilter != null,
                    role = Role.RadioButton,
                    label = { Text(stringResource(option.labelRes)) },
                    modifier = Modifier.testTag(option.testTag),
                )
            }
        }
        if (!isContactsPermissionGranted) {
            ContactsPermissionGuidanceNote(
                isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
                onRequestContactsPermission = onRequestContactsPermission,
            )
        }
    }
}

@Composable
internal fun ContactsPermissionGuidanceNote(
    isContactsPermissionPermanentlyDenied: Boolean = false,
    onRequestContactsPermission: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    AccessibleStatusBanner(
        message = stringResource(R.string.offline_search_sender_type_contacts_guidance),
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = Icons.Outlined.Info,
        leadingIconContentDescription = null,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.testTag("search_sender_type_permission_guidance"),
        actionsContent =
            onRequestContactsPermission?.let { onRequest ->
                {
                    PrivateSmsOutlinedButton(
                        onClick = onRequest,
                        modifier = Modifier.testTag("search_sender_type_grant_contacts_button"),
                    ) {
                        Text(
                            text =
                                if (isContactsPermissionPermanentlyDenied) {
                                    stringResource(R.string.offline_search_sender_type_open_settings_cta)
                                } else {
                                    stringResource(R.string.offline_search_sender_type_grant_contacts_cta)
                                },
                        )
                    }
                }
            },
    )
}

@Composable
private fun DateRangeFilterSection(
    selectedDateRange: SearchDateRange,
    customStartMillis: Long?,
    customEndMillis: Long?,
    onSetDateRange: ((SearchDateRange) -> Unit)?,
    onCycleDateRange: (() -> Unit)?,
    onSetCustomDateRange: ((Long?, Long?) -> Unit)?,
) {
    val hasCustomDates = customStartMillis != null || customEndMillis != null
    val presetEnabled = onSetDateRange != null || onCycleDateRange != null

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_date))
        FlowRow(
            modifier =
                Modifier
                    .selectableGroup()
                    .testTag("search_filter_date_group"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in SearchDateRange.entries) {
                val isSelected = !hasCustomDates && selectedDateRange == option
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = {
                        if (onSetDateRange != null) {
                            onSetDateRange(option)
                        } else {
                            onCycleDateRange?.invoke()
                        }
                    },
                    enabled = presetEnabled,
                    role = Role.RadioButton,
                    label = { Text(stringResource(option.labelRes)) },
                    modifier = Modifier.testTag(option.testTag),
                )
            }
        }
        if (onSetCustomDateRange != null) {
            CustomDateBoundsPickerControls(
                customStartMillis = customStartMillis,
                customEndMillis = customEndMillis,
                onSetCustomDateRange = onSetCustomDateRange,
            )
        }
    }
}

@Composable
private fun CustomDateBoundsPickerControls(
    customStartMillis: Long?,
    customEndMillis: Long?,
    onSetCustomDateRange: (Long?, Long?) -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val (normalizedStart, normalizedEnd) = normalizeDateBounds(customStartMillis, customEndMillis)
    val hasCustomDates = normalizedStart != null || normalizedEnd != null
    var showDateRangeDialog by rememberSaveable { mutableStateOf(false) }

    val startText =
        normalizedStart?.let { millis ->
            remember(millis, locale) { formatLocalizedDate(millis, locale = locale) }
        }
    val endText =
        normalizedEnd?.let { millis ->
            remember(millis, locale) { formatLocalizedDate(millis, locale = locale) }
        }
    val rangeButtonLabel =
        when {
            startText != null && endText != null ->
                stringResource(R.string.offline_search_custom_date_summary_range, startText, endText)
            startText != null ->
                stringResource(R.string.offline_search_custom_date_summary_from, startText)
            endText != null ->
                stringResource(R.string.offline_search_custom_date_summary_until, endText)
            else -> stringResource(R.string.offline_search_filter_custom_dates)
        }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsOutlinedButton(
                onClick = { showDateRangeDialog = true },
                modifier = Modifier.testTag("search_custom_date_range_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DateRange,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp).size(18.dp),
                )
                Text(rangeButtonLabel)
            }
            if (hasCustomDates) {
                TextButton(
                    onClick = { onSetCustomDateRange(null, null) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("search_custom_date_clear"),
                ) {
                    Text(stringResource(R.string.offline_search_custom_date_clear))
                }
            }
        }
    }

    if (showDateRangeDialog) {
        val initialStartUtcMillis =
            remember(customStartMillis) {
                customStartMillis?.let { toUtcDatePickerInitialMillis(it) }
            }
        val initialEndUtcMillis =
            remember(customEndMillis) {
                customEndMillis?.let { toUtcDatePickerInitialMillis(it) }
            }
        SearchCustomDateRangeDialog(
            initialStartUtcMillis = initialStartUtcMillis,
            initialEndUtcMillis = initialEndUtcMillis,
            onDismiss = { showDateRangeDialog = false },
            onSelectAll = {
                showDateRangeDialog = false
                onSetCustomDateRange(null, null)
            },
            onApply = { appliedStartUtcMillis, appliedEndUtcMillis ->
                showDateRangeDialog = false
                val (nextStart, nextEnd) =
                    resolveAppliedCustomDateRange(
                        appliedStartUtcMillis = appliedStartUtcMillis,
                        appliedEndUtcMillis = appliedEndUtcMillis,
                    )
                onSetCustomDateRange(nextStart, nextEnd)
            },
        )
    }
}

@Composable
private fun SearchCustomDateRangeDialog(
    initialStartUtcMillis: Long?,
    initialEndUtcMillis: Long?,
    onDismiss: () -> Unit,
    onSelectAll: () -> Unit,
    onApply: (Long?, Long?) -> Unit,
) {
    CustomDateRangeDialog(
        initialStartEpochMs = initialStartUtcMillis,
        initialEndEpochMs = initialEndUtcMillis,
        onDismiss = onDismiss,
        onApply = onApply,
        onSelectAll = onSelectAll,
        tags =
            CustomDateRangeDialogTags(
                dialogTag = "search_custom_date_picker_dialog",
                pickerTag = "search_custom_date_range_picker",
                startChipTag = "search_custom_date_start_chip",
                endChipTag = "search_custom_date_end_chip",
                errorTextTag = "search_custom_date_error_text",
                helperTextTag = "search_custom_date_helper_text",
                allButtonTag = "search_custom_date_picker_all",
                cancelButtonTag = "search_custom_date_picker_cancel",
                applyButtonTag = "search_custom_date_picker_confirm",
            ),
        copy =
            CustomDateRangeDialogCopy(
                title = stringResource(R.string.offline_search_custom_date_dialog_title),
                openBoundLabel = stringResource(R.string.offline_search_custom_date_open_bound),
                startChipFormatRes = R.string.offline_search_custom_date_start_value,
                endChipFormatRes = R.string.offline_search_custom_date_end_value,
                clearStartContentDescription = stringResource(R.string.offline_search_custom_date_clear_start),
                clearEndContentDescription = stringResource(R.string.offline_search_custom_date_clear_end),
                invertedErrorText = stringResource(R.string.offline_search_custom_date_inverted_error),
                emptyHintText = stringResource(R.string.offline_search_custom_date_empty_hint),
                validHintText = stringResource(R.string.offline_search_custom_date_valid_hint),
                allButtonLabel = stringResource(R.string.offline_search_filter_date_any),
                cancelButtonLabel = stringResource(R.string.offline_search_custom_date_picker_cancel),
                applyButtonLabel = stringResource(R.string.offline_search_custom_date_picker_apply),
            ),
    )
}

@Composable
private fun SimFilterSection(
    selectedSim: SearchSimFilter,
    onSetSimFilter: ((SearchSimFilter) -> Unit)?,
    onCycleSimFilter: (() -> Unit)?,
) {
    val enabled = onSetSimFilter != null || onCycleSimFilter != null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_sim))
        FlowRow(
            modifier =
                Modifier
                    .selectableGroup()
                    .testTag("search_filter_sim_group"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in SearchSimFilter.entries) {
                PrivateSmsFilterChip(
                    selected = selectedSim == option,
                    onClick = {
                        if (onSetSimFilter != null) {
                            onSetSimFilter(option)
                        } else {
                            onCycleSimFilter?.invoke()
                        }
                    },
                    enabled = enabled,
                    role = Role.RadioButton,
                    label = { Text(stringResource(option.labelRes)) },
                    modifier = Modifier.testTag(option.testTag),
                )
            }
        }
    }
}

@Composable
private fun StatusAndContentFilterSection(
    filters: SearchFilterCriteria,
    callbacks: OfflineSearchFilterCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_status))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsFilterChip(
                selected = filters.starredOnly,
                onClick = { callbacks.onToggleStarredOnly?.invoke() },
                enabled = callbacks.onToggleStarredOnly != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.StarOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_starred)) },
                modifier = Modifier.testTag("search_filter_starred"),
            )
            PrivateSmsFilterChip(
                selected = filters.unreadOnly,
                onClick = { callbacks.onToggleUnreadOnly?.invoke() },
                enabled = callbacks.onToggleUnreadOnly != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.MarkEmailUnread,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_unread)) },
                modifier = Modifier.testTag("search_filter_unread"),
            )
            PrivateSmsFilterChip(
                selected = filters.draftsOnly,
                onClick = { callbacks.onToggleDraftsOnly?.invoke() },
                enabled = callbacks.onToggleDraftsOnly != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Drafts,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_drafts)) },
                modifier = Modifier.testTag("search_filter_drafts"),
            )
            PrivateSmsFilterChip(
                selected = filters.failedOnly,
                onClick = { callbacks.onToggleFailedOnly?.invoke() },
                enabled = callbacks.onToggleFailedOnly != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_failed)) },
                modifier = Modifier.testTag("search_filter_failed"),
            )
            PrivateSmsFilterChip(
                selected = filters.linksOnly,
                onClick = { callbacks.onToggleLinksOnly?.invoke() },
                enabled = callbacks.onToggleLinksOnly != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Link,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_links)) },
                modifier = Modifier.testTag("search_filter_links"),
            )
        }
    }
}

private enum class AmountRangePreset(
    val minAmount: Double?,
    val maxAmount: Double?,
    val testTag: String,
) {
    UNDER_500(
        minAmount = null,
        maxAmount = 500.0,
        testTag = "search_filter_amount_preset_under_500",
    ),
    BETWEEN_500_AND_5000(
        minAmount = 500.0,
        maxAmount = 5000.0,
        testTag = "search_filter_amount_preset_500_to_5000",
    ),
    OVER_5000(
        minAmount = 5000.0,
        maxAmount = null,
        testTag = "search_filter_amount_preset_over_5000",
    ),
}

private enum class AmountCurrencyOption(
    val currencyCode: String?,
    val labelRes: Int,
    val testTag: String,
) {
    ANY(
        currencyCode = null,
        labelRes = R.string.offline_search_filter_amount_currency_any,
        testTag = "search_filter_amount_currency_any",
    ),
    INR(
        currencyCode = "INR",
        labelRes = R.string.offline_search_filter_amount_currency_inr,
        testTag = "search_filter_amount_currency_inr",
    ),
    USD(
        currencyCode = "USD",
        labelRes = R.string.offline_search_filter_amount_currency_usd,
        testTag = "search_filter_amount_currency_usd",
    ),
    EUR(
        currencyCode = "EUR",
        labelRes = R.string.offline_search_filter_amount_currency_eur,
        testTag = "search_filter_amount_currency_eur",
    ),
    GBP(
        currencyCode = "GBP",
        labelRes = R.string.offline_search_filter_amount_currency_gbp,
        testTag = "search_filter_amount_currency_gbp",
    ),
}

@Composable
private fun AmountRangePreset.formattedLabel(locale: Locale): String =
    when {
        minAmount != null && maxAmount != null ->
            stringResource(
                R.string.offline_search_filter_amount_preset_between,
                formatAmountFilterNumber(minAmount, locale),
                formatAmountFilterNumber(maxAmount, locale),
            )
        minAmount != null ->
            stringResource(
                R.string.offline_search_filter_amount_preset_over,
                formatAmountFilterNumber(minAmount, locale),
            )
        maxAmount != null ->
            stringResource(
                R.string.offline_search_filter_amount_preset_under,
                formatAmountFilterNumber(maxAmount, locale),
            )
        else -> stringResource(R.string.offline_search_filter_amounts)
    }

internal sealed interface AmountBoundInputResult {
    data class Valid(
        val value: Double?,
    ) : AmountBoundInputResult

    data object Invalid : AmountBoundInputResult
}

internal fun parseAmountBoundInput(
    raw: String,
    locale: Locale = Locale.getDefault(),
): AmountBoundInputResult = SearchAmountParser.parseBoundInput(raw, locale)

internal fun formatEditableAmountBound(
    value: Double?,
    locale: Locale = Locale.getDefault(),
): String {
    if (value == null || !value.isFinite() || value < 0.0) return ""
    val normalized = if (value == 0.0) 0.0 else value
    return if (normalized % 1.0 == 0.0) {
        normalized.toLong().toString()
    } else {
        val decimalSeparator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        normalized
            .toBigDecimal()
            .stripTrailingZeros()
            .toPlainString()
            .replace('.', decimalSeparator)
    }
}

@Composable
private fun AmountFilterSection(
    filters: SearchFilterCriteria,
    normalizedMin: Double?,
    normalizedMax: Double?,
    minText: String,
    maxText: String,
    onMinTextChange: (String) -> Unit,
    onMaxTextChange: (String) -> Unit,
    evaluation: AmountRangeDraftEvaluation,
    amountInputsBringIntoViewRequester: BringIntoViewRequester,
    callbacks: OfflineSearchFilterCallbacks,
) {
    val isAmountFilterActive = filters.hasAmountFilter

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_amounts))
        AmountFilterChipsRow(
            isAmountFilterActive = isAmountFilterActive,
            normalizedMin = normalizedMin,
            normalizedMax = normalizedMax,
            callbacks = callbacks,
        )
        val onSetAmountCurrency = callbacks.onSetAmountCurrency
        if (onSetAmountCurrency != null) {
            AmountCurrencyChipsRow(
                selectedCurrencyCode = filters.normalizedCurrencyCode,
                onSetAmountCurrency = onSetAmountCurrency,
            )
        }
        val onSetAmountRange = callbacks.onSetAmountRange
        if (onSetAmountRange != null) {
            AmountRangeInputsRow(
                minText = minText,
                maxText = maxText,
                onMinTextChange = onMinTextChange,
                onMaxTextChange = onMaxTextChange,
                evaluation = evaluation,
                onSetAmountRange = onSetAmountRange,
                modifier = Modifier.bringIntoViewRequester(amountInputsBringIntoViewRequester),
            )
        }
    }
}

@Composable
private fun AmountCurrencyChipsRow(
    selectedCurrencyCode: String?,
    onSetAmountCurrency: (String?) -> Unit,
) {
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        groupModifier = Modifier.testTag("search_filter_amount_currency_group"),
        horizontalSpacing = 8.dp,
        verticalSpacing = 8.dp,
    ) {
        for (option in AmountCurrencyOption.entries) {
            val isSelected = selectedCurrencyCode == option.currencyCode
            RadioChip(
                selected = isSelected,
                onClick = { onSetAmountCurrency(option.currencyCode) },
                label = { Text(stringResource(option.labelRes)) },
                modifier = Modifier.testTag(option.testTag),
            )
        }
    }
}

@Composable
private fun AmountFilterChipsRow(
    isAmountFilterActive: Boolean,
    normalizedMin: Double?,
    normalizedMax: Double?,
    callbacks: OfflineSearchFilterCallbacks,
) {
    val locale = LocalLocale.current.platformLocale
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PrivateSmsFilterChip(
            selected = isAmountFilterActive,
            onClick = {
                if (isAmountFilterActive && callbacks.onClearAmountFilter != null) {
                    callbacks.onClearAmountFilter.invoke()
                } else {
                    callbacks.onToggleAmountOnly?.invoke()
                }
            },
            enabled = callbacks.onToggleAmountOnly != null || callbacks.onClearAmountFilter != null,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Payments,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = { Text(stringResource(R.string.offline_search_filter_amounts)) },
            modifier = Modifier.testTag("search_filter_amounts"),
        )
        for (preset in AmountRangePreset.entries) {
            val isSelected = normalizedMin == preset.minAmount && normalizedMax == preset.maxAmount
            PrivateSmsFilterChip(
                selected = isSelected,
                onClick = {
                    if (isSelected) {
                        callbacks.onSetAmountRange?.invoke(null, null)
                    } else {
                        callbacks.onSetAmountRange?.invoke(preset.minAmount, preset.maxAmount)
                    }
                },
                enabled = callbacks.onSetAmountRange != null,
                label = { Text(preset.formattedLabel(locale)) },
                modifier = Modifier.testTag(preset.testTag),
            )
        }
        val canClear = isAmountFilterActive && (callbacks.onClearAmountFilter != null || callbacks.onSetAmountRange != null)
        if (canClear) {
            TextButton(
                onClick = {
                    callbacks.onClearAmountFilter?.invoke()
                        ?: callbacks.onSetAmountRange?.invoke(null, null)
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_amount_clear"),
            ) {
                Text(stringResource(R.string.offline_search_filter_amount_clear))
            }
        }
    }
}

private data class AmountRangeDraftEvaluation(
    val minError: String?,
    val maxError: String?,
    val isInvertedRange: Boolean,
    val validDraftBounds: Pair<Double?, Double?>?,
    val isApplyEnabled: Boolean,
) {
    val hasError: Boolean
        get() = minError != null || maxError != null || isInvertedRange
}

private fun evaluateAmountRangeDraft(
    minText: String,
    maxText: String,
    appliedBounds: Pair<Double?, Double?>,
    locale: Locale,
    invalidError: String,
): AmountRangeDraftEvaluation {
    val parsedMin = parseAmountBoundInput(minText, locale)
    val parsedMax = parseAmountBoundInput(maxText, locale)
    val minError = if (parsedMin is AmountBoundInputResult.Invalid) invalidError else null
    val maxError = if (parsedMax is AmountBoundInputResult.Invalid) invalidError else null
    val minValue = (parsedMin as? AmountBoundInputResult.Valid)?.value
    val maxValue = (parsedMax as? AmountBoundInputResult.Valid)?.value
    val bothValidSyntax = parsedMin is AmountBoundInputResult.Valid && parsedMax is AmountBoundInputResult.Valid
    val isInvertedRange = bothValidSyntax && minValue != null && maxValue != null && minValue > maxValue
    val validDraftBounds = if (bothValidSyntax && !isInvertedRange) minValue to maxValue else null
    val isApplyEnabled = validDraftBounds != null && validDraftBounds != appliedBounds
    return AmountRangeDraftEvaluation(
        minError = minError,
        maxError = maxError,
        isInvertedRange = isInvertedRange,
        validDraftBounds = validDraftBounds,
        isApplyEnabled = isApplyEnabled,
    )
}

@Composable
private fun AmountRangeInputsRow(
    minText: String,
    maxText: String,
    onMinTextChange: (String) -> Unit,
    onMaxTextChange: (String) -> Unit,
    evaluation: AmountRangeDraftEvaluation,
    onSetAmountRange: (Double?, Double?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val onSubmitDraft: () -> Unit = {
        if (!evaluation.hasError) {
            if (evaluation.isApplyEnabled) {
                evaluation.validDraftBounds?.let { (minVal, maxVal) ->
                    onSetAmountRange(minVal, maxVal)
                }
            }
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AmountRangeAdaptiveFields(
            minText = minText,
            maxText = maxText,
            minError = evaluation.minError,
            maxError = evaluation.maxError,
            onMinTextChange = onMinTextChange,
            onMaxTextChange = onMaxTextChange,
            onMaxImeDone = onSubmitDraft,
        )
        if (evaluation.isInvertedRange) {
            Text(
                text = stringResource(R.string.offline_search_filter_amount_inverted_error),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("search_filter_amount_range_error"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Button(
                onClick = { evaluation.validDraftBounds?.let { (minVal, maxVal) -> onSetAmountRange(minVal, maxVal) } },
                enabled = evaluation.isApplyEnabled,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_amount_apply"),
            ) {
                Text(stringResource(R.string.offline_search_filter_amount_apply))
            }
        }
    }
}

@Composable
private fun AmountRangeAdaptiveFields(
    minText: String,
    maxText: String,
    minError: String?,
    maxError: String?,
    onMinTextChange: (String) -> Unit,
    onMaxTextChange: (String) -> Unit,
    onMaxImeDone: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    val maxFocusRequester = remember { FocusRequester() }
    val minKeyboardActions =
        remember(maxFocusRequester) {
            KeyboardActions(onNext = { maxFocusRequester.requestFocus() })
        }
    val maxKeyboardActions =
        remember(onMaxImeDone) {
            KeyboardActions(onDone = { onMaxImeDone() })
        }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val shouldStackVertically =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
            )
        if (shouldStackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AmountBoundTextField(
                    value = minText,
                    onValueChange = onMinTextChange,
                    label = stringResource(R.string.offline_search_filter_amount_min_label),
                    placeholder = stringResource(R.string.offline_search_filter_amount_min_placeholder),
                    errorMessage = minError,
                    imeAction = ImeAction.Next,
                    keyboardActions = minKeyboardActions,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("search_filter_amount_min_input"),
                )
                AmountBoundTextField(
                    value = maxText,
                    onValueChange = onMaxTextChange,
                    label = stringResource(R.string.offline_search_filter_amount_max_label),
                    placeholder = stringResource(R.string.offline_search_filter_amount_max_placeholder),
                    errorMessage = maxError,
                    imeAction = ImeAction.Done,
                    keyboardActions = maxKeyboardActions,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(maxFocusRequester)
                            .testTag("search_filter_amount_max_input"),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AmountBoundTextField(
                    value = minText,
                    onValueChange = onMinTextChange,
                    label = stringResource(R.string.offline_search_filter_amount_min_label),
                    placeholder = stringResource(R.string.offline_search_filter_amount_min_placeholder),
                    errorMessage = minError,
                    imeAction = ImeAction.Next,
                    keyboardActions = minKeyboardActions,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("search_filter_amount_min_input"),
                )
                AmountBoundTextField(
                    value = maxText,
                    onValueChange = onMaxTextChange,
                    label = stringResource(R.string.offline_search_filter_amount_max_label),
                    placeholder = stringResource(R.string.offline_search_filter_amount_max_placeholder),
                    errorMessage = maxError,
                    imeAction = ImeAction.Done,
                    keyboardActions = maxKeyboardActions,
                    modifier =
                        Modifier
                            .weight(1f)
                            .focusRequester(maxFocusRequester)
                            .testTag("search_filter_amount_max_input"),
                )
            }
        }
    }
}

@Composable
private fun AmountBoundTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    errorMessage: String?,
    imeAction: ImeAction,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
) {
    PrivateSmsLabeledTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        placeholder = placeholder,
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = imeAction,
            ),
        keyboardActions = keyboardActions,
        errorMessage = errorMessage,
        modifier = modifier,
    )
}

private fun resolveLocalDraftAmountBounds(
    minText: String,
    maxText: String,
    locale: Locale,
): Pair<Double?, Double?>? {
    val parsedMin = parseAmountBoundInput(minText, locale)
    val parsedMax = parseAmountBoundInput(maxText, locale)
    return if (parsedMin is AmountBoundInputResult.Valid && parsedMax is AmountBoundInputResult.Valid) {
        parsedMin.value to parsedMax.value
    } else {
        null
    }
}

@Suppress("LongParameterList")
@Composable
private fun SenderTextFilterSection(
    contactFilter: String,
    suggestedContacts: List<SearchContactSuggestion> = emptyList(),
    filterSheetContactSuggestions: List<SearchContactSuggestion> = emptyList(),
    filterSheetContactSuggestionsScopeHint: ContactSuggestionScopeHint? = null,
    isContactsPermissionPermanentlyDenied: Boolean = false,
    onRequestContactsPermission: (() -> Unit)? = null,
    onContactFilterChange: ((String) -> Unit)?,
    onSelectContactSuggestion: ((SearchContactSuggestion) -> Unit)? = null,
) {
    if (onContactFilterChange == null) return
    val trimmed = contactFilter.trim()
    val rawAutocomplete =
        if (trimmed.isNotEmpty()) {
            filterSheetContactSuggestions
        } else {
            suggestedContacts.take(OfflineSearchViewModel.MAX_FILTER_SHEET_CONTACT_SUGGESTIONS)
        }
    val isExactSingleSelection =
        trimmed.isNotEmpty() &&
            rawAutocomplete.size == 1 &&
            rawAutocomplete.first().filterQueryValue.equals(trimmed, ignoreCase = true)
    val autocompleteSuggestions =
        if (isExactSingleSelection) {
            emptyList()
        } else {
            rawAutocomplete
        }
    val effectiveScopeHint =
        if (trimmed.isNotEmpty() && !isExactSingleSelection) {
            filterSheetContactSuggestionsScopeHint
        } else {
            null
        }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_sender))
        OfflineSearchContactFilterField(
            contactFilter = contactFilter,
            onContactFilterChange = onContactFilterChange,
        )
        if (autocompleteSuggestions.isNotEmpty() || effectiveScopeHint != null) {
            FilterSheetContactAutocompleteList(
                suggestions = autocompleteSuggestions,
                scopeHint = effectiveScopeHint,
                isContactsPermissionPermanentlyDenied = isContactsPermissionPermanentlyDenied,
                onRequestContactsPermission = onRequestContactsPermission,
                onSelectContact = { suggestion ->
                    if (onSelectContactSuggestion != null) {
                        onSelectContactSuggestion(suggestion)
                    } else {
                        onContactFilterChange(suggestion.filterQueryValue)
                    }
                },
            )
        }
    }
}

private val CUSTOM_DATE_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun formatLocalizedDate(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val formatter =
        CUSTOM_DATE_FORMATTERS.computeIfAbsent(locale) { targetLocale ->
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(targetLocale)
        }
    return Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .toLocalDate()
        .format(formatter)
}

internal fun toUtcDatePickerInitialMillis(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Long =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .toLocalDate()
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()

internal fun resolveAppliedCustomDateRange(
    appliedStartUtcMillis: Long?,
    appliedEndUtcMillis: Long?,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Pair<Long?, Long?> {
    val startDate = appliedStartUtcMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    val endDate = appliedEndUtcMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
    val (normalizedStartDate, normalizedEndDate) =
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) {
            endDate to startDate
        } else {
            startDate to endDate
        }
    val startMillis = normalizedStartDate?.atStartOfDay(zoneId)?.toInstant()?.toEpochMilli()
    val endMillis =
        normalizedEndDate
            ?.plusDays(1)
            ?.atStartOfDay(zoneId)
            ?.toInstant()
            ?.toEpochMilli()
            ?.minus(1L)
    return startMillis to endMillis
}

private val SearchArchiveFilter.testTag: String
    get() =
        when (this) {
            SearchArchiveFilter.ALL -> "search_filter_archive_all"
            SearchArchiveFilter.ACTIVE_ONLY -> "search_filter_archive_active"
            SearchArchiveFilter.ARCHIVED_ONLY -> "search_filter_archive_archived"
        }

private val SearchDirectionFilter.testTag: String
    get() =
        when (this) {
            SearchDirectionFilter.ANY -> "search_filter_direction_any"
            SearchDirectionFilter.SENT -> "search_filter_direction_sent"
            SearchDirectionFilter.RECEIVED -> "search_filter_direction_received"
        }

private val SearchMediaFilter.testTag: String
    get() =
        when (this) {
            SearchMediaFilter.ANY -> "search_filter_media_any"
            SearchMediaFilter.IMAGES -> "search_filter_media_images"
            SearchMediaFilter.VIDEOS -> "search_filter_media_videos"
            SearchMediaFilter.ATTACHMENTS -> "search_filter_media_files"
        }

private val SearchSenderTypeFilter.testTag: String
    get() =
        when (this) {
            SearchSenderTypeFilter.ANY -> "search_filter_sender_type_any"
            SearchSenderTypeFilter.KNOWN -> "search_filter_sender_type_known"
            SearchSenderTypeFilter.UNKNOWN -> "search_filter_sender_type_unknown"
        }

private val SearchDateRange.testTag: String
    get() =
        when (this) {
            SearchDateRange.ANY -> "search_filter_date_any"
            SearchDateRange.LAST_7_DAYS -> "search_filter_date_7d"
            SearchDateRange.LAST_30_DAYS -> "search_filter_date_30d"
            SearchDateRange.LAST_90_DAYS -> "search_filter_date_90d"
        }

private val SearchSimFilter.testTag: String
    get() =
        when (this) {
            SearchSimFilter.ANY -> "search_filter_sim_any"
            SearchSimFilter.SIM_1 -> "search_filter_sim_1"
            SearchSimFilter.SIM_2 -> "search_filter_sim_2"
        }
