package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.ContactAvatar
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import java.util.Locale

data class MultiSelectIndexedPhoneEntry(
    val contact: ContactSummary,
    val lowercasePhoneNumber: String,
    val phoneDigits: String,
    val normalizedKey: String,
)

data class MultiSelectContactGroupSearchIndex(
    val lowercaseDisplayName: String,
    val indexedPhoneEntries: List<MultiSelectIndexedPhoneEntry>,
)

data class MultiSelectContactGroup(
    val id: String,
    val displayName: String,
    val photoThumbnailUri: String?,
    val avatarInitials: String,
    val phoneEntries: List<ContactSummary>,
    val searchIndex: MultiSelectContactGroupSearchIndex =
        MultiSelectContactPickerHelpers.buildSearchIndex(displayName, phoneEntries),
) {
    val hasMultipleNumbers: Boolean
        get() = phoneEntries.size > 1
}

internal object MultiSelectContactPickerHelpers {
    fun groupContacts(contacts: List<ContactSummary>): List<MultiSelectContactGroup> {
        if (contacts.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<MultiSelectIndexedPhoneEntry>>()
        for (contact in contacts) {
            val number = contact.phoneNumber.trim()
            if (number.isEmpty()) continue
            val groupId = contactGroupId(contact)
            val entries = grouped.getOrPut(groupId) { ArrayList(2) }
            val trimmedContact = if (number == contact.phoneNumber) contact else contact.copy(phoneNumber = number)
            val indexedEntry = buildIndexedPhoneEntry(trimmedContact)
            val alreadyPresent = entries.any { existing -> existing.normalizedKey == indexedEntry.normalizedKey }
            if (!alreadyPresent) {
                entries += indexedEntry
            }
        }
        return grouped.entries
            .map { (groupId, entries) ->
                val primary = entries.first().contact
                MultiSelectContactGroup(
                    id = groupId,
                    displayName = primary.displayName,
                    photoThumbnailUri = entries.firstNotNullOfOrNull { it.contact.photoThumbnailUri },
                    avatarInitials = primary.avatarInitials,
                    phoneEntries = entries.map { it.contact },
                    searchIndex =
                        MultiSelectContactGroupSearchIndex(
                            lowercaseDisplayName = primary.displayName.lowercase(Locale.ROOT),
                            indexedPhoneEntries = entries,
                        ),
                )
            }.sortedWith(
                compareBy<MultiSelectContactGroup>(
                    { it.searchIndex.lowercaseDisplayName },
                    { it.id },
                ),
            )
    }

    fun filterContactGroups(
        groups: List<MultiSelectContactGroup>,
        query: String,
    ): List<MultiSelectContactGroup> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return groups
        val lowercaseQuery = trimmed.lowercase(Locale.ROOT)
        val queryDigits = trimmed.filter { it.isDigit() }
        val normalizedQueryKey = if (queryDigits.length >= 7) queryDigits.takeLast(10) else ""
        val filtered = ArrayList<MultiSelectContactGroup>(groups.size)
        for (group in groups) {
            if (group.searchIndex.lowercaseDisplayName.contains(lowercaseQuery)) {
                filtered += group
                continue
            }
            val matchingIndexed =
                group.searchIndex.indexedPhoneEntries.filter { entry ->
                    matchesIndexedPhoneEntry(entry, lowercaseQuery, queryDigits, normalizedQueryKey)
                }
            if (matchingIndexed.isNotEmpty()) {
                filtered +=
                    group.copy(
                        phoneEntries = matchingIndexed.map { it.contact },
                        searchIndex = group.searchIndex.copy(indexedPhoneEntries = matchingIndexed),
                    )
            }
        }
        return filtered
    }

    fun buildSearchIndex(
        displayName: String,
        phoneEntries: List<ContactSummary>,
    ): MultiSelectContactGroupSearchIndex =
        MultiSelectContactGroupSearchIndex(
            lowercaseDisplayName = displayName.lowercase(Locale.ROOT),
            indexedPhoneEntries = phoneEntries.map(::buildIndexedPhoneEntry),
        )

