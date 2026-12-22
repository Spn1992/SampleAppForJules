package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleActionRowLayout
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.telephony.ContactLabelGroup

data class SavedRecipientListDeletionSnapshot(
    val list: SavedRecipientList,
    val originalIndex: Int,
)

sealed interface SavedRecipientListSheetFeedback {
    val id: Long

    data class Deleted(
        override val id: Long,
        val snapshot: SavedRecipientListDeletionSnapshot,
    ) : SavedRecipientListSheetFeedback

    data class Overwritten(
        override val id: Long,
        val listName: String,
    ) : SavedRecipientListSheetFeedback
}

object ComposeRecipientGroupsTestTags {
    const val OVERWRITE_CONFIRM_DIALOG = "compose_saved_list_overwrite_confirm_dialog"
    const val OVERWRITE_CONFIRM_BUTTON = "compose_saved_list_overwrite_confirm_button"
    const val OVERWRITE_DISMISS_BUTTON = "compose_saved_list_overwrite_dismiss_button"
    const val SHEET_SNACKBAR_HOST = "compose_recipient_groups_sheet_snackbar_host"

    fun contactLabelRow(groupId: Long): String = "compose_contact_label_$groupId"

    fun savedListRow(listId: String): String = "compose_saved_list_$listId"

    fun savedListOverflowButton(listId: String): String = "compose_saved_list_overflow_$listId"

    fun savedListOverflowMenu(listId: String): String = "compose_saved_list_overflow_menu_$listId"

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
    onUndoDeleteSavedList: (SavedRecipientListDeletionSnapshot) -> Unit = {},
    onConsumeSheetFeedback: (Long) -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val accessibilityManager = LocalAccessibilityManager.current
    val resources = LocalResources.current
    var pendingOverwriteList by remember { mutableStateOf<SavedRecipientList?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    LaunchedEffect(uiState.savedRecipientListSheetFeedback?.id) {
        val feedback = uiState.savedRecipientListSheetFeedback ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val (message, actionLabel) =
            when (feedback) {
                is SavedRecipientListSheetFeedback.Deleted ->
                    resources.getString(
                        R.string.compose_saved_list_deleted_snackbar,
                        feedback.snapshot.list.name,
                    ) to resources.getString(R.string.compose_saved_list_undo_cta)
                is SavedRecipientListSheetFeedback.Overwritten ->
                    resources.getString(
                        R.string.compose_saved_list_updated_status,
                        feedback.listName,
                    ) to null
            }
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = message,
                actionLabel = actionLabel,
            )
        if (result == SnackbarResult.ActionPerformed && feedback is SavedRecipientListSheetFeedback.Deleted) {
            onUndoDeleteSavedList(feedback.snapshot)
        } else {
            onConsumeSheetFeedback(feedback.id)
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = ComposeTestTags.RECIPIENT_GROUPS_SHEET,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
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
                    onRequestOverwriteSavedList = { savedList -> pendingOverwriteList = savedList },
                    onDeleteSavedList = onDeleteSavedList,
                )
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(ComposeRecipientGroupsTestTags.SHEET_SNACKBAR_HOST),
            ) { data ->
                Snackbar(
                    action =
                        data.visuals.actionLabel?.let { label ->
                            {
                                TextButton(
                                    onClick = { data.performAction() },
                                    colors =
                                        ButtonDefaults.textButtonColors(
                                            contentColor = SnackbarDefaults.actionColor,
                                        ),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(text = label)
                                }
                            }
                        },
                    dismissAction =
                        if (data.visuals.withDismissAction) {
                            {
                                IconButton(
                                    onClick = { data.dismiss() },
                                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.compose_saved_list_dismiss_snackbar_cd),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                ) {
                    Text(text = data.visuals.message)
                }
            }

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

    pendingOverwriteList?.let { target ->
        val currentMemberCountText =
            pluralStringResource(
                R.plurals.compose_group_member_count,
                target.memberCount,
                target.memberCount,
            )
        val replacementCount = uiState.parsedRecipients.size
        val replacementCountText =
            pluralStringResource(
                R.plurals.compose_group_member_count,
                replacementCount,
                replacementCount,
            )
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.compose_saved_list_overwrite_dialog_title),
            impactSummary =
                stringResource(
                    R.string.compose_saved_list_overwrite_dialog_summary,
                    target.name,
                    currentMemberCountText,
                    replacementCountText,
                ),
            confirmLabel = stringResource(R.string.compose_saved_list_overwrite_confirm_cta),
            onConfirm = {
                pendingOverwriteList = null
                onOverwriteSavedList(target)
            },
            onDismiss = { pendingOverwriteList = null },
            dialogTestTag = ComposeRecipientGroupsTestTags.OVERWRITE_CONFIRM_DIALOG,
            confirmTestTag = ComposeRecipientGroupsTestTags.OVERWRITE_CONFIRM_BUTTON,
            dismissTestTag = ComposeRecipientGroupsTestTags.OVERWRITE_DISMISS_BUTTON,
        )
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
    PrivateSmsInteractiveRowSurface(
        onClick = onClick,
        modifier =
            Modifier
                .fillMaxWidth()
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
    onRequestOverwriteSavedList: (SavedRecipientList) -> Unit,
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
                        onRequestOverwrite = { onRequestOverwriteSavedList(savedList) },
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
    onRequestOverwrite: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember(savedList.id) { mutableStateOf(false) }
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
    val moreOptionsCd = stringResource(R.string.compose_saved_list_more_options_cd, savedList.name)
    val renameCd = stringResource(R.string.compose_saved_list_rename_cd, savedList.name)
    val overwriteCd = stringResource(R.string.compose_saved_list_overwrite_cd, savedList.name)
    val deleteCd = stringResource(R.string.compose_saved_list_delete_cd, savedList.name)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = PrivateSmsInteractiveSurfaceDefaults.containerColor(),
        border = PrivateSmsInteractiveSurfaceDefaults.border(),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = PrivateSmsInteractiveSurfaceDefaults.MinRowHeight),
    ) {
        AccessibleActionRowLayout(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(end = 4.dp),
            horizontalSpacing = 8.dp,
            verticalAlignment = Alignment.CenterVertically,
            trailing = {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(ComposeRecipientGroupsTestTags.savedListOverflowButton(savedList.id)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = moreOptionsCd,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.testTag(ComposeRecipientGroupsTestTags.savedListOverflowMenu(savedList.id)),
                    ) {
                        if (canOverwriteFromCurrent) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.compose_saved_list_menu_overwrite)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.Save,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onRequestOverwrite()
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics { contentDescription = overwriteCd }
                                        .testTag(ComposeRecipientGroupsTestTags.savedListOverwriteButton(savedList.id)),
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.compose_saved_list_menu_rename)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = renameCd }
                                    .testTag(ComposeRecipientGroupsTestTags.savedListRenameButton(savedList.id)),
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.compose_saved_list_menu_delete),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = deleteCd }
                                    .testTag(ComposeRecipientGroupsTestTags.savedListDeleteButton(savedList.id)),
                        )
                    }
                }
            },
        ) { primaryModifier ->
            Column(
                modifier =
                    primaryModifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = onSelect)
                        .testTag(ComposeRecipientGroupsTestTags.savedListRow(savedList.id))
                        .padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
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
