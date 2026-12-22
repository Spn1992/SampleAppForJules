package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.telephony.ContactLabelGroup

object ComposeRecipientGroupsTestTags {
    fun contactLabelRow(groupId: Long): String = "compose_contact_label_$groupId"

    fun savedListRow(listId: String): String = "compose_saved_list_$listId"

    fun savedListRenameButton(listId: String): String = "compose_saved_list_rename_$listId"

    fun savedListOverwriteButton(listId: String): String = "compose_saved_list_overwrite_$listId"

    fun savedListDeleteButton(listId: String): String = "compose_saved_list_delete_$listId"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposeRecipientGroupsSheet(
    uiState: ComposeUiState,
    onDismiss: () -> Unit,
    onSelectContactLabel: (ContactLabelGroup) -> Unit,
    onSelectSavedList: (SavedRecipientList) -> Unit,
    onRenameSavedList: (SavedRecipientList) -> Unit,
    onOverwriteSavedList: (SavedRecipientList) -> Unit,
    onDeleteSavedList: (SavedRecipientList) -> Unit,
    onAllowContactsClick: () -> Unit,
    onOpenContactsSettingsClick: () -> Unit,
) {
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = ComposeTestTags.RECIPIENT_GROUPS_SHEET,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.compose_groups_sheet_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.compose_groups_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SystemContactLabelsSection(
                hasReadContactsPermission = uiState.hasReadContactsPermission,
                contactsPermissionDeniedOnce = uiState.contactsPermissionDeniedOnce,
                isLoadingContactLabels = uiState.isLoadingContactLabels,
                contactLabels = uiState.contactLabels,
                onSelectContactLabel = onSelectContactLabel,
                onAllowContactsClick = onAllowContactsClick,
                onOpenContactsSettingsClick = onOpenContactsSettingsClick,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SavedRecipientListsSection(
                savedLists = uiState.savedRecipientLists,
                canOverwriteFromCurrent = uiState.canSaveRecipientList,
                onSelectSavedList = onSelectSavedList,
                onRenameSavedList = onRenameSavedList,
                onOverwriteSavedList = onOverwriteSavedList,
                onDeleteSavedList = onDeleteSavedList,
            )

            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.compose_groups_sheet_close))
            }
        }
    }
}

