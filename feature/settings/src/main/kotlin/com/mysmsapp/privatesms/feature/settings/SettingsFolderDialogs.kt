package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderAccentOption
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderIconOption
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette

@Composable
internal fun CreateCustomFolderDialog(
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
    onCreateWithStyle: ((name: String, iconKey: String?, accentColorKey: String?) -> Unit)? = null,
) {
    var input by remember { mutableStateOf("") }
    var selectedIconKey by remember { mutableStateOf<String?>(null) }
    var selectedAccentColorKey by remember { mutableStateOf<String?>(null) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val emptyError = stringResource(R.string.settings_smart_sorting_create_folder_empty_error)
    val duplicateError = stringResource(R.string.settings_smart_sorting_create_folder_duplicate_error)
    val hasUnsavedChanges =
        input.isNotEmpty() || selectedIconKey != null || selectedAccentColorKey != null
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    PrivateSmsAlertDialog(
        onDismissRequest = requestDismiss,
        title = stringResource(R.string.settings_smart_sorting_create_folder_dialog_title),
        modifier = Modifier.padding(horizontal = 24.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        text = {
            Column(modifier = Modifier.imePadding()) {
                PrivateSmsLabeledTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        validationError = null
                    },
                    label = stringResource(R.string.settings_smart_sorting_create_folder_input_label),
                    placeholder = stringResource(R.string.settings_smart_sorting_create_folder_input_placeholder),
                    errorMessage = validationError,
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT),
                )
                Spacer(modifier = Modifier.height(16.dp))
                CustomFolderAppearancePicker(
                    selectedIconKey = selectedIconKey,
                    selectedAccentColorKey = selectedAccentColorKey,
                    onSelectIconKey = { selectedIconKey = it },
                    onSelectAccentColorKey = { selectedAccentColorKey = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = input.trim()
                    when {
                        trimmed.isEmpty() -> validationError = emptyError
                        customFolders.any { it.displayName.trim().equals(trimmed, ignoreCase = true) } ->
                            validationError = duplicateError
                        onCreateWithStyle != null ->
                            onCreateWithStyle(trimmed, selectedIconKey, selectedAccentColorKey)
                        else -> onCreate(trimmed)
                    }
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_create_folder_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
            }
        },
    )

    if (showDiscardConfirm) {
        RuleEditorDiscardDialog(
            dialogTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_KEEP_BUTTON,
            onConfirmDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
        )
    }
}

@Composable
internal fun RenameCustomFolderDialog(
    folder: CustomFolderSummary,
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onRename: (oldName: String, newName: String) -> Unit,
    onUpdateFolder: (
        (
            folderId: String,
            oldName: String,
            newName: String,
            iconKey: String?,
            accentColorKey: String?,
        ) -> Unit
    )? = null,
) {
    val initialIconKey = remember(folder.folderId, folder.iconKey) { CustomFolderPalette.resolveIcon(folder.iconKey)?.key }
    val initialAccentKey =
        remember(folder.folderId, folder.accentColorKey) {
            CustomFolderPalette.resolveAccentColor(folder.accentColorKey)?.key
        }
    var input by remember(folder.folderId, folder.displayName) { mutableStateOf(folder.displayName) }
    var selectedIconKey by remember(folder.folderId, initialIconKey) { mutableStateOf(initialIconKey) }
    var selectedAccentColorKey by remember(folder.folderId, initialAccentKey) { mutableStateOf(initialAccentKey) }
    var validationError by remember(folder.folderId) { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(folder.folderId) { mutableStateOf(false) }
    val renameEmptyError = stringResource(R.string.settings_smart_sorting_rename_empty_error)
    val duplicateError = stringResource(R.string.settings_smart_sorting_create_folder_duplicate_error)
    val hasUnsavedChanges =
        input != folder.displayName ||
            selectedIconKey != initialIconKey ||
            selectedAccentColorKey != initialAccentKey
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    PrivateSmsAlertDialog(
        onDismissRequest = requestDismiss,
        title = stringResource(R.string.settings_smart_sorting_rename_dialog_title),
        modifier = Modifier.padding(horizontal = 24.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        text = {
            Column(modifier = Modifier.imePadding()) {
                PrivateSmsLabeledTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        validationError = null
                    },
                    label = stringResource(R.string.settings_smart_sorting_rename_dialog_title),
                    errorMessage = validationError,
                    singleLine = true,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT),
                )
                Spacer(modifier = Modifier.height(16.dp))
                CustomFolderAppearancePicker(
                    selectedIconKey = selectedIconKey,
                    selectedAccentColorKey = selectedAccentColorKey,
                    onSelectIconKey = { selectedIconKey = it },
                    onSelectAccentColorKey = { selectedAccentColorKey = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = input.trim()
                    if (trimmed.isEmpty()) {
                        validationError = renameEmptyError
                        return@TextButton
                    }
                    val hasDuplicate =
                        customFolders.any { existing ->
                            existing.folderId != folder.folderId &&
                                existing.displayName.trim().equals(trimmed, ignoreCase = true)
                        }
                    if (hasDuplicate) {
                        validationError = duplicateError
                        return@TextButton
                    }
                    val styleChanged =
                        selectedIconKey != initialIconKey || selectedAccentColorKey != initialAccentKey
                    if (onUpdateFolder != null && (trimmed != folder.displayName || styleChanged)) {
                        onUpdateFolder(
                            folder.folderId,
                            folder.displayName,
                            trimmed,
                            selectedIconKey,
                            selectedAccentColorKey,
                        )
                    } else if (trimmed != folder.displayName) {
                        onRename(folder.displayName, trimmed)
                    }
                    onDismiss()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_rename_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CANCEL_BUTTON),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
            }
        },
    )

    if (showDiscardConfirm) {
        RuleEditorDiscardDialog(
            dialogTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_DIALOG,
            confirmTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_CONFIRM_BUTTON,
            dismissTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_KEEP_BUTTON,
            onConfirmDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirm = false },
        )
    }
}

