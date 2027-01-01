package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectFlowGroup
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectFlowGroupScope
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderAccentOption
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderIconOption
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Suppress("LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun CreateCustomFolderDialog(
    customFolders: List<CustomFolderSummary>,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
    onCreateWithStyle: ((name: String, iconKey: String?, accentColorKey: String?) -> Unit)? = null,
    isSaving: Boolean = false,
    errorMessage: String? = null,
    onClearError: () -> Unit = {},
    draft: CustomFolderEditorDraft? = null,
    onDraftChange: ((CustomFolderEditorDraft) -> Unit)? = null,
) {
    var localInput by rememberSaveable { mutableStateOf("") }
    var localSelectedIconKey by rememberSaveable { mutableStateOf<String?>(null) }
    var localSelectedAccentColorKey by rememberSaveable { mutableStateOf<String?>(null) }
    var localValidationError by rememberSaveable { mutableStateOf<String?>(null) }
    var localShowDiscardConfirm by rememberSaveable { mutableStateOf(false) }

    val input = draft?.input ?: localInput
    val selectedIconKey = if (draft != null) draft.selectedIconKey else localSelectedIconKey
    val selectedAccentColorKey = if (draft != null) draft.selectedAccentColorKey else localSelectedAccentColorKey
    val validationError = if (draft != null) draft.validationError else localValidationError
    val showDiscardConfirm = draft?.showDiscardConfirm ?: localShowDiscardConfirm

    fun updateDraft(
        nextInput: String = input,
        nextIconKey: String? = selectedIconKey,
        nextAccentColorKey: String? = selectedAccentColorKey,
        nextValidationError: String? = validationError,
        nextShowDiscardConfirm: Boolean = showDiscardConfirm,
    ) {
        if (draft != null && onDraftChange != null) {
            onDraftChange(
                CustomFolderEditorDraft(
                    input = nextInput,
                    selectedIconKey = nextIconKey,
                    selectedAccentColorKey = nextAccentColorKey,
                    validationError = nextValidationError,
                    showDiscardConfirm = nextShowDiscardConfirm,
                ),
            )
        } else {
            localInput = nextInput
            localSelectedIconKey = nextIconKey
            localSelectedAccentColorKey = nextAccentColorKey
            localValidationError = nextValidationError
            localShowDiscardConfirm = nextShowDiscardConfirm
        }
    }

    val emptyError = stringResource(R.string.settings_smart_sorting_create_folder_empty_error)
    val duplicateError = stringResource(R.string.settings_smart_sorting_create_folder_duplicate_error)
    val hasUnsavedChanges =
        input.isNotEmpty() || selectedIconKey != null || selectedAccentColorKey != null

    CustomFolderEditorDialog(
        title = stringResource(R.string.settings_smart_sorting_create_folder_dialog_title),
        confirmLabel = stringResource(R.string.settings_smart_sorting_create_folder_confirm),
        inputValue = input,
        onInputChange = {
            updateDraft(nextInput = it, nextValidationError = null)
            onClearError()
        },
        placeholder = stringResource(R.string.settings_smart_sorting_create_folder_input_placeholder),
        inputTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT,
        confirmTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON,
        cancelTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON,
        discardDialogTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_DIALOG,
        discardConfirmTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_CONFIRM_BUTTON,
        discardKeepTestTag = SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_KEEP_BUTTON,
        selectedIconKey = selectedIconKey,
        selectedAccentColorKey = selectedAccentColorKey,
        onSelectIconKey = {
            updateDraft(nextIconKey = it)
            onClearError()
        },
        onSelectAccentColorKey = {
            updateDraft(nextAccentColorKey = it)
            onClearError()
        },
        errorMessage = validationError ?: errorMessage,
        isSaving = isSaving,
        hasUnsavedChanges = hasUnsavedChanges,
        onConfirm = {
            val trimmed = input.trim()
            when {
                trimmed.isEmpty() -> updateDraft(nextValidationError = emptyError)
                customFolders.any { it.displayName.trim().equals(trimmed, ignoreCase = true) } ->
                    updateDraft(nextValidationError = duplicateError)
                onCreateWithStyle != null ->
                    onCreateWithStyle(trimmed, selectedIconKey, selectedAccentColorKey)
                else -> onCreate(trimmed)
            }
        },
        onDismiss = onDismiss,
        discardStateKey = "create_custom_folder",
        showDiscardConfirm = showDiscardConfirm,
        onShowDiscardConfirmChange = { updateDraft(nextShowDiscardConfirm = it) },
    )
}