@Composable
private fun SystemContactLabelsSection(
    hasReadContactsPermission: Boolean,
    contactsPermissionDeniedOnce: Boolean,
    isLoadingContactLabels: Boolean,
    contactLabels: List<ContactLabelGroup>,
    onSelectContactLabel: (ContactLabelGroup) -> Unit,
    onAllowContactsClick: () -> Unit,
    onOpenContactsSettingsClick: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.compose_groups_system_labels_heading),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        when {
            !hasReadContactsPermission -> {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(ComposeTestTags.GROUPS_SHEET_CONTACTS_PERMISSION_ROW),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.compose_groups_contacts_permission_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick =
                                if (contactsPermissionDeniedOnce) {
                                    onOpenContactsSettingsClick
                                } else {
                                    onAllowContactsClick
                                },
                            shape = CircleShape,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(ComposeTestTags.GROUPS_SHEET_ALLOW_CONTACTS_BUTTON),
                        ) {
                            Text(
                                text =
                                    stringResource(
                                        if (contactsPermissionDeniedOnce) {
                                            R.string.compose_groups_open_settings_cta
                                        } else {
                                            R.string.compose_contacts_rationale_allow
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
            isLoadingContactLabels -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AccessibleProgressIndicator(
                        contentDescription = stringResource(R.string.compose_groups_loading_labels_cd),
                        variant = AccessibleProgressIndicatorVariant.Circular,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.compose_groups_loading_labels),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            contactLabels.isEmpty() -> {
                Text(
                    text = stringResource(R.string.compose_groups_empty_system_labels),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(ComposeTestTags.GROUPS_SHEET_EMPTY_LABELS_TEXT),
                )
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    contactLabels.forEach { group ->
                        ContactLabelRow(
                            group = group,
                            onClick = { onSelectContactLabel(group) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactLabelRow(
    group: ContactLabelGroup,
    onClick: () -> Unit,
) {
    val countText =
        pluralStringResource(
            R.plurals.compose_group_member_count,
            group.memberCount,
            group.memberCount,
        )
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .testTag(ComposeRecipientGroupsTestTags.contactLabelRow(group.groupId)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = countText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SavedRecipientListsSection(
    savedLists: List<SavedRecipientList>,
    canOverwriteFromCurrent: Boolean,
    onSelectSavedList: (SavedRecipientList) -> Unit,
    onRenameSavedList: (SavedRecipientList) -> Unit,
    onOverwriteSavedList: (SavedRecipientList) -> Unit,
    onDeleteSavedList: (SavedRecipientList) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.compose_groups_saved_lists_heading),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (savedLists.isEmpty()) {
            Text(
                text = stringResource(R.string.compose_groups_empty_saved_lists),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(ComposeTestTags.GROUPS_SHEET_EMPTY_SAVED_LISTS_TEXT),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                savedLists.forEach { savedList ->
                    SavedRecipientListRow(
                        savedList = savedList,
                        canOverwriteFromCurrent = canOverwriteFromCurrent,
                        onSelect = { onSelectSavedList(savedList) },
                        onRename = { onRenameSavedList(savedList) },
                        onOverwrite = { onOverwriteSavedList(savedList) },
                        onDelete = { onDeleteSavedList(savedList) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedRecipientListRow(
    savedList: SavedRecipientList,
    canOverwriteFromCurrent: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onOverwrite: () -> Unit,
    onDelete: () -> Unit,
) {
    val countText =
        pluralStringResource(
            R.plurals.compose_group_member_count,
            savedList.memberCount,
            savedList.memberCount,
        )
    val modeLabel =
        stringResource(
            if (savedList.defaultSendMode == MultiRecipientSendMode.MASS_SMS) {
                R.string.compose_mass_sms_mode_label
            } else {
                R.string.compose_group_mms_mode_label
            },
        )
    val subtitle = stringResource(R.string.compose_saved_list_subtitle_format, countText, modeLabel)
    val renameCd = stringResource(R.string.compose_saved_list_rename_cd, savedList.name)
    val overwriteCd = stringResource(R.string.compose_saved_list_overwrite_cd, savedList.name)
    val deleteCd = stringResource(R.string.compose_saved_list_delete_cd, savedList.name)

    Surface(
        onClick = onSelect,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .testTag(ComposeRecipientGroupsTestTags.savedListRow(savedList.id)),
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = savedList.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (canOverwriteFromCurrent) {
                    IconButton(
                        onClick = onOverwrite,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(ComposeRecipientGroupsTestTags.savedListOverwriteButton(savedList.id)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Save,
                            contentDescription = overwriteCd,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                IconButton(
                    onClick = onRename,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(ComposeRecipientGroupsTestTags.savedListRenameButton(savedList.id)),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = renameCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(ComposeRecipientGroupsTestTags.savedListDeleteButton(savedList.id)),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = deleteCd,
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ComposeSaveRecipientListDialog(
    initialName: String,
    isRenameMode: Boolean,
    errorMessage: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var nameInput by remember(initialName, isRenameMode) { mutableStateOf(initialName) }
    val nameFieldCd = stringResource(R.string.compose_save_list_name_input_cd)
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(ComposeTestTags.SAVE_LIST_DIALOG),
        title =
            stringResource(
                if (isRenameMode) {
                    R.string.compose_rename_list_dialog_title
                } else {
                    R.string.compose_save_list_dialog_title
                },
            ),
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!isRenameMode) {
                    Text(
                        text = stringResource(R.string.compose_save_list_dialog_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { next ->
                        nameInput = next.take(ComposeSavedListsStorage.MAX_LIST_NAME_LENGTH)
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.compose_save_list_name_label)) },
                    placeholder = { Text(stringResource(R.string.compose_save_list_name_placeholder)) },
                    isError = errorMessage != null,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = nameFieldCd }
                            .testTag(ComposeTestTags.SAVE_LIST_NAME_INPUT),
                )
                errorMessage?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .testTag(ComposeTestTags.SAVE_LIST_ERROR_TEXT)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(nameInput) },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.SAVE_LIST_CONFIRM_BUTTON),
            ) {
                Text(
                    stringResource(
                        if (isRenameMode) {
                            R.string.compose_rename_list_confirm_cta
                        } else {
                            R.string.compose_save_list_confirm_cta
                        },
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(ComposeTestTags.SAVE_LIST_CANCEL_BUTTON),
            ) {
                Text(stringResource(R.string.compose_cancel_action))
            }
        },
    )
}
