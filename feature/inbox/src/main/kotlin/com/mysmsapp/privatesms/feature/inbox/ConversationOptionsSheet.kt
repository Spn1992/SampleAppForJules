package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PromoReenableConfirmationDialog
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import java.util.Locale

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun ConversationOptionsSheet(
    isGroupMmsThread: Boolean,
    canSelectMessages: Boolean,
    triageActions: ConversationTopBarTriageActions,
    onDismiss: () -> Unit,
    onOpenThreadGallery: () -> Unit,
    onRenameGroup: () -> Unit,
    onAddPeople: (() -> Unit)? = null,
    onSelectMessages: () -> Unit,
    onOpenDetailsAndPrivacy: () -> Unit,
    onMoveConversationToTrash: () -> Unit,
    promoOptOutMode: PromoOptOutMode? = (triageActions.onUndoPromoOptOut as? PromoOptOutUndoAction)?.mode,
    promoOptOutSender: String? = (triageActions.onUndoPromoOptOut as? PromoOptOutUndoAction)?.senderAddress,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    var showReenablePromoDialog by remember { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "conversation_options_sheet",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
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

            ConversationOptionsThreadActionsSection(
                isGroupMmsThread = isGroupMmsThread,
                canSelectMessages = canSelectMessages,
                triageActions = triageActions,
                onDismiss = onDismiss,
                onRequestReenablePromoConfirmation = { showReenablePromoDialog = true },
                onOpenThreadGallery = onOpenThreadGallery,
                onRenameGroup = onRenameGroup,
                onAddPeople = onAddPeople,
                onSelectMessages = onSelectMessages,
                onOpenDetailsAndPrivacy = onOpenDetailsAndPrivacy,
            )
            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            ConversationOptionsActionRow(
                label = stringResource(R.string.inbox_message_actions_move_to_trash),
                icon = Icons.Outlined.Delete,
                testTag = "conversation_menu_move_to_trash",
                isDestructive = true,
                onClick = {
                    onDismiss()
                    onMoveConversationToTrash()
                },
            )
        }
    }

    if (showReenablePromoDialog && triageActions.isPromoOptedOut) {
        PromoReenableConfirmationDialog(
            senderAddress = promoOptOutSender.orEmpty(),
            mode = promoOptOutMode ?: PromoOptOutMode.LOCAL_PROMO_MUTE,
            isBusy = triageActions.isPromoOptOutBusy,
            onConfirm = {
                showReenablePromoDialog = false
                onDismiss()
                triageActions.onUndoPromoOptOut()
            },
            onDismiss = { showReenablePromoDialog = false },
        )
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
internal fun ConversationDetailsAndPrivacySheet(
    isGroupMmsThread: Boolean,
    triageActions: ConversationTopBarTriageActions,
    onDismiss: () -> Unit,
    onLockConversationToVault: () -> Unit,
    onBlockSender: () -> Unit,
    onReportSpam1909: () -> Unit,
    promoOptOutMode: PromoOptOutMode? = (triageActions.onUndoPromoOptOut as? PromoOptOutUndoAction)?.mode,
    promoOptOutSender: String? = (triageActions.onUndoPromoOptOut as? PromoOptOutUndoAction)?.senderAddress,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    var showReenablePromoDialog by remember { mutableStateOf(false) }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "conversation_details_and_privacy_sheet",
        scrollable = false,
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
                    text = stringResource(R.string.inbox_details_sheet_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.inbox_details_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = extended.subtleText,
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
            if (triageActions.onOpenSignatureOverrideSheet != null || triageActions.onExportChat != null) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = extended.cardBorder,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                ConversationOptionsSectionHeader(
                    title = stringResource(R.string.inbox_options_section_messaging_data),
                )
                triageActions.onOpenSignatureOverrideSheet?.let { onOpenSignatureOverrideSheet ->
                    val currentSignatureLabel =
                        formatConversationSignatureOverrideLabel(triageActions.conversationSignatureOverride)
                    ConversationOptionsActionRow(
                        label = stringResource(R.string.inbox_menu_signature),
                        trailingLabel = currentSignatureLabel,
                        contentDescriptionOverride =
                            stringResource(R.string.inbox_menu_signature_cd, currentSignatureLabel),
                        icon = Icons.Outlined.Edit,
                        testTag = "conversation_menu_signature",
                        onClick = {
                            onDismiss()
                            onOpenSignatureOverrideSheet()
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
            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            ConversationOptionsPrivacyActionsSection(
                isGroupMmsThread = isGroupMmsThread,
                triageActions = triageActions,
                onDismiss = onDismiss,
                onRequestReenablePromoConfirmation = { showReenablePromoDialog = true },
                onLockConversationToVault = onLockConversationToVault,
                onBlockSender = onBlockSender,
                onReportSpam1909 = onReportSpam1909,
            )
        }
    }

    if (showReenablePromoDialog && triageActions.isPromoOptedOut) {
        PromoReenableConfirmationDialog(
            senderAddress = promoOptOutSender.orEmpty(),
            mode = promoOptOutMode ?: PromoOptOutMode.LOCAL_PROMO_MUTE,
            isBusy = triageActions.isPromoOptOutBusy,
            onConfirm = {
                showReenablePromoDialog = false
                onDismiss()
                triageActions.onUndoPromoOptOut()
            },
            onDismiss = { showReenablePromoDialog = false },
        )
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun ConversationOptionsThreadActionsSection(
    isGroupMmsThread: Boolean,
    canSelectMessages: Boolean,
    triageActions: ConversationTopBarTriageActions,
    onDismiss: () -> Unit,
    onRequestReenablePromoConfirmation: () -> Unit,
    onOpenThreadGallery: () -> Unit,
    onRenameGroup: () -> Unit,
    onAddPeople: (() -> Unit)? = null,
    onSelectMessages: () -> Unit,
    onOpenDetailsAndPrivacy: () -> Unit,
) {
    ConversationOptionsSectionHeader(
        title = stringResource(R.string.inbox_options_section_thread),
    )
    triageActions.onMarkAsUnread?.let { onMarkAsUnread ->
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_mark_unread),
            icon = Icons.Outlined.MarkEmailUnread,
            testTag = "conversation_menu_mark_unread",
            onClick = {
                onDismiss()
                onMarkAsUnread()
            },
        )
    }
    triageActions.onToggleArchive?.let { onToggleArchive ->
        val (archiveLabelRes, archiveIcon) =
            if (triageActions.isArchived) {
                R.string.inbox_menu_unarchive to Icons.Outlined.Unarchive
            } else {
                R.string.inbox_menu_archive to Icons.Outlined.Archive
            }
        ConversationOptionsActionRow(
            label = stringResource(archiveLabelRes),
            icon = archiveIcon,
            testTag = "conversation_menu_archive",
            onClick = {
                onDismiss()
                onToggleArchive()
            },
        )
    }
    ConversationOptionsActionRow(
        label =
            if (triageActions.isMuted) {
                stringResource(R.string.inbox_menu_notification_settings_muted)
            } else {
                stringResource(R.string.inbox_menu_notification_settings)
            },
        icon =
            if (triageActions.isMuted) {
                Icons.Outlined.NotificationsOff
            } else {
                Icons.Outlined.NotificationsActive
            },
        testTag = "conversation_menu_notification_settings",
        onClick = {
            onDismiss()
            triageActions.onOpenNotificationSettings()
        },
    )
    ConversationOptionsActionRow(
        label = stringResource(R.string.inbox_menu_remind_me),
        icon = Icons.Outlined.NotificationsActive,
        testTag = "conversation_menu_remind_me",
        onClick = {
            onDismiss()
            triageActions.onOpenRemindMeSheet()
        },
    )
    ConversationOptionsActionRow(
        label = stringResource(R.string.inbox_menu_media_links_starred),
        icon = Icons.Outlined.Folder,
        testTag = "conversation_menu_media_links_files",
        onClick = {
            onDismiss()
            onOpenThreadGallery()
        },
    )
    if (isGroupMmsThread) {
        if (onAddPeople != null) {
            ConversationOptionsActionRow(
                label = stringResource(R.string.inbox_group_add_people),
                icon = Icons.Outlined.PersonAdd,
                testTag = "conversation_menu_add_people",
                contentDescriptionOverride = stringResource(R.string.inbox_group_add_people_cd),
                onClick = {
                    onDismiss()
                    onAddPeople()
                },
            )
        }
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
    triageActions.onAddToHomeScreen?.let { onAddToHomeScreen ->
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_add_to_home_screen),
            icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
            testTag = "conversation_menu_add_to_home_screen",
            onClick = {
                onDismiss()
                onAddToHomeScreen()
            },
        )
    }
    if (!isGroupMmsThread && triageActions.showPromoUnsubscribe) {
        ConversationPromoUnsubscribeActionRow(
            isPromoOptedOut = triageActions.isPromoOptedOut,
            testTag = "conversation_menu_unsubscribe",
            onRequestPromoUnsubscribe = {
                onDismiss()
                triageActions.onRequestPromoUnsubscribe()
            },
            onRequestReenableConfirmation = onRequestReenablePromoConfirmation,
        )
    }
    ConversationOptionsActionRow(
        label = stringResource(R.string.inbox_menu_details_and_privacy),
        icon = Icons.Outlined.Info,
        trailingIcon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
        testTag = "conversation_menu_details_and_privacy",
        onClick = {
            onDismiss()
            onOpenDetailsAndPrivacy()
        },
    )
}

@Suppress("LongParameterList")
@Composable
private fun ConversationOptionsPrivacyActionsSection(
    isGroupMmsThread: Boolean,
    triageActions: ConversationTopBarTriageActions,
    onDismiss: () -> Unit,
    onRequestReenablePromoConfirmation: () -> Unit,
    onLockConversationToVault: () -> Unit,
    onBlockSender: () -> Unit,
    onReportSpam1909: () -> Unit,
) {
    ConversationOptionsSectionHeader(
        title = stringResource(R.string.inbox_options_section_privacy),
    )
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
    ConversationOptionsActionRow(
        label = stringResource(R.string.inbox_menu_lock_to_vault),
        icon = Icons.Outlined.Lock,
        testTag = "conversation_menu_lock_to_vault",
        onClick = {
            onDismiss()
            onLockConversationToVault()
        },
    )
    if (triageActions.showEmptySpam) {
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_empty_spam),
            icon = Icons.Outlined.DeleteSweep,
            testTag = "conversation_menu_empty_spam",
            isDestructive = true,
            onClick = {
                onDismiss()
                triageActions.onRequestEmptySpam()
            },
        )
    }
    if (!isGroupMmsThread) {
        if (triageActions.showPromoUnsubscribe) {
            ConversationPromoUnsubscribeActionRow(
                isPromoOptedOut = triageActions.isPromoOptedOut,
                testTag = "conversation_details_menu_unsubscribe",
                onRequestPromoUnsubscribe = {
                    onDismiss()
                    triageActions.onRequestPromoUnsubscribe()
                },
                onRequestReenableConfirmation = onRequestReenablePromoConfirmation,
            )
        }
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_block_sender),
            icon = Icons.Outlined.Block,
            testTag = "conversation_menu_block_sender",
            isDestructive = true,
            onClick = {
                onDismiss()
                onBlockSender()
            },
        )
        ConversationOptionsActionRow(
            label = stringResource(R.string.inbox_menu_report_spam),
            icon = Icons.Outlined.Report,
            testTag = "conversation_menu_report_1909",
            isDestructive = true,
            onClick = {
                onDismiss()
                onReportSpam1909()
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

@Suppress("LongParameterList")
@Composable
internal fun ConversationOptionsActionRow(
    label: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit,
    trailingLabel: String? = null,
    trailingIcon: ImageVector? = null,
    contentDescriptionOverride: String? = null,
    isDestructive: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val iconTint = if (isDestructive) colors.error else colors.onSurfaceVariant
    val labelColor = if (isDestructive) colors.error else colors.onSurface
    AdaptiveKeyValueRow(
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
        horizontalSpacing = 14.dp,
        verticalSpacing = 4.dp,
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
            )
        },
        labelContent = { labelModifier ->
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = labelColor,
                modifier = labelModifier,
            )
        },
        valueContent = {
            if (trailingLabel != null) {
                Text(
                    text = trailingLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            } else if (trailingIcon != null) {
                Icon(
                    imageVector = trailingIcon,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                )
            }
        },
    )
}