@Suppress("LongParameterList", "CyclomaticComplexMethod")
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
    isSaving: Boolean = false,
    errorMessage: String? = null,
    onClearError: () -> Unit = {},
    draft: CustomFolderEditorDraft? = null,
    onDraftChange: ((CustomFolderEditorDraft) -> Unit)? = null,
) {
    val initialIconKey = remember(folder.folderId, folder.iconKey) { CustomFolderPalette.resolveIcon(folder.iconKey)?.key }
    val initialAccentKey =
        remember(folder.folderId, folder.accentColorKey) {
            CustomFolderPalette.resolveAccentColor(folder.accentColorKey)?.key
        }
    var localInput by rememberSaveable(folder.folderId, folder.displayName) { mutableStateOf(folder.displayName) }
    var localSelectedIconKey by rememberSaveable(folder.folderId, initialIconKey) { mutableStateOf(initialIconKey) }
    var localSelectedAccentColorKey by rememberSaveable(folder.folderId, initialAccentKey) {
        mutableStateOf(initialAccentKey)
    }
    var localValidationError by rememberSaveable(folder.folderId) { mutableStateOf<String?>(null) }
    var localShowDiscardConfirm by rememberSaveable(folder.folderId) { mutableStateOf(false) }

    val input = draft?.input ?: localInput
    val selectedIconKey = if (draft != null) draft.selectedIconKey else localSelectedIconKey
    val selectedAccentColorKey = if (draft != null) draft.selectedAccentColorKey else localSelectedAccentColorKey
    val validationError = if (draft != null) draft.validationError else localValidationError
    val showDiscardConfirm = draft?.showDiscardConfirm ?: localShowDiscardConfirm

    fun updateDraft(
        nextInput: String = input,
        nextIconKey: String? = selectedIconKey,
        nextAccentColorKey: String? = selectedAccentColorKey,
        nextValidationError: String? = validationError,
        nextShowDiscardConfirm: Boolean = showDiscardConfirm,
    ) {
        if (draft != null && onDraftChange != null) {
            onDraftChange(
                CustomFolderEditorDraft(
                    input = nextInput,
                    selectedIconKey = nextIconKey,
                    selectedAccentColorKey = nextAccentColorKey,
                    validationError = nextValidationError,
                    showDiscardConfirm = nextShowDiscardConfirm,
                ),
            )
        } else {
            localInput = nextInput
            localSelectedIconKey = nextIconKey
            localSelectedAccentColorKey = nextAccentColorKey
            localValidationError = nextValidationError
            localShowDiscardConfirm = nextShowDiscardConfirm
        }
    }

    val renameEmptyError = stringResource(R.string.settings_smart_sorting_rename_empty_error)
    val duplicateError = stringResource(R.string.settings_smart_sorting_create_folder_duplicate_error)
    val hasUnsavedChanges =
        input != folder.displayName ||
            selectedIconKey != initialIconKey ||
            selectedAccentColorKey != initialAccentKey

    CustomFolderEditorDialog(
        title = stringResource(R.string.settings_smart_sorting_edit_folder_dialog_title),
        confirmLabel = stringResource(R.string.settings_smart_sorting_rename_confirm),
        inputValue = input,
        onInputChange = {
            updateDraft(nextInput = it, nextValidationError = null)
            onClearError()
        },
        placeholder = null,
        inputTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT,
        confirmTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON,
        cancelTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_CANCEL_BUTTON,
        discardDialogTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_DIALOG,
        discardConfirmTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_CONFIRM_BUTTON,
        discardKeepTestTag = SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_KEEP_BUTTON,
        selectedIconKey = selectedIconKey,
        selectedAccentColorKey = selectedAccentColorKey,
        onSelectIconKey = {
            updateDraft(nextIconKey = it)
            onClearError()
        },
        onSelectAccentColorKey = {
            updateDraft(nextAccentColorKey = it)
            onClearError()
        },
        errorMessage = validationError ?: errorMessage,
        isSaving = isSaving,
        hasUnsavedChanges = hasUnsavedChanges,
        onConfirm = {
            val trimmed = input.trim()
            val hasDuplicate =
                customFolders.any { existing ->
                    existing.folderId != folder.folderId &&
                        existing.displayName.trim().equals(trimmed, ignoreCase = true)
                }
            val styleChanged =
                selectedIconKey != initialIconKey || selectedAccentColorKey != initialAccentKey
            when {
                trimmed.isEmpty() -> updateDraft(nextValidationError = renameEmptyError)
                hasDuplicate -> updateDraft(nextValidationError = duplicateError)
                onUpdateFolder != null && (trimmed != folder.displayName || styleChanged) ->
                    onUpdateFolder(
                        folder.folderId,
                        folder.displayName,
                        trimmed,
                        selectedIconKey,
                        selectedAccentColorKey,
                    )
                trimmed != folder.displayName -> onRename(folder.displayName, trimmed)
                else -> onDismiss()
            }
        },
        onDismiss = onDismiss,
        discardStateKey = folder.folderId,
        showDiscardConfirm = showDiscardConfirm,
        onShowDiscardConfirmChange = { updateDraft(nextShowDiscardConfirm = it) },
    )
}