    fun buildMultiNumberGroupIndex(groups: List<MultiSelectContactGroup>): Map<String, Set<String>> {
        val index = HashMap<String, MutableSet<String>>()
        for (group in groups) {
            if (!group.hasMultipleNumbers) continue
            for (entry in group.searchIndex.indexedPhoneEntries) {
                index.getOrPut(entry.normalizedKey) { HashSet(2) }.add(group.id)
            }
        }
        return index
    }

    fun buildInitialSelectionMap(existingRecipients: List<SelectedRecipientChip>): Map<String, SelectedRecipientChip> {
        val map = LinkedHashMap<String, SelectedRecipientChip>(existingRecipients.size)
        for (chip in existingRecipients) {
            val number = chip.phoneNumber.trim()
            if (number.isEmpty()) continue
            val key = ComposeRecipientChipHelpers.normalizeKey(number)
            map.putIfAbsent(key, chip.copy(phoneNumber = number))
        }
        return map
    }

    fun toggleContactSelection(
        current: Map<String, SelectedRecipientChip>,
        contact: ContactSummary,
    ): Map<String, SelectedRecipientChip> {
        val key = ComposeRecipientChipHelpers.normalizeKey(contact.phoneNumber)
        val next = LinkedHashMap(current)
        if (next.containsKey(key)) {
            next.remove(key)
        } else {
            next[key] =
                SelectedRecipientChip(
                    phoneNumber = contact.phoneNumber.trim(),
                    displayName = contact.displayName.takeIf { it.isNotBlank() && it != contact.phoneNumber },
                    photoThumbnailUri = contact.photoThumbnailUri,
                )
        }
        return next
    }

    fun resolveSystemContactPickerFallback(
        isAddRecipientAction: Boolean,
        onFallback: () -> Unit,
    ): (() -> Unit)? = if (isAddRecipientAction) onFallback else null

    private fun contactGroupId(contact: ContactSummary): String =
        contact.lookupKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: contact.displayName
                .trim()
                .lowercase(Locale.ROOT)
                .ifEmpty { contact.phoneNumber.trim() }

    private fun buildIndexedPhoneEntry(contact: ContactSummary): MultiSelectIndexedPhoneEntry {
        val trimmedNumber = contact.phoneNumber.trim()
        val lowercaseNumber = trimmedNumber.lowercase(Locale.ROOT)
        val phoneDigits = trimmedNumber.filter { it.isDigit() }
        val normalizedKey = if (phoneDigits.length >= 7) phoneDigits.takeLast(10) else lowercaseNumber
        return MultiSelectIndexedPhoneEntry(
            contact = contact,
            lowercasePhoneNumber = lowercaseNumber,
            phoneDigits = phoneDigits,
            normalizedKey = normalizedKey,
        )
    }

