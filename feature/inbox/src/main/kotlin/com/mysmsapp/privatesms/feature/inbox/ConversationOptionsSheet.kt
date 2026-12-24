package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun ConversationOptionsSheet(
    isGroupMmsThread: Boolean,
    canOpenOrAddContact: Boolean,
    isSavedContact: Boolean,
    contactActionLabel: String,
    canSelectMessages: Boolean,
    triageActions: ConversationTopBarTriageActions,
    onDismiss: () -> Unit,
    onRenameGroup: () -> Unit,
    onOpenOrAddContact: () -> Unit,
    onSelectMessages: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val hasThreadActions =
        isGroupMmsThread ||
            canOpenOrAddContact ||
            canSelectMessages ||
            triageActions.onOpenAutoDeleteTimerSheet != null ||
            triageActions.onOpenJumpToDate != null ||
            triageActions.onExportChat != null

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "conversation_options_sheet",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.inbox_options_sheet_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.inbox_options_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.subtleText,
                )
            }

            if (hasThreadActions) {
                ConversationOptionsThreadActionsSection(
                    isGroupMmsThread = isGroupMmsThread,
                    canOpenOrAddContact = canOpenOrAddContact,
                    isSavedContact = isSavedContact,
                    contactActionLabel = contactActionLabel,
                    canSelectMessages = canSelectMessages,
                    triageActions = triageActions,
                    onDismiss = onDismiss,
                    onRenameGroup = onRenameGroup,
                    onOpenOrAddContact = onOpenOrAddContact,
                    onSelectMessages = onSelectMessages,
                )
                HorizontalDivider(
                    thickness = 1.dp,
                    color = extended.cardBorder,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }

            ConversationOptionsSectionHeader(
                title = stringResource(R.string.inbox_options_section_appearance),
            )
            ConversationOptionsActionRow(
                label = stringResource(R.string.inbox_menu_text_size),
                icon = Icons.Outlined.FormatSize,
                testTag = "conversation_menu_text_size",
                onClick = {
                    onDismiss()
                    triageActions.onOpenTextSizeControls()
                },
            )
            ConversationOptionsActionRow(
                label = stringResource(R.string.inbox_menu_chat_theme),
                icon = Icons.Outlined.Palette,
                testTag = "conversation_menu_chat_theme",
                onClick = {
                    onDismiss()
                    triageActions.onOpenChatThemePicker()
                },
            )
            triageActions.onToggleSubjectField?.let { onToggleSubjectField ->
                ConversationOptionsActionRow(
                    label =
                        stringResource(
                            if (triageActions.isSubjectFieldVisible) {
                                R.string.inbox_menu_hide_subject
                            } else {
                                R.string.inbox_menu_show_subject
                            },
                        ),
                    icon = Icons.Outlined.Edit,
                    testTag = "conversation_menu_toggle_subject",
                    onClick = {
                        onDismiss()
                        onToggleSubjectField()
                    },
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ConversationOptionsThreadActionsSection(
    isGroupMmsThread: Boolean,
    canOpenOrAddContact: Boolean,
    isSavedContact: Boolean,
    contactActionLabel: String,
    canSelectMessages: Boolean,
    triageActions: ConversationTopBarTriageActions,
    onDismiss: () -> Unit,
    onRenameGroup: () -> Unit,
    onOpenOrAddContact: () -> Unit,
    onSelectMessages: () -> Unit,
) {
    ConversationOptionsSectionHeader(
        title = stringResource(R.string.inbox_options_section_thread),
    )
    if (isGroupMmsThread) {
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_rename_group),
            icon = Icons.Outlined.Edit,
            testTag = "conversation_menu_rename_group",
            onClick = {
                onDismiss()
                onRenameGroup()
            },
        )
    }
    if (canOpenOrAddContact) {
        ConversationOptionsActionRow(
            label = contactActionLabel,
            icon = if (isSavedContact) Icons.Outlined.Person else Icons.Outlined.PersonAdd,
            testTag = "conversation_menu_contact_action",
            onClick = {
                onDismiss()
                onOpenOrAddContact()
            },
        )
    }
    if (canSelectMessages) {
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_select_messages),
            icon = Icons.Outlined.SelectAll,
            testTag = "conversation_menu_select_messages",
            onClick = {
                onDismiss()
                onSelectMessages()
            },
        )
    }
    triageActions.onOpenAutoDeleteTimerSheet?.let { onOpenAutoDeleteTimerSheet ->
        val currentTimerLabel = formatThreadAutoDeleteWindowLabel(triageActions.autoDeleteWindow)
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_auto_delete_timer),
            trailingLabel = currentTimerLabel,
            contentDescriptionOverride =
                stringResource(R.string.inbox_menu_auto_delete_timer_cd, currentTimerLabel),
            icon = Icons.Outlined.Timer,
            testTag = "conversation_menu_auto_delete_timer",
            onClick = {
                onDismiss()
                onOpenAutoDeleteTimerSheet()
            },
        )
    }
    triageActions.onOpenJumpToDate?.let { onOpenJumpToDate ->
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_jump_to_date),
            icon = Icons.Outlined.DateRange,
            testTag = "conversation_menu_jump_to_date",
            onClick = {
                onDismiss()
                onOpenJumpToDate()
            },
        )
    }
    triageActions.onExportChat?.let { onExportChat ->
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_export_conversation),
            icon = Icons.Outlined.Download,
            testTag = "conversation_menu_export_chat",
            onClick = {
                onDismiss()
                onExportChat()
            },
        )
    }
}

