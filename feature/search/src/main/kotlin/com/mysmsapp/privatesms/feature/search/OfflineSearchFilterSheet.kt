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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CurrencyRupee
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.model.SmsCategory
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
    val onToggleDraftsOnly: (() -> Unit)? = null,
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
                onToggleDraftsOnly != null ||
                onToggleLinksOnly != null ||
                onToggleAmountOnly != null ||
                onContactFilterChange != null ||
                onClearFilters != null
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList")
@Composable
internal fun OfflineSearchFiltersBottomSheet(
    filters: SearchFilterCriteria,
    isDualSimAvailable: Boolean,
    isContactsPermissionGranted: Boolean,
    isContactsPermissionPermanentlyDenied: Boolean = false,
    onRequestContactsPermission: (() -> Unit)? = null,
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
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
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                }.testTag("search_sender_type_permission_guidance"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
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
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (onRequestContactsPermission != null) {
                PrivateSmsOutlinedButton(
                    onClick = onRequestContactsPermission,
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
        }
    }
}

internal enum class CustomDatePickerTarget {
    START,
    END,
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
    val hasCustomDates = customStartMillis != null || customEndMillis != null
    var activePickerTarget by rememberSaveable { mutableStateOf<CustomDatePickerTarget?>(null) }

    val startButtonLabel =
        if (customStartMillis != null) {
            val formatted = remember(customStartMillis, locale) { formatLocalizedDate(customStartMillis, locale = locale) }
            stringResource(R.string.offline_search_custom_date_start_value, formatted)
        } else {
            stringResource(R.string.offline_search_custom_date_start_label)
        }
    val endButtonLabel =
        if (customEndMillis != null) {
            val formatted = remember(customEndMillis, locale) { formatLocalizedDate(customEndMillis, locale = locale) }
            stringResource(R.string.offline_search_custom_date_end_value, formatted)
        } else {
            stringResource(R.string.offline_search_custom_date_end_label)
        }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsOutlinedButton(
                onClick = { activePickerTarget = CustomDatePickerTarget.START },
                modifier = Modifier.testTag("search_custom_date_start_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DateRange,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp).size(18.dp),
                )
                Text(startButtonLabel)
            }
            PrivateSmsOutlinedButton(
                onClick = { activePickerTarget = CustomDatePickerTarget.END },
                modifier = Modifier.testTag("search_custom_date_end_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DateRange,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp).size(18.dp),
                )
                Text(endButtonLabel)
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

    val target = activePickerTarget
    if (target != null) {
        val activeBoundMillis =
            when (target) {
                CustomDatePickerTarget.START -> customStartMillis
                CustomDatePickerTarget.END -> customEndMillis
            }
        val initialSelectedUtcMillis =
            remember(target, activeBoundMillis) {
                activeBoundMillis?.let { toUtcDatePickerInitialMillis(it) }
            }
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialSelectedUtcMillis)
        DatePickerDialog(
            onDismissRequest = { activePickerTarget = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { pickedUtcMillis ->
                            val (nextStart, nextEnd) =
                                resolvePickedCustomDateBounds(
                                    target = target,
                                    pickedUtcDateMillis = pickedUtcMillis,
                                    currentStartMillis = customStartMillis,
                                    currentEndMillis = customEndMillis,
                                )
                            onSetCustomDateRange(nextStart, nextEnd)
                        }
                        activePickerTarget = null
                    },
                    enabled = datePickerState.selectedDateMillis != null,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("search_custom_date_picker_confirm"),
                ) {
                    Text(stringResource(R.string.offline_search_custom_date_picker_ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { activePickerTarget = null },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("search_custom_date_picker_cancel"),
                ) {
                    Text(stringResource(R.string.offline_search_custom_date_picker_cancel))
                }
            },
            modifier = Modifier.testTag("search_custom_date_picker_dialog"),
        ) {
            DatePicker(state = datePickerState)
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
        )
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

internal fun resolvePickedCustomDateBounds(
    target: CustomDatePickerTarget,
    pickedUtcDateMillis: Long,
    currentStartMillis: Long?,
    currentEndMillis: Long?,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Pair<Long?, Long?> {
    val pickedDate = Instant.ofEpochMilli(pickedUtcDateMillis).atZone(ZoneOffset.UTC).toLocalDate()
    return when (target) {
        CustomDatePickerTarget.START -> {
            val startMillis = pickedDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
            if (currentEndMillis != null && startMillis > currentEndMillis) {
                val earlierDate = Instant.ofEpochMilli(currentEndMillis).atZone(zoneId).toLocalDate()
                val normalizedStart = earlierDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val normalizedEnd =
                    pickedDate
                        .plusDays(1)
                        .atStartOfDay(zoneId)
                        .toInstant()
                        .toEpochMilli() - 1L
                normalizedStart to normalizedEnd
            } else {
                startMillis to currentEndMillis
            }
        }
        CustomDatePickerTarget.END -> {
            val endMillis =
                pickedDate
                    .plusDays(1)
                    .atStartOfDay(zoneId)
                    .toInstant()
                    .toEpochMilli() - 1L
            if (currentStartMillis != null && endMillis < currentStartMillis) {
                val laterDate = Instant.ofEpochMilli(currentStartMillis).atZone(zoneId).toLocalDate()
                val normalizedStart = pickedDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val normalizedEnd =
                    laterDate
                        .plusDays(1)
                        .atStartOfDay(zoneId)
                        .toInstant()
                        .toEpochMilli() - 1L
                normalizedStart to normalizedEnd
            } else {
                currentStartMillis to endMillis
            }
        }
    }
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