@Suppress("LongParameterList")
@Composable
private fun CustomFolderEditorDialog(
    title: String,
    confirmLabel: String,
    inputValue: String,
    onInputChange: (String) -> Unit,
    placeholder: String?,
    inputTestTag: String,
    confirmTestTag: String,
    cancelTestTag: String,
    discardDialogTestTag: String,
    discardConfirmTestTag: String,
    discardKeepTestTag: String,
    selectedIconKey: String?,
    selectedAccentColorKey: String?,
    onSelectIconKey: (String?) -> Unit,
    onSelectAccentColorKey: (String?) -> Unit,
    errorMessage: String?,
    isSaving: Boolean,
    hasUnsavedChanges: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    discardStateKey: String = "custom_folder_editor",
    showDiscardConfirm: Boolean? = null,
    onShowDiscardConfirmChange: ((Boolean) -> Unit)? = null,
) {
    var localShowDiscardConfirm by rememberSaveable(discardStateKey) { mutableStateOf(false) }
    val effectiveShowDiscardConfirm = showDiscardConfirm ?: localShowDiscardConfirm
    val setShowDiscardConfirm: (Boolean) -> Unit = { next ->
        if (onShowDiscardConfirmChange != null) {
            onShowDiscardConfirmChange(next)
        } else {
            localShowDiscardConfirm = next
        }
    }
    val requestDismiss: () -> Unit = {
        if (!isSaving) {
            if (hasUnsavedChanges) {
                setShowDiscardConfirm(true)
            } else {
                onDismiss()
            }
        }
    }

    PrivateSmsAlertDialog(
        onDismissRequest = requestDismiss,
        title = title,
        modifier = Modifier.padding(horizontal = 24.dp),
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = !isSaving,
                dismissOnClickOutside = !isSaving,
            ),
        text = {
            Column(modifier = Modifier.imePadding()) {
                PrivateSmsLabeledTextField(
                    value = inputValue,
                    onValueChange = onInputChange,
                    label = stringResource(R.string.settings_smart_sorting_create_folder_input_label),
                    placeholder = placeholder,
                    errorMessage = errorMessage,
                    singleLine = true,
                    enabled = !isSaving,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(inputTestTag),
                )
                Spacer(modifier = Modifier.height(16.dp))
                CustomFolderAppearancePicker(
                    selectedIconKey = selectedIconKey,
                    selectedAccentColorKey = selectedAccentColorKey,
                    onSelectIconKey = { if (!isSaving) onSelectIconKey(it) },
                    onSelectAccentColorKey = { if (!isSaving) onSelectAccentColorKey(it) },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (!isSaving) onConfirm() },
                enabled = !isSaving,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(confirmTestTag),
            ) {
                Text(
                    text =
                        if (isSaving) {
                            stringResource(R.string.settings_smart_sorting_folder_saving)
                        } else {
                            confirmLabel
                        },
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = requestDismiss,
                enabled = !isSaving,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(cancelTestTag),
            ) {
                Text(text = stringResource(R.string.settings_smart_sorting_rename_cancel))
            }
        },
    )

    if (effectiveShowDiscardConfirm && !isSaving) {
        RuleEditorDiscardDialog(
            dialogTestTag = discardDialogTestTag,
            confirmTestTag = discardConfirmTestTag,
            dismissTestTag = discardKeepTestTag,
            onConfirmDiscard = {
                setShowDiscardConfirm(false)
                onDismiss()
            },
            onKeepEditing = { setShowDiscardConfirm(false) },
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
    val iconSectionLabel = stringResource(R.string.settings_custom_folder_icon_section_label)
    val colorSectionLabel = stringResource(R.string.settings_custom_folder_color_section_label)
    val noIconLabel = stringResource(R.string.settings_custom_folder_icon_none)
    val defaultColorLabel = stringResource(R.string.settings_custom_folder_color_default)
    val selectedStateLabel = stringResource(R.string.settings_custom_folder_option_selected_state)
    val notSelectedStateLabel = stringResource(R.string.settings_custom_folder_option_not_selected_state)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader(
            title = iconSectionLabel,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectFlowGroup(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SettingsTestTags.SETTINGS_CUSTOM_FOLDER_ICON_GROUP)
                    .semantics {
                        contentDescription = iconSectionLabel
                        collectionInfo =
                            CollectionInfo(
                                rowCount = 1,
                                columnCount = 1 + CustomFolderPalette.iconOptions.size,
                            )
                    },
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FolderIconOptionButton(
                option = null,
                contentLabel =
                    stringResource(
                        R.string.settings_custom_folder_icon_option_cd_format,
                        iconSectionLabel,
                        noIconLabel,
                    ),
                selectionStateLabel = if (selectedIconKey == null) selectedStateLabel else notSelectedStateLabel,
                isSelected = selectedIconKey == null,
                activeAccent = activeAccent,
                isDarkTheme = isDarkTheme,
                onClick = { onSelectIconKey(null) },
                modifier = Modifier.testTag(SettingsTestTags.folderIconOption(null)),
            )
            CustomFolderPalette.iconOptions.forEach { option ->
                val isSelected = selectedIconKey == option.key
                FolderIconOptionButton(
                    option = option,
                    contentLabel =
                        stringResource(
                            R.string.settings_custom_folder_icon_option_cd_format,
                            iconSectionLabel,
                            stringResource(option.labelRes),
                        ),
                    selectionStateLabel = if (isSelected) selectedStateLabel else notSelectedStateLabel,
                    isSelected = isSelected,
                    activeAccent = activeAccent,
                    isDarkTheme = isDarkTheme,
                    onClick = { onSelectIconKey(option.key) },
                    modifier = Modifier.testTag(SettingsTestTags.folderIconOption(option.key)),
                )
            }
        }

        SectionHeader(
            title = colorSectionLabel,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrivateSmsSingleSelectFlowGroup(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SettingsTestTags.SETTINGS_CUSTOM_FOLDER_COLOR_GROUP)
                    .semantics {
                        contentDescription = colorSectionLabel
                        collectionInfo =
                            CollectionInfo(
                                rowCount = 1,
                                columnCount = 1 + CustomFolderPalette.accentOptions.size,
                            )
                    },
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FolderAccentSwatchButton(
                option = null,
                contentLabel =
                    stringResource(
                        R.string.settings_custom_folder_color_option_cd_format,
                        colorSectionLabel,
                        defaultColorLabel,
                    ),
                selectionStateLabel =
                    if (selectedAccentColorKey == null) selectedStateLabel else notSelectedStateLabel,
                isSelected = selectedAccentColorKey == null,
                isDarkTheme = isDarkTheme,
                onClick = { onSelectAccentColorKey(null) },
                modifier = Modifier.testTag(SettingsTestTags.folderAccentOption(null)),
            )
            CustomFolderPalette.accentOptions.forEach { option ->
                val isSelected = selectedAccentColorKey == option.key
                FolderAccentSwatchButton(
                    option = option,
                    contentLabel =
                        stringResource(
                            R.string.settings_custom_folder_color_option_cd_format,
                            colorSectionLabel,
                            stringResource(option.labelRes),
                        ),
                    selectionStateLabel = if (isSelected) selectedStateLabel else notSelectedStateLabel,
                    isSelected = isSelected,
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
            border = LocalPrivateSmsExtendedColors.current.controlBorder,
        )
    }
    return FolderIconButtonColors(
        container = activeAccent?.selectedContainer(isDarkTheme) ?: MaterialTheme.colorScheme.secondaryContainer,
        content = activeAccent?.selectedContent(isDarkTheme) ?: MaterialTheme.colorScheme.onSecondaryContainer,
        border = activeAccent?.indicator(isDarkTheme) ?: MaterialTheme.colorScheme.primary,
    )
}

@Suppress("LongParameterList")
@Composable
private fun SingleSelectFlowGroupScope.FolderIconOptionButton(
    option: CustomFolderIconOption?,
    contentLabel: String,
    selectionStateLabel: String,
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
                .selectableRadioOption(
                    selected = isSelected,
                    onClick = onClick,
                    contentDescription = contentLabel,
                ).semantics {
                    stateDescription = selectionStateLabel
                },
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

@Suppress("LongParameterList")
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
    modifier: Modifier = Modifier,
) {
    val resolvedIcon = CustomFolderPalette.resolveIcon(folder.iconKey)
    val resolvedAccent = CustomFolderPalette.resolveAccentColor(folder.accentColorKey)
    val iconTint = resolvedAccent?.indicator(isDarkTheme) ?: MaterialTheme.colorScheme.primary
    val fontScale = LocalDensity.current.fontScale

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsTestTags.customFolderRow(folder.folderId)),
    ) {
        val stackControls =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
            )
        if (stackControls) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CustomFolderLabelContent(
                    folder = folder,
                    resolvedIcon = resolvedIcon,
                    resolvedAccent = resolvedAccent,
                    iconTint = iconTint,
                    isDarkTheme = isDarkTheme,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 32.dp),
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    CustomFolderRowActions(
                        folder = folder,
                        canMoveUp = canMoveUp,
                        canMoveDown = canMoveDown,
                        onMoveUp = onMoveUp,
                        onMoveDown = onMoveDown,
                        onEdit = onEdit,
                        onDelete = onDelete,
                    )
                }
            }
        } else {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                CustomFolderLabelContent(
                    folder = folder,
                    resolvedIcon = resolvedIcon,
                    resolvedAccent = resolvedAccent,
                    iconTint = iconTint,
                    isDarkTheme = isDarkTheme,
                    modifier = Modifier.weight(1f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CustomFolderRowActions(
                        folder = folder,
                        canMoveUp = canMoveUp,
                        canMoveDown = canMoveDown,
                        onMoveUp = onMoveUp,
                        onMoveDown = onMoveDown,
                        onEdit = onEdit,
                        onDelete = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomFolderLabelContent(
    folder: CustomFolderSummary,
    resolvedIcon: CustomFolderIconOption?,
    resolvedAccent: CustomFolderAccentOption?,
    iconTint: Color,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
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
            modifier =
                Modifier
                    .weight(1f)
                    .testTag(SettingsTestTags.customFolderLabel(folder.folderId)),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun CustomFolderRowActions(
    folder: CustomFolderSummary,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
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
                    R.string.settings_smart_sorting_edit_folder_cd,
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

@Suppress("LongParameterList")
@Composable
private fun SingleSelectFlowGroupScope.FolderAccentSwatchButton(
    option: CustomFolderAccentOption?,
    contentLabel: String,
    selectionStateLabel: String,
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
        if (isSelected) {
            MaterialTheme.colorScheme.primary
        } else {
            LocalPrivateSmsExtendedColors.current.controlBorder
        }
    Surface(
        modifier =
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .selectableRadioOption(
                    selected = isSelected,
                    onClick = onClick,
                    contentDescription = contentLabel,
                ).semantics {
                    stateDescription = selectionStateLabel
                },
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