@Composable
private fun ConversationOptionsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .semantics { heading() },
    )
}

@Composable
private fun ConversationOptionsActionRow(
    label: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit,
    trailingLabel: String? = null,
    contentDescriptionOverride: String? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(
                    if (contentDescriptionOverride != null) {
                        Modifier.semantics(mergeDescendants = true) {
                            contentDescription = contentDescriptionOverride
                        }
                    } else {
                        Modifier
                    },
                ).clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (trailingLabel != null) {
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = trailingLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationAutoDeleteTimerSheet(
    selectedWindow: ThreadAutoDeleteWindow,
    onSelectWindow: (ThreadAutoDeleteWindow) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "conversation_auto_delete_sheet",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.inbox_auto_delete_sheet_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.inbox_auto_delete_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.subtleText,
                )
            }
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
            ) {
                ThreadAutoDeleteWindow.entries.forEach { option ->
                    val optionLabel = formatThreadAutoDeleteWindowLabel(option)
                    val isSelected = option == selectedWindow
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onSelectWindow(option)
                                        onDismiss()
                                    },
                                ).padding(horizontal = 20.dp, vertical = 10.dp)
                                .testTag("auto_delete_option_${option.name.lowercase(Locale.ROOT)}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = null,
                        )
                        Text(
                            text = optionLabel,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun formatThreadAutoDeleteWindowLabel(window: ThreadAutoDeleteWindow): String =
    when (window) {
        ThreadAutoDeleteWindow.OFF -> stringResource(R.string.inbox_auto_delete_option_off)
        ThreadAutoDeleteWindow.DAYS_1 -> stringResource(R.string.inbox_auto_delete_option_1_day)
        ThreadAutoDeleteWindow.DAYS_7 -> stringResource(R.string.inbox_auto_delete_option_7_days)
        ThreadAutoDeleteWindow.DAYS_30 -> stringResource(R.string.inbox_auto_delete_option_30_days)
        ThreadAutoDeleteWindow.DAYS_90 -> stringResource(R.string.inbox_auto_delete_option_90_days)
    }

@Composable
internal fun formatThreadAutoDeleteShortBadge(window: ThreadAutoDeleteWindow): String? =
    when (window) {
        ThreadAutoDeleteWindow.OFF -> null
        ThreadAutoDeleteWindow.DAYS_1 -> stringResource(R.string.inbox_auto_delete_short_1_day)
        ThreadAutoDeleteWindow.DAYS_7 -> stringResource(R.string.inbox_auto_delete_short_7_days)
        ThreadAutoDeleteWindow.DAYS_30 -> stringResource(R.string.inbox_auto_delete_short_30_days)
        ThreadAutoDeleteWindow.DAYS_90 -> stringResource(R.string.inbox_auto_delete_short_90_days)
    }
