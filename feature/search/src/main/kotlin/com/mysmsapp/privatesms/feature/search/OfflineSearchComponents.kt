package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CurrencyRupee
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.SmsCategory
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
            shape = RoundedCornerShape(999.dp),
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

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun OfflineSearchFilterRow(
    filters: SearchFilterCriteria,
    isDualSimAvailable: Boolean,
    onToggleCategoryFilter: (SmsCategory) -> Unit,
    onCycleDateRange: () -> Unit,
    onCycleSimFilter: () -> Unit,
    onToggleAmountOnly: () -> Unit,
    onClearFilters: () -> Unit,
    onToggleUnreadOnly: () -> Unit = {},
    onToggleLinksOnly: () -> Unit = {},
    onCycleMediaFilter: () -> Unit = {},
    isContactFilterExpanded: Boolean = false,
    onToggleContactFilterExpanded: () -> Unit = {},
    onToggleStarredOnly: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("offline_search_filters_row"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (filters.hasActiveFilters) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.offline_search_filter_active_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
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
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = filters.starredOnly,
                onClick = onToggleStarredOnly,
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = filters.starredOnly,
                        borderColor = colors.outline,
                    ),
                leadingIcon = {
                    Icon(
                        imageVector = if (filters.starredOnly) Icons.Default.Check else Icons.Outlined.StarOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_starred)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_starred"),
            )
            CategoryFilterChip(
                selected = filters.category == SmsCategory.TRANSACTIONS,
                label = stringResource(R.string.offline_search_filter_transactions),
                testTag = "search_filter_transactions",
                onClick = { onToggleCategoryFilter(SmsCategory.TRANSACTIONS) },
            )
            CategoryFilterChip(
                selected = filters.category == SmsCategory.PROMOTIONS,
                label = stringResource(R.string.offline_search_filter_promotions),
                testTag = "search_filter_promotions",
                onClick = { onToggleCategoryFilter(SmsCategory.PROMOTIONS) },
            )
            CategoryFilterChip(
                selected = filters.category == SmsCategory.PERSONAL,
                label = stringResource(R.string.offline_search_filter_personal),
                testTag = "search_filter_personal",
                onClick = { onToggleCategoryFilter(SmsCategory.PERSONAL) },
            )
            FilterChip(
                selected = filters.unreadOnly,
                onClick = onToggleUnreadOnly,
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = filters.unreadOnly,
                        borderColor = colors.outline,
                    ),
                leadingIcon = {
                    Icon(
                        imageVector = if (filters.unreadOnly) Icons.Default.Check else Icons.Outlined.MarkEmailUnread,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.offline_search_filter_unread)) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("search_filter_unread"),
            )
        }

        OfflineSearchAttributeFilterRow(
            filters = filters,
            isDualSimAvailable = isDualSimAvailable,
            isContactFilterExpanded = isContactFilterExpanded,
            onCycleMediaFilter = onCycleMediaFilter,
            onCycleDateRange = onCycleDateRange,
            onCycleSimFilter = onCycleSimFilter,
            onToggleContactFilterExpanded = onToggleContactFilterExpanded,
            onToggleLinksOnly = onToggleLinksOnly,
            onToggleAmountOnly = onToggleAmountOnly,
        )
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun OfflineSearchAttributeFilterRow(
    filters: SearchFilterCriteria,
    isDualSimAvailable: Boolean,
    isContactFilterExpanded: Boolean,
    onCycleMediaFilter: () -> Unit,
    onCycleDateRange: () -> Unit,
    onCycleSimFilter: () -> Unit,
    onToggleContactFilterExpanded: () -> Unit,
    onToggleLinksOnly: () -> Unit,
    onToggleAmountOnly: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val mediaLabel = stringResource(filters.mediaFilter.labelRes)
    val mediaState = stringResource(R.string.offline_search_cycle_media_state, mediaLabel)
    val mediaAction = stringResource(R.string.offline_search_cycle_media_action)
    val dateLabel = stringResource(filters.dateRange.labelRes)
    val dateState = stringResource(R.string.offline_search_cycle_date_state, dateLabel)
    val dateAction = stringResource(R.string.offline_search_cycle_date_action)
    val simLabel = stringResource(filters.simFilter.labelRes)
    val simState = stringResource(R.string.offline_search_cycle_sim_state, simLabel)
    val simAction = stringResource(R.string.offline_search_cycle_sim_action)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = filters.mediaFilter != SearchMediaFilter.ANY,
            onClick = onCycleMediaFilter,
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = filters.mediaFilter != SearchMediaFilter.ANY,
                    borderColor = colors.outline,
                ),
            leadingIcon = {
                Icon(
                    imageVector =
                        if (filters.mediaFilter != SearchMediaFilter.ANY) {
                            Icons.Default.Check
                        } else {
                            Icons.Outlined.Image
                        },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Outlined.UnfoldMore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = { Text(mediaLabel) },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        stateDescription = mediaState
                        onClick(label = mediaAction, action = null)
                    }.testTag("search_filter_media"),
        )
        FilterChip(
            selected = filters.dateRange != SearchDateRange.ANY,
            onClick = onCycleDateRange,
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = filters.dateRange != SearchDateRange.ANY,
                    borderColor = colors.outline,
                ),
            leadingIcon = {
                Icon(
                    imageVector =
                        if (filters.dateRange != SearchDateRange.ANY) {
                            Icons.Default.Check
                        } else {
                            Icons.Outlined.CalendarToday
                        },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Outlined.UnfoldMore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = { Text(dateLabel) },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        stateDescription = dateState
                        onClick(label = dateAction, action = null)
                    }.testTag("search_filter_date"),
        )
        if (isDualSimAvailable) {
            FilterChip(
                selected = filters.simFilter != SearchSimFilter.ANY,
                onClick = onCycleSimFilter,
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = filters.simFilter != SearchSimFilter.ANY,
                        borderColor = colors.outline,
                    ),
                leadingIcon = {
                    Icon(
                        imageVector =
                            if (filters.simFilter != SearchSimFilter.ANY) {
                                Icons.Default.Check
                            } else {
                                Icons.Outlined.SimCard
                            },
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                trailingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.UnfoldMore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(simLabel) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            stateDescription = simState
                            onClick(label = simAction, action = null)
                        }.testTag("search_filter_sim"),
            )
        }
        FilterChip(
            selected = filters.contactFilter.isNotBlank() || isContactFilterExpanded,
            onClick = onToggleContactFilterExpanded,
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = filters.contactFilter.isNotBlank() || isContactFilterExpanded,
                    borderColor = colors.outline,
                ),
            leadingIcon = {
                Icon(
                    imageVector =
                        if (filters.contactFilter.isNotBlank() || isContactFilterExpanded) {
                            Icons.Default.Check
                        } else {
                            Icons.Outlined.Person
                        },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = {
                Text(
                    text =
                        if (filters.contactFilter.isNotBlank()) {
                            stringResource(R.string.offline_search_filter_sender_value, filters.contactFilter.trim())
                        } else {
                            stringResource(R.string.offline_search_filter_sender)
                        },
                )
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("search_filter_contact"),
        )
        FilterChip(
            selected = filters.linksOnly,
            onClick = onToggleLinksOnly,
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = filters.linksOnly,
                    borderColor = colors.outline,
                ),
            leadingIcon = {
                Icon(
                    imageVector = if (filters.linksOnly) Icons.Default.Check else Icons.Outlined.Link,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = { Text(stringResource(R.string.offline_search_filter_links)) },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("search_filter_links"),
        )
        FilterChip(
            selected = filters.amountOnly,
            onClick = onToggleAmountOnly,
            border =
                FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = filters.amountOnly,
                    borderColor = colors.outline,
                ),
            leadingIcon = {
                Icon(
                    imageVector = if (filters.amountOnly) Icons.Default.Check else Icons.Outlined.CurrencyRupee,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = { Text(stringResource(R.string.offline_search_filter_amounts)) },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("search_filter_amounts"),
        )
    }
}

@Composable
internal fun OfflineSearchContactFilterField(
    contactFilter: String,
    onContactFilterChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    OutlinedTextField(
        value = contactFilter,
        onValueChange = onContactFilterChange,
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        label = { Text(stringResource(R.string.offline_search_contact_filter_label)) },
        placeholder = { Text(stringResource(R.string.offline_search_contact_filter_placeholder)) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Outlined.Person,
                contentDescription = null,
            )
        },
        trailingIcon = {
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
                    contentDescription = stringResource(R.string.offline_search_contact_filter_clear_cd),
                )
            }
        },
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("search_contact_filter_input"),
    )
}