@Composable
internal fun CustomFolderAppearancePicker(
    selectedIconKey: String?,
    selectedAccentColorKey: String?,
    onSelectIconKey: (String?) -> Unit,
    onSelectAccentColorKey: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val activeAccent = CustomFolderPalette.resolveAccentColor(selectedAccentColorKey)
    val noIconLabel = stringResource(R.string.settings_custom_folder_icon_none)
    val defaultColorLabel = stringResource(R.string.settings_custom_folder_color_default)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_custom_folder_icon_section_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FolderIconOptionButton(
                option = null,
                contentLabel = noIconLabel,
                isSelected = selectedIconKey == null,
                activeAccent = activeAccent,
                isDarkTheme = isDarkTheme,
                onClick = { onSelectIconKey(null) },
                modifier = Modifier.testTag(SettingsTestTags.folderIconOption(null)),
            )
            CustomFolderPalette.iconOptions.forEach { option ->
                FolderIconOptionButton(
                    option = option,
                    contentLabel = option.label,
                    isSelected = selectedIconKey == option.key,
                    activeAccent = activeAccent,
                    isDarkTheme = isDarkTheme,
                    onClick = { onSelectIconKey(option.key) },
                    modifier = Modifier.testTag(SettingsTestTags.folderIconOption(option.key)),
                )
            }
        }

        Text(
            text = stringResource(R.string.settings_custom_folder_color_section_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FolderAccentSwatchButton(
                option = null,
                contentLabel = defaultColorLabel,
                isSelected = selectedAccentColorKey == null,
                isDarkTheme = isDarkTheme,
                onClick = { onSelectAccentColorKey(null) },
                modifier = Modifier.testTag(SettingsTestTags.folderAccentOption(null)),
            )
            CustomFolderPalette.accentOptions.forEach { option ->
                FolderAccentSwatchButton(
                    option = option,
                    contentLabel = option.label,
                    isSelected = selectedAccentColorKey == option.key,
                    isDarkTheme = isDarkTheme,
                    onClick = { onSelectAccentColorKey(option.key) },
                    modifier = Modifier.testTag(SettingsTestTags.folderAccentOption(option.key)),
                )
            }
        }
    }
}