    private fun matchesIndexedPhoneEntry(
        entry: MultiSelectIndexedPhoneEntry,
        lowercaseQuery: String,
        queryDigits: String,
        normalizedQueryKey: String,
    ): Boolean {
        if (entry.lowercasePhoneNumber.contains(lowercaseQuery)) return true
        if (queryDigits.isEmpty()) return false
        if (entry.phoneDigits.contains(queryDigits)) return true
        return normalizedQueryKey.isNotEmpty() && entry.normalizedKey == normalizedQueryKey
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposeMultiSelectContactPickerSheet(
    contactGroups: List<MultiSelectContactGroup>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    isLoading: Boolean,
    existingRecipients: List<SelectedRecipientChip>,
    initialExpandedGroupIds: Set<String> = emptySet(),
    onConfirmSelection: (List<SelectedRecipientChip>) -> Unit,
    onDismiss: () -> Unit,
) {
    val initialSelection =
        remember(existingRecipients) {
            MultiSelectContactPickerHelpers.buildInitialSelectionMap(existingRecipients)
        }
    var selectedByKey by remember(existingRecipients) { mutableStateOf(initialSelection) }
    var expandedGroupIds by remember(initialExpandedGroupIds) { mutableStateOf(initialExpandedGroupIds) }
    val selectedCount = selectedByKey.size
    val hasSelectionChanges = selectedByKey.keys != initialSelection.keys

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = ComposeTestTags.CONTACT_PICKER_SHEET,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LazyColumn(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .testTag(ComposeTestTags.CONTACT_PICKER_LIST),
            ) {
                item(key = "contact_picker_title") {
                    Text(
                        text = stringResource(R.string.compose_contact_picker_title),
                        modifier =
                            Modifier
                                .padding(bottom = 12.dp)
                                .semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                item(key = "contact_picker_search") {
                    PrivateSmsSearchField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        label = stringResource(R.string.compose_contact_picker_search_label),
                        placeholder = stringResource(R.string.compose_contact_picker_search_placeholder),
                        clearButtonTestTag = ComposeTestTags.CONTACT_PICKER_SEARCH_CLEAR,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                                .testTag(ComposeTestTags.CONTACT_PICKER_SEARCH_INPUT),
                    )
                }

                when {
                    isLoading -> {
                        item(key = "contact_picker_loading") {
                            ContactPickerLoadingState()
                        }
                    }
                    contactGroups.isEmpty() -> {
                        item(key = "contact_picker_empty") {
                            ContactPickerEmptyState(searchQuery = searchQuery)
                        }
                    }
                    else -> {
                        items(
                            items = contactGroups,
                            key = { it.id },
                        ) { group ->
                            ContactPickerGroupRow(
                                group = group,
                                selectedByKey = selectedByKey,
                                expandedGroupIds = expandedGroupIds,
                                onTogglePhone = { contact ->
                                    selectedByKey =
                                        MultiSelectContactPickerHelpers.toggleContactSelection(
                                            selectedByKey,
                                            contact,
                                        )
                                },
                                onToggleExpandGroup = { groupId ->
                                    expandedGroupIds =
                                        if (groupId in expandedGroupIds) {
                                            expandedGroupIds - groupId
                                        } else {
                                            expandedGroupIds + groupId
                                        }
                                },
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            ContactPickerStickyFooter(
                selectedCount = selectedCount,
                confirmEnabled = selectedCount > 0 || hasSelectionChanges,
                onCancel = onDismiss,
                onConfirm = { onConfirmSelection(selectedByKey.values.toList()) },
            )
        }
    }
}

@Composable
private fun ContactPickerLoadingState() {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AccessibleProgressIndicator(
            contentDescription = stringResource(R.string.compose_contact_picker_loading_cd),
            variant = AccessibleProgressIndicatorVariant.Circular,
            modifier = Modifier.size(32.dp),
        )
        Text(
            text = stringResource(R.string.compose_contact_picker_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ContactPickerEmptyState(searchQuery: String) {
    val emptyMessage =
        if (searchQuery.isBlank()) {
            stringResource(R.string.compose_contact_picker_empty)
        } else {
            stringResource(R.string.compose_contact_picker_no_matches, searchQuery.trim())
        }
    Text(
        text = emptyMessage,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 20.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(ComposeTestTags.CONTACT_PICKER_EMPTY_STATE),
    )
}

@Composable
private fun ContactPickerGroupRow(
    group: MultiSelectContactGroup,
    selectedByKey: Map<String, SelectedRecipientChip>,
    expandedGroupIds: Set<String>,
    onTogglePhone: (ContactSummary) -> Unit,
    onToggleExpandGroup: (String) -> Unit,
) {
    if (!group.hasMultipleNumbers) {
        val indexedEntry = group.searchIndex.indexedPhoneEntries.first()
        val isChecked = indexedEntry.normalizedKey in selectedByKey
        SingleNumberContactRow(
            group = group,
            entry = indexedEntry.contact,
            checked = isChecked,
            onToggle = { onTogglePhone(indexedEntry.contact) },
        )
    } else {
        val isExpanded = group.id in expandedGroupIds
        MultiNumberContactRow(
            group = group,
            selectedByKey = selectedByKey,
            expanded = isExpanded,
            onToggleExpand = { onToggleExpandGroup(group.id) },
            onTogglePhone = onTogglePhone,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

@Composable
private fun SingleNumberContactRow(
    group: MultiSelectContactGroup,
    entry: ContactSummary,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(
                    value = checked,
                    role = Role.Checkbox,
                    onValueChange = { onToggle() },
                ).padding(vertical = 8.dp, horizontal = 4.dp)
                .testTag(ComposeTestTags.contactPickerRow(group.id)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ContactAvatar(
            initials = group.avatarInitials,
            photoUri = group.photoThumbnailUri,
            baseSize = 40.dp,
            maxFontScale = 1.5f,
            maxDimensionPx = 128,
            initialsTextStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            contentColor = MaterialTheme.colorScheme.primary,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = group.displayName,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
            )
            Text(
                text = entry.formattedSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Checkbox(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun MultiNumberContactRow(
    group: MultiSelectContactGroup,
    selectedByKey: Map<String, SelectedRecipientChip>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onTogglePhone: (ContactSummary) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val selectedInGroupCount =
        group.searchIndex.indexedPhoneEntries.count { entry ->
            entry.normalizedKey in selectedByKey
        }
    val numberCountText =
        pluralStringResource(
            R.plurals.compose_contact_picker_number_count,
            group.phoneEntries.size,
            group.phoneEntries.size,
        )
    val subtitleText =
        if (selectedInGroupCount > 0) {
            val selectedText =
                pluralStringResource(
                    R.plurals.compose_contact_picker_selected_count,
                    selectedInGroupCount,
                    selectedInGroupCount,
                )
            stringResource(
                R.string.compose_contact_picker_multi_number_selected_format,
                numberCountText,
                selectedText,
            )
        } else {
            numberCountText
        }
    val expandStateText =
        stringResource(
            if (expanded) {
                R.string.compose_contact_picker_expanded_state
            } else {
                R.string.compose_contact_picker_collapsed_state
            },
        )

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(role = Role.Button, onClick = onToggleExpand)
                    .semantics { stateDescription = expandStateText }
                    .padding(vertical = 8.dp, horizontal = 4.dp)
                    .testTag(ComposeTestTags.contactPickerRow(group.id)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ContactAvatar(
                initials = group.avatarInitials,
                photoUri = group.photoThumbnailUri,
                baseSize = 40.dp,
                maxFontScale = 1.5f,
                maxDimensionPx = 128,
                initialsTextStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                contentColor = MaterialTheme.colorScheme.primary,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = group.displayName,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface,
                )
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selectedInGroupCount > 0) colors.primary else colors.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
            )
        }

        if (expanded) {
            group.searchIndex.indexedPhoneEntries.forEach { indexedEntry ->
                val entry = indexedEntry.contact
                val phoneKey = indexedEntry.normalizedKey
                val isChecked = phoneKey in selectedByKey
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = isChecked,
                                role = Role.Checkbox,
                                onValueChange = { onTogglePhone(entry) },
                            ).padding(start = 56.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                            .testTag(ComposeTestTags.contactPickerNumberRow(phoneKey)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = entry.formattedSubtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Checkbox(
                        checked = isChecked,
                        onCheckedChange = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactPickerStickyFooter(
    selectedCount: Int,
    confirmEnabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val selectedSummary =
        pluralStringResource(
            R.plurals.compose_contact_picker_selected_count,
            selectedCount,
            selectedCount,
        )
    AdaptiveActionRow(
        leadingContent = {
            Text(
                text = selectedSummary,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(ComposeTestTags.CONTACT_PICKER_SELECTED_COUNT),
            )
        },
        trailingContent = {
            TextButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.CONTACT_PICKER_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.compose_cancel_action))
            }
            Button(
                onClick = onConfirm,
                enabled = confirmEnabled,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.CONTACT_PICKER_ADD_BUTTON),
            ) {
                Text(text = stringResource(R.string.compose_contact_picker_add_cta, selectedCount))
            }
        },
    )
}
