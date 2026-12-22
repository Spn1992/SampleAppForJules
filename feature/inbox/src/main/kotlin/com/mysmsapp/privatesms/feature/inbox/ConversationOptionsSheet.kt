package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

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
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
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
    }
}