internal data class AutoDeleteRetroactiveImpactPreview(
    val messages: List<EvaluatedSmsMessage> = emptyList(),
    val starredMessageIds: Set<String> = emptySet(),
    val pinnedMessageId: String? = null,
    val pinnedMessageIds: Set<String> = emptySet(),
    val hasMoreOlderMessages: Boolean = false,
    val nowMillis: Long = System.currentTimeMillis(),
) {
    fun countExpiringMessages(option: ThreadAutoDeleteWindow): Int {
        if (!option.isEnabled) return 0
        val cutoffMillis = nowMillis - option.retentionMillis
        return messages.count { item ->
            val messageId = item.sms.messageId
            val timestamp = item.sms.timestampEpochMs
            timestamp > 0L &&
                timestamp < cutoffMillis &&
                messageId !in starredMessageIds &&
                messageId != pinnedMessageId &&
                messageId !in pinnedMessageIds
        }
    }
}

@Composable
internal fun ConversationAutoDeleteTimerSheet(
    selectedWindow: ThreadAutoDeleteWindow,
    onSelectWindow: (ThreadAutoDeleteWindow) -> Unit,
    onDismiss: () -> Unit,
    recycleBinRetentionWindow: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
    impactPreview: AutoDeleteRetroactiveImpactPreview = AutoDeleteRetroactiveImpactPreview(),
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    var pendingWindow by remember(selectedWindow) { mutableStateOf<ThreadAutoDeleteWindow?>(null) }
    val highlightedWindow = pendingWindow ?: selectedWindow

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        testTag = "conversation_auto_delete_sheet",
        scrollable = false,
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
                    text =
                        stringResource(
                            R.string.inbox_auto_delete_sheet_subtitle,
                            recycleBinRetentionWindow.days,
                        ),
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
                    val isSelected = option == highlightedWindow
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        val expiringCount = impactPreview.countExpiringMessages(option)
                                        if (!option.isEnabled || option == selectedWindow || expiringCount == 0) {
                                            pendingWindow = null
                                            onSelectWindow(option)
                                            onDismiss()
                                        } else {
                                            pendingWindow = option
                                        }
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
            pendingWindow?.let { pending ->
                val pendingExpiringCount = impactPreview.countExpiringMessages(pending)
                if (pendingExpiringCount > 0) {
                    AutoDeleteRetroactiveWarningBanner(
                        pendingWindow = pending,
                        expiringCount = pendingExpiringCount,
                        hasMoreOlderMessages = impactPreview.hasMoreOlderMessages,
                        recycleBinDays = recycleBinRetentionWindow.days,
                        onCancel = { pendingWindow = null },
                        onConfirmApply = {
                            pendingWindow = null
                            onSelectWindow(pending)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoDeleteRetroactiveWarningBanner(
    pendingWindow: ThreadAutoDeleteWindow,
    expiringCount: Int,
    hasMoreOlderMessages: Boolean,
    recycleBinDays: Int,
    onCancel: () -> Unit,
    onConfirmApply: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val windowLabel = formatThreadAutoDeleteWindowLabel(pendingWindow)
    val warningMessage =
        if (hasMoreOlderMessages) {
            pluralStringResource(
                R.plurals.inbox_auto_delete_retroactive_warning_at_least,
                expiringCount,
                expiringCount,
                windowLabel,
                recycleBinDays,
            )
        } else {
            pluralStringResource(
                R.plurals.inbox_auto_delete_retroactive_warning_exact,
                expiringCount,
                expiringCount,
                windowLabel,
                recycleBinDays,
            )
        }

    AccessibleStatusBanner(
        message = warningMessage,
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Outlined.WarningAmber,
        leadingIconContentDescription = null,
        border = BorderStroke(1.dp, colors.error),
        actionsHorizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        modifier =
            Modifier
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("auto_delete_retroactive_warning"),
        actionsContent = {
            TextButton(
                onClick = onCancel,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("auto_delete_cancel_pending_button"),
            ) {
                Text(text = stringResource(R.string.inbox_auto_delete_cancel_cta))
            }
            Button(
                onClick = onConfirmApply,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("auto_delete_confirm_apply_button"),
            ) {
                Text(text = stringResource(R.string.inbox_auto_delete_apply_cta))
            }
        },
    )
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
