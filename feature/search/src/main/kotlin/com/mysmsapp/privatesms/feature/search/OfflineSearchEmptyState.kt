@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

private data class QuickBrowseShortcutItem(
    val testTag: String,
    val labelRes: Int,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

@Suppress("LongParameterList")
@Composable
internal fun OfflineSearchEmptyAndHistoryContent(
    filterCallbacks: OfflineSearchFilterCallbacks,
    savedSearches: List<SavedSearchPreset>,
    onApplySavedSearch: ((SavedSearchPreset) -> Unit)?,
    onDeleteSavedSearch: ((String) -> Unit)?,
    recentQueries: List<String>,
    isSearchHistoryEnabled: Boolean,
    onToggleSearchHistoryEnabled: ((Boolean) -> Unit)?,
    onSelectRecentQuery: (String) -> Unit,
    onDeleteRecentQuery: (String) -> Unit,
    onClearAllRecentQueries: () -> Unit,
    modifier: Modifier = Modifier,
    suggestedContacts: List<SearchContactSuggestion> = emptyList(),
    onSelectContactSuggestion: ((SearchContactSuggestion) -> Unit)? = null,
) {
    val shortcuts = buildQuickBrowseShortcuts(filterCallbacks)
    val showSuggestedContacts = suggestedContacts.isNotEmpty() && onSelectContactSuggestion != null
    val hasStructuredSections =
        hasStructuredEmptyStateSections(
            showSuggestedContacts = showSuggestedContacts,
            shortcuts = shortcuts,
            savedSearches = savedSearches,
            recentQueries = recentQueries,
            onToggleSearchHistoryEnabled = onToggleSearchHistoryEnabled,
        )

    if (!hasStructuredSections) {
        OfflineSearchZeroStatePrompt(modifier = modifier)
        return
    }

    val listTag = if (recentQueries.isNotEmpty()) "recent_searches_list" else "offline_search_empty_state_list"
    LazyColumn(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(listTag),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showSuggestedContacts) {
            item(
                key = "suggested_contacts",
                contentType = OfflineSearchEmptyStateContentType.SUGGESTED_CONTACTS,
            ) {
                SuggestedContactsStrip(
                    contacts = suggestedContacts,
                    onSelectContact = onSelectContactSuggestion,
                )
            }
        }

        if (shortcuts.isNotEmpty()) {
            item(
                key = "quick_browse_shortcuts",
                contentType = OfflineSearchEmptyStateContentType.QUICK_BROWSE_SHORTCUTS,
            ) {
                QuickBrowseCategoryShortcutsSection(shortcuts = shortcuts)
            }
        }

        savedSearchesSection(
            savedSearches = savedSearches,
            onApplySavedSearch = onApplySavedSearch,
            onDeleteSavedSearch = onDeleteSavedSearch,
        )

        if (onToggleSearchHistoryEnabled != null) {
            item(
                key = "search_history_toggle",
                contentType = OfflineSearchEmptyStateContentType.SEARCH_HISTORY_TOGGLE,
            ) {
                SearchHistoryPrivacyControl(
                    isSearchHistoryEnabled = isSearchHistoryEnabled,
                    onToggleSearchHistoryEnabled = onToggleSearchHistoryEnabled,
                )
            }
        }

        recentQueriesOrPromptSection(
            recentQueries = recentQueries,
            hasSavedSearches = savedSearches.isNotEmpty(),
            onSelectRecentQuery = onSelectRecentQuery,
            onDeleteRecentQuery = onDeleteRecentQuery,
            onClearAllRecentQueries = onClearAllRecentQueries,
        )
    }
}

private fun hasStructuredEmptyStateSections(
    showSuggestedContacts: Boolean,
    shortcuts: List<QuickBrowseShortcutItem>,
    savedSearches: List<SavedSearchPreset>,
    recentQueries: List<String>,
    onToggleSearchHistoryEnabled: ((Boolean) -> Unit)?,
): Boolean =
    showSuggestedContacts ||
        shortcuts.isNotEmpty() ||
        hasHistoryOrSavedSections(savedSearches, recentQueries, onToggleSearchHistoryEnabled)

private fun hasHistoryOrSavedSections(
    savedSearches: List<SavedSearchPreset>,
    recentQueries: List<String>,
    onToggleSearchHistoryEnabled: ((Boolean) -> Unit)?,
): Boolean =
    savedSearches.isNotEmpty() ||
        recentQueries.isNotEmpty() ||
        onToggleSearchHistoryEnabled != null

private fun LazyListScope.savedSearchesSection(
    savedSearches: List<SavedSearchPreset>,
    onApplySavedSearch: ((SavedSearchPreset) -> Unit)?,
    onDeleteSavedSearch: ((String) -> Unit)?,
) {
    if (savedSearches.isEmpty()) return
    item(
        key = "saved_searches_header",
        contentType = OfflineSearchEmptyStateContentType.SAVED_SEARCHES_HEADER,
    ) {
        Text(
            text = stringResource(R.string.offline_search_saved_header),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("saved_searches_section"),
        )
    }
    itemsIndexed(
        items = savedSearches,
        key = { _, preset -> "saved_${preset.id}" },
        contentType = { _, _ -> OfflineSearchEmptyStateContentType.SAVED_SEARCH_ROW },
    ) { idx, preset ->
        SavedSearchPresetRow(
            index = idx,
            preset = preset,
            onApply = { onApplySavedSearch?.invoke(preset) },
            onDelete = onDeleteSavedSearch?.let { delete -> { delete(preset.id) } },
        )
    }
}