private data class FolderIconButtonColors(
    val container: Color,
    val content: Color,
    val border: Color,
)

@Composable
private fun resolveFolderIconButtonColors(
    isSelected: Boolean,
    activeAccent: CustomFolderAccentOption?,
    isDarkTheme: Boolean,
): FolderIconButtonColors {
    if (!isSelected) {
        return FolderIconButtonColors(
            container = MaterialTheme.colorScheme.surface,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
            border = MaterialTheme.colorScheme.outline,
        )
    }
    return FolderIconButtonColors(
        container = activeAccent?.selectedContainer(isDarkTheme) ?: MaterialTheme.colorScheme.secondaryContainer,
        content = activeAccent?.selectedContent(isDarkTheme) ?: MaterialTheme.colorScheme.onSecondaryContainer,
        border = activeAccent?.indicator(isDarkTheme) ?: MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun FolderIconOptionButton(
    option: CustomFolderIconOption?,
    contentLabel: String,
    isSelected: Boolean,
    activeAccent: CustomFolderAccentOption?,
    isDarkTheme: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = resolveFolderIconButtonColors(isSelected, activeAccent, isDarkTheme)
    Surface(
        modifier =
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .semantics { contentDescription = contentLabel }
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
        shape = CircleShape,
        color = colors.container,
        border = BorderStroke(if (isSelected) 2.dp else 1.dp, colors.border),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = option?.imageVector ?: Icons.Filled.Block,
                contentDescription = null,
                tint = colors.content,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun SettingsCustomFolderRow(
    folder: CustomFolderSummary,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isDarkTheme: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val resolvedIcon = CustomFolderPalette.resolveIcon(folder.iconKey)
    val resolvedAccent = CustomFolderPalette.resolveAccentColor(folder.accentColorKey)
    val iconTint = resolvedAccent?.indicator(isDarkTheme) ?: MaterialTheme.colorScheme.primary
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (resolvedIcon != null) {
                Icon(
                    imageVector = resolvedIcon.imageVector,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
            } else if (resolvedAccent != null) {
                Box(
                    modifier =
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(resolvedAccent.indicator(isDarkTheme)),
                )
            }
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onMoveUp,
                enabled = canMoveUp,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsTestTags.moveFolderUpButton(folder.folderId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowUp,
                    contentDescription =
                        stringResource(
                            R.string.settings_custom_folder_move_up_cd,
                            folder.displayName,
                        ),
                    tint =
                        if (canMoveUp) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                )
            }
            IconButton(
                onClick = onMoveDown,
                enabled = canMoveDown,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsTestTags.moveFolderDownButton(folder.folderId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription =
                        stringResource(
                            R.string.settings_custom_folder_move_down_cd,
                            folder.displayName,
                        ),
                    tint =
                        if (canMoveDown) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                )
            }
            IconButton(
                onClick = onEdit,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsTestTags.renameFolderButton(folder.folderId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Edit,
                    contentDescription =
                        stringResource(
                            R.string.settings_smart_sorting_rename_folder_cd,
                            folder.displayName,
                        ),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(SettingsTestTags.deleteFolderButton(folder.folderId)),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription =
                        stringResource(
                            R.string.settings_smart_sorting_delete_folder_cd,
                            folder.displayName,
                        ),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun FolderAccentSwatchButton(
    option: CustomFolderAccentOption?,
    contentLabel: String,
    isSelected: Boolean,
    isDarkTheme: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val swatchFill: Color =
        option?.indicator(isDarkTheme) ?: MaterialTheme.colorScheme.surfaceContainerHighest
    val checkTint: Color =
        if (option != null) {
            if (isDarkTheme) Color(0xFF0B1414) else Color.White
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    val ringColor: Color =
        if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Surface(
        modifier =
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .semantics { contentDescription = contentLabel }
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (isSelected) 2.dp else 1.dp, ringColor),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier =
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(swatchFill),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = checkTint,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
