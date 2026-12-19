@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.search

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CurrencyRupee
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.model.SmsCategory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

internal data class OfflineSearchFilterCallbacks(
    val onToggleCategoryFilter: ((SmsCategory) -> Unit)? = null,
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
    val onToggleLinksOnly: (() -> Unit)? = null,
    val onToggleAmountOnly: (() -> Unit)? = null,
    val onContactFilterChange: ((String) -> Unit)? = null,
    val onClearFilters: (() -> Unit)? = null,
) {
    val hasAnyFilterCallback: Boolean
        get() =
            onToggleCategoryFilter != null ||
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
                onToggleLinksOnly != null ||
                onToggleAmountOnly != null ||
                onContactFilterChange != null ||
                onClearFilters != null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OfflineSearchFiltersBottomSheet(
    filters: SearchFilterCriteria,
    isDualSimAvailable: Boolean,
    isContactsPermissionGranted: Boolean,
    callbacks: OfflineSearchFilterCallbacks,
    onDismissRequest: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismissRequest,
        testTag = "offline_search_filters_sheet",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FilterSheetHeader(
                hasActiveFilters = filters.hasActiveFilters,
                onClearFilters = callbacks.onClearFilters,
                onDismissRequest = onDismissRequest,
            )

            CategoryFilterSection(
                selectedCategory = filters.category,
                onToggleCategoryFilter = callbacks.onToggleCategoryFilter,
            )

            MediaFilterSection(
                selectedMedia = filters.mediaFilter,
                onSetMediaFilter = callbacks.onSetMediaFilter,
                onCycleMediaFilter = callbacks.onCycleMediaFilter,
            )

            SenderTypeFilterSection(
                selectedSenderType = filters.senderTypeFilter,
                isContactsPermissionGranted = isContactsPermissionGranted,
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

            SenderTextFilterSection(
                contactFilter = filters.contactFilter,
                onContactFilterChange = callbacks.onContactFilterChange,
            )

            HorizontalDivider()

            Button(
                onClick = onDismissRequest,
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
    onDismissRequest: () -> Unit,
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
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
            TextButton(
                onClick = onDismissRequest,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.offline_search_filters_sheet_done))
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

@Composable
private fun CategoryFilterSection(
    selectedCategory: SmsCategory?,
    onToggleCategoryFilter: ((SmsCategory) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_category))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsFilterChip(
                selected = selectedCategory == SmsCategory.TRANSACTIONS,
                onClick = { onToggleCategoryFilter?.invoke(SmsCategory.TRANSACTIONS) },
                enabled = onToggleCategoryFilter != null,
                label = { Text(stringResource(R.string.offline_search_filter_transactions)) },
                modifier = Modifier.testTag("search_filter_transactions"),
            )
            PrivateSmsFilterChip(
                selected = selectedCategory == SmsCategory.PROMOTIONS,
                onClick = { onToggleCategoryFilter?.invoke(SmsCategory.PROMOTIONS) },
                enabled = onToggleCategoryFilter != null,
                label = { Text(stringResource(R.string.offline_search_filter_promotions)) },
                modifier = Modifier.testTag("search_filter_promotions"),
            )
            PrivateSmsFilterChip(
                selected = selectedCategory == SmsCategory.PERSONAL,
                onClick = { onToggleCategoryFilter?.invoke(SmsCategory.PERSONAL) },
                enabled = onToggleCategoryFilter != null,
                label = { Text(stringResource(R.string.offline_search_filter_personal)) },
                modifier = Modifier.testTag("search_filter_personal"),
            )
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
            ContactsPermissionGuidanceNote()
        }
    }
}