private fun LazyListScope.recentQueriesOrPromptSection(
    recentQueries: List<String>,
    hasSavedSearches: Boolean,
    onSelectRecentQuery: (String) -> Unit,
    onDeleteRecentQuery: (String) -> Unit,
    onClearAllRecentQueries: () -> Unit,
) {
    if (recentQueries.isNotEmpty()) {
        item(
            key = "recent_searches_header",
            contentType = OfflineSearchEmptyStateContentType.RECENT_SEARCHES_HEADER,
        ) {
            RecentSearchesHeaderRow(onClearAllRecentQueries = onClearAllRecentQueries)
        }
        itemsIndexed(
            items = recentQueries,
            key = { _, recent -> "recent_$recent" },
            contentType = { _, _ -> OfflineSearchEmptyStateContentType.RECENT_SEARCH_ROW },
        ) { idx, recent ->
            RecentSearchQueryRow(
                index = idx,
                recent = recent,
                onSelect = { onSelectRecentQuery(recent) },
                onDelete = { onDeleteRecentQuery(recent) },
            )
        }
    } else if (!hasSavedSearches) {
        item(
            key = "empty_recent_prompt",
            contentType = OfflineSearchEmptyStateContentType.EMPTY_RECENT_PROMPT,
        ) {
            OfflineSearchZeroStatePrompt(modifier = Modifier.fillMaxWidth())
        }
    }
}

internal enum class OfflineSearchEmptyStateContentType {
    SUGGESTED_CONTACTS,
    QUICK_BROWSE_SHORTCUTS,
    SAVED_SEARCHES_HEADER,
    SAVED_SEARCH_ROW,
    SEARCH_HISTORY_TOGGLE,
    RECENT_SEARCHES_HEADER,
    RECENT_SEARCH_ROW,
    EMPTY_RECENT_PROMPT,
}

private fun buildQuickBrowseShortcuts(callbacks: OfflineSearchFilterCallbacks): List<QuickBrowseShortcutItem> =
    buildList {
        callbacks.onToggleStarredOnly?.let {
            add(
                QuickBrowseShortcutItem(
                    "search_quick_browse_starred",
                    R.string.offline_search_filter_starred,
                    Icons.Outlined.StarOutline,
                    it,
                ),
            )
        }
        callbacks.onToggleUnreadOnly?.let {
            add(
                QuickBrowseShortcutItem(
                    "search_quick_browse_unread",
                    R.string.offline_search_filter_unread,
                    Icons.Outlined.MarkEmailUnread,
                    it,
                ),
            )
        }
        callbacks.onToggleDraftsOnly?.let {
            add(
                QuickBrowseShortcutItem(
                    "search_quick_browse_drafts",
                    R.string.offline_search_filter_drafts,
                    Icons.Outlined.Drafts,
                    it,
                ),
            )
        }
        callbacks.onToggleLinksOnly?.let {
            add(QuickBrowseShortcutItem("search_quick_browse_links", R.string.offline_search_filter_links, Icons.Outlined.Link, it))
        }
        callbacks.onSetMediaFilter?.let { setMedia -> addMediaShortcuts(setMedia) }
        callbacks.onSetSenderTypeFilter?.let { setSenderType -> addSenderTypeShortcuts(setSenderType) }
    }

private fun MutableList<QuickBrowseShortcutItem>.addMediaShortcuts(setMedia: (SearchMediaFilter) -> Unit) {
    add(
        QuickBrowseShortcutItem("search_quick_browse_images", R.string.offline_search_filter_media_images, Icons.Outlined.Image) {
            setMedia(SearchMediaFilter.IMAGES)
        },
    )
    add(
        QuickBrowseShortcutItem("search_quick_browse_videos", R.string.offline_search_filter_media_videos, Icons.Outlined.Videocam) {
            setMedia(SearchMediaFilter.VIDEOS)
        },
    )
    add(
        QuickBrowseShortcutItem("search_quick_browse_files", R.string.offline_search_filter_media_files, Icons.Outlined.AttachFile) {
            setMedia(SearchMediaFilter.ATTACHMENTS)
        },
    )
}

private fun MutableList<QuickBrowseShortcutItem>.addSenderTypeShortcuts(setSenderType: (SearchSenderTypeFilter) -> Unit) {
    add(
        QuickBrowseShortcutItem("search_quick_browse_known", R.string.offline_search_filter_sender_type_known, Icons.Outlined.Person) {
            setSenderType(SearchSenderTypeFilter.KNOWN)
        },
    )
    add(
        QuickBrowseShortcutItem(
            "search_quick_browse_unknown",
            R.string.offline_search_filter_sender_type_unknown,
            Icons.Outlined.PersonOff,
        ) {
            setSenderType(SearchSenderTypeFilter.UNKNOWN)
        },
    )
}