@Composable
private fun CategoryFilterChip(
    selected: Boolean,
    label: String,
    testTag: String,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        border =
            FilterChipDefaults.filterChipBorder(
                enabled = true,
                selected = selected,
                borderColor = MaterialTheme.colorScheme.outline,
            ),
        leadingIcon =
            if (selected) {
                {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else {
                null
            },
        label = { Text(label) },
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag),
    )
}

@Composable
internal fun OfflineSearchResultCard(
    item: MessageMetaRecord,
    query: String,
    category: SmsCategory?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalLocale.current.platformLocale
    val titleText = item.displayTitle.ifBlank { item.address }
    val showAddressSubtitle =
        item.address.isNotBlank() &&
            !titleText.equals(item.address.trim(), ignoreCase = true)
    val highlightedTitle =
        buildHighlightedPreview(
            text = titleText,
            query = query,
            highlightBg = colors.secondaryContainer,
            highlightFg = colors.onSecondaryContainer,
            locale = locale,
        )
    val highlightedPreview =
        buildHighlightedPreview(
            text = item.previewSummary,
            query = query,
            highlightBg = colors.secondaryContainer,
            highlightFg = colors.onSecondaryContainer,
            locale = locale,
        )
    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.outline),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .testTag("offline_search_result_${item.messageMetaId}"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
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
                        text = formatSearchTimestamp(item.timestampMillis, locale = locale),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (showAddressSubtitle) {
                    Text(
                        text = item.address,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("offline_search_result_address_${item.messageMetaId}"),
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
            if (item.simSlot != null || category != null) {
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
                }
            }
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
        shape = RoundedCornerShape(999.dp),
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
            .split(Regex("\\s+"))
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
    val pattern = if (nowDate == messageTime.toLocalDate()) "h:mm a" else "MMM d"
    return messageTime.format(DateTimeFormatter.ofPattern(pattern, locale))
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

internal val SearchMediaFilter.labelRes: Int
    get() =
        when (this) {
            SearchMediaFilter.ANY -> R.string.offline_search_filter_media_any
            SearchMediaFilter.IMAGES -> R.string.offline_search_filter_media_images
            SearchMediaFilter.ATTACHMENTS -> R.string.offline_search_filter_media_files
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