@Composable
internal fun ContactsPermissionGuidanceNote(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                }.testTag("search_sender_type_permission_guidance"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.offline_search_sender_type_contacts_guidance),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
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
    var startDateInput by rememberSaveable(customStartMillis) {
        mutableStateOf(customStartMillis?.let(::formatIsoDate).orEmpty())
    }
    var endDateInput by rememberSaveable(customEndMillis) {
        mutableStateOf(customEndMillis?.let(::formatIsoDate).orEmpty())
    }
    var invalidDateInput by rememberSaveable { mutableStateOf(false) }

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
                        invalidDateInput = false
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
            CustomDateBoundsInputs(
                startDateInput = startDateInput,
                endDateInput = endDateInput,
                invalidDateInput = invalidDateInput,
                hasCustomDates = hasCustomDates,
                onStartDateChange = {
                    startDateInput = it
                    invalidDateInput = false
                },
                onEndDateChange = {
                    endDateInput = it
                    invalidDateInput = false
                },
                onApply = {
                    val parsed = parseCustomDateInputs(startDateInput, endDateInput)
                    if (parsed == null) {
                        invalidDateInput = true
                    } else {
                        invalidDateInput = false
                        onSetCustomDateRange(parsed.first, parsed.second)
                    }
                },
                onClear = {
                    startDateInput = ""
                    endDateInput = ""
                    invalidDateInput = false
                    onSetCustomDateRange(null, null)
                },
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun CustomDateBoundsInputs(
    startDateInput: String,
    endDateInput: String,
    invalidDateInput: Boolean,
    hasCustomDates: Boolean,
    onStartDateChange: (String) -> Unit,
    onEndDateChange: (String) -> Unit,
    onApply: () -> Unit,
    onClear: () -> Unit,
) {
    val invalidDateMessage = stringResource(R.string.offline_search_custom_date_invalid)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PrivateSmsLabeledTextField(
            value = startDateInput,
            onValueChange = onStartDateChange,
            label = stringResource(R.string.offline_search_custom_date_start_label),
            singleLine = true,
            isError = invalidDateInput,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (invalidDateInput) {
                            base.semantics { error(invalidDateMessage) }
                        } else {
                            base
                        }
                    }.testTag("search_custom_date_start_input"),
        )
        PrivateSmsLabeledTextField(
            value = endDateInput,
            onValueChange = onEndDateChange,
            label = stringResource(R.string.offline_search_custom_date_end_label),
            singleLine = true,
            errorMessage = if (invalidDateInput) invalidDateMessage else null,
            errorTestTag = "search_custom_date_error",
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("search_custom_date_end_input"),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onApply,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_custom_date_apply"),
            ) {
                Text(stringResource(R.string.offline_search_custom_date_apply))
            }
            if (hasCustomDates || startDateInput.isNotBlank() || endDateInput.isNotBlank()) {
                TextButton(
                    onClick = onClear,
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
            PrivateSmsFilterChip(
                selected = filters.amountOnly,
                onClick = { callbacks.onToggleAmountOnly?.invoke() },
                enabled = callbacks.onToggleAmountOnly != null,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.CurrencyRupee,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_amounts)) },
                modifier = Modifier.testTag("search_filter_amounts"),
            )
        }
    }
}

@Composable
private fun SenderTextFilterSection(
    contactFilter: String,
    onContactFilterChange: ((String) -> Unit)?,
) {
    if (onContactFilterChange == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterSectionTitle(stringResource(R.string.offline_search_filters_section_sender))
        OfflineSearchContactFilterField(
            contactFilter = contactFilter,
            onContactFilterChange = onContactFilterChange,
            onClose = {},
        )
    }
}

internal fun formatIsoDate(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zoneId)
        .toLocalDate()
        .toString()

internal fun parseCustomDateInputs(
    startInput: String,
    endInput: String,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Pair<Long?, Long?>? {
    val trimmedStart = startInput.trim()
    val trimmedEnd = endInput.trim()
    val startMillis =
        if (trimmedStart.isEmpty()) {
            null
        } else {
            parseIsoDateStartMillis(trimmedStart, zoneId) ?: return null
        }
    val endMillis =
        if (trimmedEnd.isEmpty()) {
            null
        } else {
            parseIsoDateEndMillis(trimmedEnd, zoneId) ?: return null
        }
    return normalizeDateBounds(startMillis, endMillis)
}

private fun parseIsoDateStartMillis(
    isoDate: String,
    zoneId: ZoneId,
): Long? =
    try {
        LocalDate
            .parse(isoDate)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }

private fun parseIsoDateEndMillis(
    isoDate: String,
    zoneId: ZoneId,
): Long? =
    try {
        LocalDate
            .parse(isoDate)
            .plusDays(1)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli() - 1L
    } catch (_: DateTimeParseException) {
        null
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