@Composable
private fun QuickBrowseCategoryShortcutsSection(shortcuts: List<QuickBrowseShortcutItem>) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("search_quick_browse_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.offline_search_quick_browse_header),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (shortcut in shortcuts) {
                val label = stringResource(shortcut.labelRes)
                val description = stringResource(R.string.offline_search_quick_browse_cd, label)
                PrivateSmsFilterChip(
                    selected = false,
                    onClick = shortcut.onClick,
                    role = Role.Button,
                    leadingIcon = {
                        Icon(
                            imageVector = shortcut.icon,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text(label) },
                    modifier =
                        Modifier
                            .semantics { contentDescription = description }
                            .testTag(shortcut.testTag),
                )
            }
        }
    }
}

@Composable
private fun SavedSearchPresetRow(
    index: Int,
    preset: SavedSearchPreset,
    onApply: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val resources = LocalResources.current
    val subtitle = formatSavedSearchSubtitle(resources, preset)
    val applyDescription = stringResource(R.string.offline_search_apply_saved_cd, preset.name)

    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = applyDescription,
                            onClick = onApply,
                        ).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
                        .testTag("saved_search_item_$index"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Bookmark,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(18.dp),
                )
                val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                        maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank() && !subtitle.equals(preset.name, ignoreCase = true)) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (onDelete != null) {
                IconButton(
                    onClick = onDelete,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("delete_saved_search_$index"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.offline_search_delete_saved_cd, preset.name),
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchHistoryPrivacyControl(
    isSearchHistoryEnabled: Boolean,
    onToggleSearchHistoryEnabled: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val toggleDescription = stringResource(R.string.offline_search_history_toggle_cd)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            color = colors.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, controlBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.offline_search_history_toggle_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                Switch(
                    checked = isSearchHistoryEnabled,
                    onCheckedChange = onToggleSearchHistoryEnabled,
                    modifier =
                        Modifier
                            .semantics { contentDescription = toggleDescription }
                            .testTag("search_history_toggle"),
                )
            }
        }
        if (!isSearchHistoryEnabled) {
            Text(
                text = stringResource(R.string.offline_search_history_paused_notice),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("search_history_paused_notice"),
            )
        }
    }
}

@Composable
private fun RecentSearchesHeaderRow(onClearAllRecentQueries: () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.offline_search_recent_header),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        TextButton(
            onClick = onClearAllRecentQueries,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("clear_all_recent_searches"),
        ) {
            Text(stringResource(R.string.offline_search_recent_clear_all))
        }
    }
}

@Composable
private fun RecentSearchQueryRow(
    index: Int,
    recent: String,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = onSelect)
                        .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
                        .testTag("recent_search_item_$index"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                val relaxLineCaps = LocalDensity.current.fontScale >= AdaptiveLayoutDefaults.REFLOW_FONT_SCALE
                Text(
                    text = recent,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = if (relaxLineCaps) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("delete_recent_search_$index"),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.offline_search_delete_recent_cd, recent),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun OfflineSearchZeroStatePrompt(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.padding(vertical = 24.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(36.dp),
        )
        Text(
            text = stringResource(R.string.offline_search_empty_recent_title),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.offline_search_empty_recent_body),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun SaveSearchPresetDialog(
    initialName: String,
    summaryText: String,
    onConfirm: (String) -> Unit,
    onDismissRequest: () -> Unit,
    isEditingExisting: Boolean = false,
    onUnsave: (() -> Unit)? = null,
) {
    var presetName by rememberSaveable(initialName) { mutableStateOf(initialName) }

    PrivateSmsAlertDialog(
        onDismissRequest = onDismissRequest,
        title =
            stringResource(
                if (isEditingExisting) {
                    R.string.offline_search_edit_dialog_title
                } else {
                    R.string.offline_search_save_dialog_title
                },
            ),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (summaryText.isNotBlank()) {
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PrivateSmsLabeledTextField(
                    value = presetName,
                    onValueChange = { presetName = it.take(SearchPreferencesAndSavedSearchStore.MAX_PRESET_NAME_LENGTH) },
                    label = stringResource(R.string.offline_search_save_dialog_name_label),
                    placeholder = stringResource(R.string.offline_search_save_dialog_name_placeholder),
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("save_search_name_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(presetName) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("save_search_dialog_confirm"),
            ) {
                Text(stringResource(R.string.offline_search_save_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismissRequest,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("save_search_dialog_cancel"),
            ) {
                Text(stringResource(R.string.offline_search_save_dialog_cancel))
            }
        },
        neutralButton =
            onUnsave?.let { unsaveAction ->
                {
                    TextButton(
                        onClick = unsaveAction,
                        colors =
                            ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("save_search_dialog_unsave"),
                    ) {
                        Text(stringResource(R.string.offline_search_save_dialog_unsave))
                    }
                }
            },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier =
            Modifier
                .padding(horizontal = 24.dp)
                .testTag("save_search_dialog"),
    )
}
